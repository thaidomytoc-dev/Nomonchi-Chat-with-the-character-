package com.example.webview

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Message
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R

private const val TAG = "NomonchiWebView"
private const val APP_ORIGIN = "https://nomonchi-web-app.web.app/"
private const val APP_HOST = "nomonchi-web-app.web.app"
private const val ASSET_HTML_NAME = "index.html"
private const val MAX_RENDERER_CRASHES = 3

private val IN_APP_AUTH_HOSTS =
  setOf(
    "nomonchi-web-app.web.app",
    "nomonchi-45399.firebaseapp.com",
    "accounts.google.com",
    "accounts.youtube.com",
    "myaccount.google.com",
    "gds.google.com",
  )

@Composable
fun NomonchiWebViewScreen(modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val activity = LocalActivity.current
  val lifecycleOwner = LocalLifecycleOwner.current

  var isInitialLoading by remember { mutableStateOf(true) }
  var hasMainFrameError by remember { mutableStateOf(false) }
  var webViewEpoch by remember { mutableIntStateOf(0) }
  var rendererCrashCount by remember { mutableIntStateOf(0) }
  var useSoftwareLayer by remember { mutableStateOf(false) }
  var isRecoveryPending by remember { mutableStateOf(false) }

  var mainWebView by remember { mutableStateOf<WebView?>(null) }
  var popupWebView by remember { mutableStateOf<WebView?>(null) }
  var pendingFileCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
  var lastBackPressMs by remember { mutableLongStateOf(0L) }

  val singleImagePicker =
    rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
      pendingFileCallback?.onReceiveValue(if (uri != null) arrayOf(uri) else null)
      pendingFileCallback = null
    }

  val multiImagePicker =
    rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
      pendingFileCallback?.onReceiveValue(if (uris.isNotEmpty()) uris.toTypedArray() else null)
      pendingFileCallback = null
    }

  val genericFilePicker =
    rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
      pendingFileCallback?.onReceiveValue(if (uri != null) arrayOf(uri) else null)
      pendingFileCallback = null
    }

  fun launchFileChooser(
    filePathCallback: ValueCallback<Array<Uri>>?,
    params: WebChromeClient.FileChooserParams?,
  ): Boolean {
    pendingFileCallback?.onReceiveValue(null)
    pendingFileCallback = filePathCallback
    if (filePathCallback == null) return false

    val acceptTypes = params?.acceptTypes.orEmpty().filter { it.isNotBlank() }
    val wantsImagesOnly =
      acceptTypes.isEmpty() || acceptTypes.all { it.startsWith("image/") }
    val allowMultiple = params?.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE

    return runCatching {
        if (wantsImagesOnly) {
          val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
          if (allowMultiple) {
            multiImagePicker.launch(request)
          } else {
            singleImagePicker.launch(request)
          }
        } else {
          genericFilePicker.launch(acceptTypes.firstOrNull() ?: "*/*")
        }
        true
      }
      .getOrElse {
        pendingFileCallback?.onReceiveValue(null)
        pendingFileCallback = null
        false
      }
  }

  fun recoverFromRendererCrash() {
    if (rendererCrashCount < MAX_RENDERER_CRASHES) {
      rendererCrashCount += 1
      useSoftwareLayer = true
      hasMainFrameError = false
      isInitialLoading = true
      webViewEpoch += 1
    } else {
      isInitialLoading = false
      hasMainFrameError = true
    }
  }

  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_RESUME -> {
          mainWebView?.onResume()
          if (isRecoveryPending) {
            isRecoveryPending = false
            recoverFromRendererCrash()
          }
        }
        Lifecycle.Event.ON_PAUSE -> {
          mainWebView?.onPause()
          CookieManager.getInstance().flush()
        }
        else -> Unit
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
      pendingFileCallback?.onReceiveValue(null)
      pendingFileCallback = null
      destroyWebViewSafely(popupWebView)
      popupWebView = null
      destroyWebViewSafely(mainWebView)
      mainWebView = null
    }
  }

  BackHandler {
    val popup = popupWebView
    if (popup != null) {
      if (popup.canGoBack()) {
        popup.goBack()
      } else {
        destroyWebViewSafely(popup)
        popupWebView = null
      }
      return@BackHandler
    }

    val webView = mainWebView
    if (webView != null && webView.canGoBack()) {
      webView.goBack()
      return@BackHandler
    }

    val now = System.currentTimeMillis()
    if (now - lastBackPressMs < 2000L) {
      activity?.finish()
    } else {
      lastBackPressMs = now
      Toast.makeText(context, R.string.exit_prompt, Toast.LENGTH_SHORT).show()
    }
  }

  Surface(
    modifier = modifier.fillMaxSize(),
    color = MaterialTheme.colorScheme.background,
  ) {
    Box(
      modifier =
        Modifier.fillMaxSize()
          .background(MaterialTheme.colorScheme.background)
          .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
      if (!hasMainFrameError) {
        key(webViewEpoch) {
          AndroidView(
            modifier = Modifier.fillMaxSize().testTag("nomonchi_webview"),
            factory = { ctx ->
              createConfiguredWebView(
                  context = ctx,
                  backgroundColor = Color(0xFF090A0F).toArgb(),
                  useSoftwareLayer = useSoftwareLayer,
                  onPageStarted = { hasMainFrameError = false },
                  onProgress = { progress ->
                    if (progress >= 85) {
                      isInitialLoading = false
                    }
                  },
                  onPageFinished = {
                    isInitialLoading = false
                    rendererCrashCount = 0
                  },
                  onMainFrameError = {
                    isInitialLoading = false
                    hasMainFrameError = true
                  },
                  onRendererGone = { deadView, didCrash ->
                    Log.w(TAG, "Main WebView renderer terminated (didCrash=$didCrash)")
                    destroyWebViewSafely(deadView)
                    if (mainWebView == deadView) {
                      mainWebView = null
                    }
                    destroyWebViewSafely(popupWebView)
                    popupWebView = null

                    if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                      recoverFromRendererCrash()
                    } else {
                      isRecoveryPending = true
                    }
                  },
                  onOpenPopup = { resultMsg ->
                    val dialogWebView =
                      createPopupWebView(
                        context = ctx,
                        useSoftwareLayer = useSoftwareLayer,
                        onCloseRequested = { closingView ->
                          if (popupWebView == closingView) {
                            popupWebView = null
                          }
                          destroyWebViewSafely(closingView)
                        },
                        onShowFileChooser = ::launchFileChooser,
                      )
                    popupWebView = dialogWebView
                    val transport = resultMsg.obj as? WebView.WebViewTransport
                    if (transport != null) {
                      transport.webView = dialogWebView
                      resultMsg.sendToTarget()
                      true
                    } else {
                      destroyWebViewSafely(dialogWebView)
                      popupWebView = null
                      false
                    }
                  },
                  onShowFileChooser = ::launchFileChooser,
                )
                .also { webView ->
                  mainWebView = webView
                  webView.loadUrl(APP_ORIGIN)
                }
            },
          )
        }
      }

      AnimatedVisibility(
        visible = isInitialLoading && !hasMainFrameError,
        enter = fadeIn(),
        exit = fadeOut(),
      ) {
        LoadingOverlay()
      }

      AnimatedVisibility(
        visible = hasMainFrameError,
        enter = fadeIn(),
        exit = fadeOut(),
      ) {
        ErrorOverlay(
          onRetry = {
            rendererCrashCount = 0
            hasMainFrameError = false
            isInitialLoading = true
            webViewEpoch += 1
          },
        )
      }
    }
  }

  val activePopup = popupWebView
  if (activePopup != null) {
    Dialog(
      onDismissRequest = {
        destroyWebViewSafely(activePopup)
        popupWebView = null
      },
      properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
      Surface(
        modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
        color = MaterialTheme.colorScheme.background,
      ) {
        Column(modifier = Modifier.fillMaxSize()) {
          Row(
            modifier =
              Modifier.fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Text(
              text = stringResource(R.string.popup_auth_title),
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.SemiBold,
              color = MaterialTheme.colorScheme.onSurface,
            )
            IconButton(
              onClick = {
                destroyWebViewSafely(activePopup)
                popupWebView = null
              },
              modifier = Modifier.testTag("close_popup_button"),
            ) {
              Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = stringResource(R.string.cd_close_popup),
                tint = MaterialTheme.colorScheme.onSurface,
              )
            }
          }
          AndroidView(
            modifier = Modifier.fillMaxSize().weight(1f).testTag("auth_popup_webview"),
            factory = { activePopup },
          )
        }
      }
    }
  }
}

