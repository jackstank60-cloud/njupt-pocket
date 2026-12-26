package com.njupt.pocket

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.json.JSONObject

/**
 * 主界面：全屏 WebView 加载 assets/index.html。
 *
 * 1. loadUrl 之前先注入 webView.addJavascriptInterface(NjuptBridge(this, this), "NjuptApp")；
 * 2. 页面加载完成后按 DEBUG_BRIDGE_SELF_CHECK 开关执行 JS 桥接自检并 Toast 展示；
 * 3. 空教室查询与门户余额统一启动 PortalWebViewActivity，默认进入 https://i.njupt.edu.cn；
 * 4. 所有回传前端的 JS 均在主线程通过 webView.evaluateJavascript 执行。
 */
class MainActivity : AppCompatActivity(), NjuptBridge.Host {

    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    /** 文件选择器回调（支持 .html / .htm / .txt / .json） */
    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = filePathCallback
        filePathCallback = null
        if (callback == null) return@registerForActivityResult

        val uris: Array<Uri>? = if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data
            val clip = data?.clipData
            when {
                clip != null && clip.itemCount > 0 -> {
                    Array(clip.itemCount) { idx -> clip.getItemAt(idx).uri }
                }
                data?.data != null -> arrayOf(data.data!!)
                else -> null
            }
        } else {
            null
        }
        callback.onReceiveValue(uris)
    }

    /** 空教室查询结果回调（PortalWebViewActivity · mode = "classroom"） */
    private val classroomLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val token = result.data?.getStringExtra(PortalWebViewActivity.EXTRA_RESULT_TOKEN)
            val base64Html = ClassroomResultStore.consume(token)
            if (!base64Html.isNullOrEmpty()) {
                evalJsOnMainThread(
                    "window.__classroomHtml && window.__classroomHtml('$base64Html');"
                )
            }
        }
    }

    /** 在线课表抓取结果回调（PortalWebViewActivity · mode = "timetable"） */
    private val timetableLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val token = result.data?.getStringExtra(PortalWebViewActivity.EXTRA_RESULT_TOKEN)
            val base64Html = ClassroomResultStore.consume(token)
            if (!base64Html.isNullOrEmpty()) {
                evalJsOnMainThread(
                    "window.__timetableHtml && window.__timetableHtml('$base64Html');"
                )
            }
        }
    }

    /** 门户浏览回调（PortalWebViewActivity · mode = "browse"） */
    private val browseLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { _ ->
        // 浏览结束返回主界面即可
    }

    /** 校园卡余额读取结果回调（PortalWebViewActivity · mode = "balance"） */
    private val balanceLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val amount = result.data?.getStringExtra(PortalWebViewActivity.EXTRA_BALANCE)
            if (!amount.isNullOrEmpty() && BALANCE_PATTERN.matches(amount)) {
                evalJsOnMainThread(
                    "window.__nativeBalance && window.__nativeBalance('$amount');"
                )
                return@registerForActivityResult
            }
        }
        val reason = result.data?.getStringExtra(PortalWebViewActivity.EXTRA_ERROR_REASON)
            ?: getString(R.string.balance_not_found)
        evalJsOnMainThread(
            "window.__nativeBalanceFailed && window.__nativeBalanceFailed(${JSONObject.quote(reason)}, false);"
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        setupSystemBars()
        setupWebView()
        setupBackNavigation()

        // 必须在 addJavascriptInterface(..., "NjuptApp") 之后再 loadUrl
        webView.loadUrl(ASSET_INDEX_URL)
    }

    private fun setupSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

        val barColor = ContextCompat.getColor(this, R.color.surface_canvas)
        @Suppress("DEPRECATION")
        window.statusBarColor = barColor
        @Suppress("DEPRECATION")
        window.navigationBarColor = barColor

        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = !isNight
        controller.isAppearanceLightNavigationBars = !isNight

        val root = findViewById<View>(R.id.mainRoot)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView = findViewById(R.id.mainWebView)
        webView.setBackgroundColor(ContextCompat.getColor(this, R.color.surface_canvas))

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            cacheMode = WebSettings.LOAD_DEFAULT
            builtInZoomControls = false
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
            textZoom = 100
        }

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        // 必须在 loadUrl 之前注入名为 "NjuptApp" 的原生桥接对象
        webView.addJavascriptInterface(
            NjuptBridge(this, this),
            "NjuptApp"
        )

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                val url = request.url.toString()
                if (url.startsWith("file:///android_asset/")) {
                    return false
                }
                if (url.startsWith("alipays://")) {
                    onOpenAlipayScan()
                    return true
                }
                return true
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                if (DEBUG_BRIDGE_SELF_CHECK) {
                    runBridgeSelfCheck(view)
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback

                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(
                        Intent.EXTRA_MIME_TYPES,
                        buildAcceptedMimeTypes(fileChooserParams.acceptTypes)
                    )
                }

                return try {
                    filePickerLauncher.launch(
                        Intent.createChooser(intent, getString(R.string.pick_file_title))
                    )
                    true
                } catch (_: Exception) {
                    this@MainActivity.filePathCallback = null
                    false
                }
            }
        }
    }

    private fun runBridgeSelfCheck(view: WebView) {
        view.evaluateJavascript(JS_BRIDGE_SELF_CHECK) { raw ->
            val resultText = try {
                if (raw.isNullOrBlank() || raw == "null") {
                    "自检返回空"
                } else {
                    JSONObject("{\"v\":$raw}").optString("v", raw)
                }
            } catch (_: Exception) {
                raw?.trim('"') ?: "自检异常"
            }
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(
                        this@MainActivity,
                        "桥接自检：$resultText",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript(JS_TRY_CLOSE_SHEET) { raw ->
                    val closed = raw != null && raw.contains("closed")
                    if (!closed) {
                        if (webView.canGoBack()) {
                            webView.goBack()
                        } else {
                            finish()
                        }
                    }
                }
            }
        })
    }

    private fun buildAcceptedMimeTypes(acceptTypes: Array<String>?): Array<String> {
        val mimes = linkedSetOf(
            "text/html",
            "text/plain",
            "application/json",
            "application/xhtml+xml",
            "application/octet-stream"
        )
        acceptTypes?.forEach { raw ->
            val t = raw.trim().lowercase()
            if (t.contains("/") && t != "*/*") {
                mimes.add(t)
            }
        }
        return mimes.toTypedArray()
    }

    // ==================== NjuptBridge.Host 实现（已在主线程） ====================

    override fun onOpenClassroomQuery() {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            val intent = PortalWebViewActivity.createIntent(
                context = this,
                url = PortalUrls.PORTAL_HOME_URL,
                mode = PortalWebViewActivity.MODE_CLASSROOM
            )
            classroomLauncher.launch(intent)
        }
    }

    override fun onRequestBalance() {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            val intent = PortalWebViewActivity.createIntent(
                context = this,
                url = PortalUrls.PORTAL_BALANCE_URL,
                mode = PortalWebViewActivity.MODE_BALANCE
            )
            balanceLauncher.launch(intent)
        }
    }

    override fun onOpenPortal(url: String, mode: String) {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            val intent = PortalWebViewActivity.createIntent(
                context = this,
                url = url,
                mode = mode
            )
            when (mode) {
                PortalWebViewActivity.MODE_CLASSROOM -> classroomLauncher.launch(intent)
                PortalWebViewActivity.MODE_BALANCE -> balanceLauncher.launch(intent)
                PortalWebViewActivity.MODE_TIMETABLE -> timetableLauncher.launch(intent)
                else -> browseLauncher.launch(intent)
            }
        }
    }

    override fun onOpenAlipayScan() {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(PortalUrls.ALIPAY_SCAN_URI)).apply {
                setPackage(PortalUrls.ALIPAY_PACKAGE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                evalJsOnMainThread("window.__alipayMissing && window.__alipayMissing();")
            } catch (_: Exception) {
                evalJsOnMainThread("window.__alipayMissing && window.__alipayMissing();")
            }
        }
    }

    override fun onSaveTextToDownloads(
        filename: String,
        content: String,
        mimeType: String
    ): Boolean {
        return NjuptBridge.writeTextToDownloads(this, filename, content, mimeType)
    }

    private fun evalJsOnMainThread(script: String) {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                webView.evaluateJavascript(script, null)
            }
        }
    }

    override fun onDestroy() {
        filePathCallback?.onReceiveValue(null)
        filePathCallback = null
        ClassroomResultStore.clear()
        webView.removeJavascriptInterface(NjuptBridge.JS_INTERFACE_NAME)
        webView.destroy()
        super.onDestroy()
    }

    companion object {
        /**
         * 调试开关：页面加载完成后执行 JS 桥接自检并用 Toast 展示结果。
         * 确认桥接生效后改为 false 即可关闭。
         */
        const val DEBUG_BRIDGE_SELF_CHECK: Boolean = false

        private const val ASSET_INDEX_URL = "file:///android_asset/index.html"
        private val BALANCE_PATTERN = Regex("^[0-9]{1,6}(\\.[0-9]{1,2})?$")

        private const val JS_BRIDGE_SELF_CHECK = """
            (function() {
              var tObj = typeof NjuptApp;
              var tClassroom = (tObj !== 'undefined' && NjuptApp) ? typeof NjuptApp.openClassroomQuery : 'undefined';
              var tBalance = (tObj !== 'undefined' && NjuptApp) ? typeof NjuptApp.requestBalance : 'undefined';
              return 'NjuptApp=' + tObj + ' | openClassroomQuery=' + tClassroom + ' | requestBalance=' + tBalance;
            })();
        """

        private const val JS_TRY_CLOSE_SHEET = """
            (function() {
              try {
                if (typeof window.__handleBack === 'function' && window.__handleBack() === 'closed') {
                  return 'closed';
                }
                var sheet = document.getElementById('sheet');
                if (sheet && !sheet.hidden) {
                  var closeBtn = document.getElementById('sheetClose');
                  if (closeBtn) {
                    closeBtn.click();
                  } else {
                    sheet.hidden = true;
                    document.body.classList.remove('sheet-open');
                  }
                  return 'closed';
                }
              } catch (e) {}
              return 'none';
            })();
        """
    }
}