@Composable
private fun LoadingOverlay() {
  Box(
    modifier =
      Modifier.fillMaxSize()
        .background(MaterialTheme.colorScheme.background)
        .testTag("loading_overlay"),
    contentAlignment = Alignment.Center,
  ) {
    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(16.dp),
      modifier = Modifier.padding(24.dp),
    ) {
      CircularProgressIndicator(
        color = MaterialTheme.colorScheme.primary,
        strokeWidth = 3.dp,
        modifier = Modifier.size(36.dp),
      )
      Text(
        text = stringResource(R.string.loading_title),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
private fun ErrorOverlay(onRetry: () -> Unit) {
  Box(
    modifier =
      Modifier.fillMaxSize()
        .background(MaterialTheme.colorScheme.background)
        .padding(24.dp)
        .testTag("offline_error_overlay"),
    contentAlignment = Alignment.Center,
  ) {
    Column(
      modifier = Modifier.widthIn(max = 420.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      Icon(
        imageVector = Icons.Filled.Warning,
        contentDescription = stringResource(R.string.cd_offline_icon),
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(56.dp),
      )
      Text(
        text = stringResource(R.string.offline_title),
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onBackground,
        textAlign = TextAlign.Center,
      )
      Text(
        text = stringResource(R.string.offline_message),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
      )
      Spacer(modifier = Modifier.height(4.dp))
      Button(
        onClick = onRetry,
        colors =
          ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
          ),
        modifier = Modifier.height(48.dp).testTag("retry_button"),
      ) {
        Icon(
          imageVector = Icons.Filled.Refresh,
          contentDescription = null,
          modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.size(8.dp))
        Text(
          text = stringResource(R.string.retry_button),
          style = MaterialTheme.typography.labelLarge,
        )
      }
    }
  }
}

private fun destroyWebViewSafely(webView: WebView?) {
  if (webView == null) return
  runCatching {
    (webView.parent as? ViewGroup)?.removeView(webView)
    webView.stopLoading()
    webView.destroy()
  }
}

@SuppressLint("SetJavaScriptEnabled")
private fun applyCommonWebSettings(
  webView: WebView,
  backgroundColor: Int,
  useSoftwareLayer: Boolean,
) {
  webView.layoutParams =
    ViewGroup.LayoutParams(
      ViewGroup.LayoutParams.MATCH_PARENT,
      ViewGroup.LayoutParams.MATCH_PARENT,
    )
  webView.setBackgroundColor(backgroundColor)
  webView.overScrollMode = WebView.OVER_SCROLL_NEVER

  if (useSoftwareLayer) {
    webView.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
  }

  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
    webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
  }

  with(webView.settings) {
    javaScriptEnabled = true
    domStorageEnabled = true
    databaseEnabled = true
    allowFileAccess = true
    allowContentAccess = true
    javaScriptCanOpenWindowsAutomatically = true
    setSupportMultipleWindows(true)
    mediaPlaybackRequiresUserGesture = false
    useWideViewPort = true
    loadWithOverviewMode = true
    setSupportZoom(false)
    builtInZoomControls = false
    displayZoomControls = false
    mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
    cacheMode = WebSettings.LOAD_DEFAULT
    // Strip the "; wv" token so Google OAuth recognizes standard Chromium capabilities.
    userAgentString = userAgentString.replace("; wv)", ")").replace("; wv", "")
  }

  CookieManager.getInstance().apply {
    setAcceptCookie(true)
    setAcceptThirdPartyCookies(webView, true)
  }
}

private fun createConfiguredWebView(
  context: Context,
  backgroundColor: Int,
  useSoftwareLayer: Boolean,
  onPageStarted: () -> Unit,
  onProgress: (Int) -> Unit,
  onPageFinished: () -> Unit,
  onMainFrameError: () -> Unit,
  onRendererGone: (WebView, Boolean) -> Unit,
  onOpenPopup: (Message) -> Boolean,
  onShowFileChooser: (ValueCallback<Array<Uri>>?, WebChromeClient.FileChooserParams?) -> Boolean,
): WebView {
  return WebView(context).apply {
    applyCommonWebSettings(this, backgroundColor, useSoftwareLayer)

    webViewClient =
      object : WebViewClient() {
        override fun shouldInterceptRequest(
          view: WebView,
          request: WebResourceRequest,
        ): WebResourceResponse? {
          val url = request.url
          val isAppHost =
            url.scheme.equals("https", ignoreCase = true) &&
              url.host.equals(APP_HOST, ignoreCase = true)
          if (isAppHost) {
            val path = url.path.orEmpty()
            if (path.isEmpty() || path == "/" || path == "/index.html") {
              return runCatching {
                  WebResourceResponse(
                    "text/html",
                    "UTF-8",
                    200,
                    "OK",
                    mapOf(
                      "Content-Type" to "text/html; charset=utf-8",
                      "Cache-Control" to "no-store",
                    ),
                    context.assets.open(ASSET_HTML_NAME),
                  )
                }
                .getOrNull()
            }
            if (path == "/logo.png") {
              return runCatching {
                  WebResourceResponse(
                    "image/png",
                    null,
                    200,
                    "OK",
                    mapOf("Content-Type" to "image/png"),
                    context.resources.openRawResource(R.drawable.nomonchi_logo),
                  )
                }
                .getOrNull()
            }
          }
          return super.shouldInterceptRequest(view, request)
        }

        override fun shouldOverrideUrlLoading(
          view: WebView,
          request: WebResourceRequest,
        ): Boolean {
          val uri = request.url
          return handleNavigationUri(context, uri, allowInApp = true)
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
          super.onPageStarted(view, url, favicon)
          onPageStarted()
        }

        override fun onPageFinished(view: WebView, url: String?) {
          super.onPageFinished(view, url)
          onPageFinished()
        }

        override fun onReceivedError(
          view: WebView,
          request: WebResourceRequest,
          error: WebResourceError,
        ) {
          super.onReceivedError(view, request, error)
          if (request.isForMainFrame) {
            onMainFrameError()
          }
        }

        override fun onRenderProcessGone(
          view: WebView,
          detail: RenderProcessGoneDetail,
        ): Boolean {
          val didCrash =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
              detail.didCrash()
            } else {
              true
            }
          onRendererGone(view, didCrash)
          return true
        }
      }

    webChromeClient =
      object : WebChromeClient() {
        override fun onProgressChanged(view: WebView?, newProgress: Int) {
          super.onProgressChanged(view, newProgress)
          onProgress(newProgress)
        }

        override fun onCreateWindow(
          view: WebView?,
          isDialog: Boolean,
          isUserGesture: Boolean,
          resultMsg: Message?,
        ): Boolean {
          if (resultMsg == null) return false
          return onOpenPopup(resultMsg)
        }

        override fun onShowFileChooser(
          webView: WebView?,
          filePathCallback: ValueCallback<Array<Uri>>?,
          fileChooserParams: FileChooserParams?,
        ): Boolean {
          return onShowFileChooser(filePathCallback, fileChooserParams)
        }
      }
  }
}

private fun createPopupWebView(
  context: Context,
  useSoftwareLayer: Boolean,
  onCloseRequested: (WebView) -> Unit,
  onShowFileChooser: (ValueCallback<Array<Uri>>?, WebChromeClient.FileChooserParams?) -> Boolean,
): WebView {
  return WebView(context).apply {
    applyCommonWebSettings(this, Color(0xFF090A0F).toArgb(), useSoftwareLayer)

    webViewClient =
      object : WebViewClient() {
        override fun shouldOverrideUrlLoading(
          view: WebView,
          request: WebResourceRequest,
        ): Boolean {
          val uri = request.url
          val shouldOpenExternally = handleNavigationUri(context, uri, allowInApp = false)
          if (shouldOpenExternally) {
            onCloseRequested(view)
            return true
          }
          return false
        }

        override fun onRenderProcessGone(
          view: WebView,
          detail: RenderProcessGoneDetail,
        ): Boolean {
          onCloseRequested(view)
          return true
        }
      }

    webChromeClient =
      object : WebChromeClient() {
        override fun onCloseWindow(window: WebView?) {
          super.onCloseWindow(window)
          onCloseRequested(window ?: this@apply)
        }

        override fun onShowFileChooser(
          webView: WebView?,
          filePathCallback: ValueCallback<Array<Uri>>?,
          fileChooserParams: FileChooserParams?,
        ): Boolean {
          return onShowFileChooser(filePathCallback, fileChooserParams)
        }
      }
  }
}

private fun handleNavigationUri(
  context: Context,
  uri: Uri,
  allowInApp: Boolean,
): Boolean {
  val scheme = uri.scheme?.lowercase().orEmpty()
  if (scheme == "about" || scheme == "javascript" || scheme == "data" || scheme == "blob") {
    return false
  }

  val host = uri.host?.lowercase().orEmpty()
  val isAuthOrAppHost =
    host in IN_APP_AUTH_HOSTS ||
      host.endsWith(".firebaseapp.com") ||
      host.endsWith(".google.com")

  if (scheme == "http" || scheme == "https") {
    if (isAuthOrAppHost) {
      return false
    }
    if (!allowInApp) {
      openExternalUri(context, uri)
      return true
    }
    openExternalUri(context, uri)
    return true
  }

  openExternalUri(context, uri)
  return true
}

private fun openExternalUri(context: Context, uri: Uri) {
  runCatching {
    val intent =
      if (uri.scheme.equals("intent", ignoreCase = true)) {
        Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME)
      } else {
        Intent(Intent.ACTION_VIEW, uri)
      }
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
  }
}
