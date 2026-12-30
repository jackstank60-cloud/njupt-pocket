package com.njupt.pocket

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.util.Base64
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.annotation.Keep
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.button.MaterialButton
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 南邮门户 / 教务统一网页容器（PortalWebViewActivity）：
 *
 * 关键修复：
 * 1. WebSettings 开启 javaScriptEnabled、domStorageEnabled、databaseEnabled、
 *    javaScriptCanOpenWindowsAutomatically、setSupportMultipleWindows(true)、
 *    MIXED_CONTENT_ALWAYS_ALLOW，并去掉 User-Agent 中的 "; wv" 标记避免学校网站拒载；
 * 2. CookieManager 开启 setAcceptCookie(true) 与 setAcceptThirdPartyCookies(webView, true)，
 *    页面加载完、暂停和销毁时 flush()，防止统一身份认证循环跳回登录页；
 * 3. shouldOverrideUrlLoading 对 http:// 与 https:// 一律返回 false（本页加载不跳外部浏览器）；
 *    onCreateWindow 用临时 WebView 拦截目标 URL 并在主 WebView 加载，确保门户内点「教务管理系统」有效；
 * 4. 顶部提供可编辑地址栏 + 门户/教务快捷按钮 + 返回/刷新/关闭；
 * 5. 顶部内置红色可见错误条，捕获 onReceivedError / onReceivedHttpError / onReceivedSslError；
 * 6. 底部明显操作栏：空教室模式「抓取当前页空教室」（含多页暂存与自动抓全），余额模式自动检测 + 「读取当前页余额」。
 */
class PortalWebViewActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var etUrl: EditText
    private lateinit var tvErrorBanner: TextView
    private lateinit var tvStatus: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var classroomActionBar: View
    private lateinit var balanceActionBar: View
    private lateinit var timetableActionBar: View
    private lateinit var portalBottomBar: View
    private lateinit var btnStagePage: MaterialButton
    private lateinit var btnAutoCollect: MaterialButton
    private lateinit var btnCaptureClassroom: MaterialButton
    private lateinit var btnReadBalanceNow: MaterialButton
    private lateinit var btnCaptureTimetable: MaterialButton

    private val mainHandler = Handler(Looper.getMainLooper())
    private val finishedOnce = AtomicBoolean(false)

    private var mode: String = MODE_CLASSROOM
    private var initialUrl: String = PortalUrls.PORTAL_HOME_URL

    // 空教室多页收集状态
    private val collectedPages = mutableListOf<String>()
    private val collectedFingerprints = linkedSetOf<String>()
    private var autoPaginating = false
    private var waitingForNextPage = false
    private var lastCapturedFingerprint = ""
    private var pollAttempts = 0

    // 余额读取状态（防网页未刷新完抢抓初始占位 0）
    private var balanceScanning = false
    private var lastCandidateBalance: String = ""
    private var stableBalanceHits: Int = 0
    private var currentPageProgress: Int = 0
    private var lastAutoFallbackAt: Long = 0L

    private val pollNextPageRunnable = object : Runnable {
        override fun run() {
            if (!autoPaginating || !waitingForNextPage || isFinishing || isDestroyed) return
            pollAttempts += 1
            if (pollAttempts > MAX_POLL_ATTEMPTS) {
                waitingForNextPage = false
                autoPaginating = false
                finalizeAndReturnClassroom()
                return
            }
            webView.evaluateJavascript(JS_CHECK_FINGERPRINT, null)
            mainHandler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    private val balanceScanRunnable = object : Runnable {
        override fun run() {
            if (!balanceScanning || finishedOnce.get() || isFinishing || isDestroyed) return
            // 页面尚在加载进度中时不执行自动抢抓，继续延后等待网页刷新完毕
            if (currentPageProgress in 1..99) {
                mainHandler.postDelayed(this, BALANCE_SCAN_INTERVAL_MS)
                return
            }
            webView.evaluateJavascript(JS_FIND_BALANCE_AUTO, null)
            mainHandler.postDelayed(this, BALANCE_SCAN_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_portal_webview)

        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_CLASSROOM
        val passedUrl = intent.getStringExtra(EXTRA_URL)?.trim().orEmpty()
        initialUrl = if (passedUrl.isNotEmpty()) passedUrl else PortalUrls.PORTAL_HOME_URL

        title = when (mode) {
            MODE_BALANCE -> getString(R.string.title_balance_query)
            MODE_TIMETABLE -> getString(R.string.title_timetable_query)
            MODE_BROWSE -> getString(R.string.title_portal_browse)
            else -> getString(R.string.title_classroom_query)
        }

        setupSystemBars()
        bindViews()
        setupWebView()
        setupBackNavigation()

        navigateTo(initialUrl)
    }

    private fun setupSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

        val barColor = ContextCompat.getColor(this, R.color.surface_elevated)
        @Suppress("DEPRECATION")
        window.statusBarColor = barColor
        @Suppress("DEPRECATION")
        window.navigationBarColor = barColor

        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = !isNight
        controller.isAppearanceLightNavigationBars = !isNight

        val root = findViewById<View>(R.id.portalRoot)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    private fun bindViews() {
        webView = findViewById(R.id.portalWebView)
        etUrl = findViewById(R.id.etUrl)
        tvErrorBanner = findViewById(R.id.tvErrorBanner)
        tvStatus = findViewById(R.id.tvPortalStatus)
        progressBar = findViewById(R.id.progressBar)
        classroomActionBar = findViewById(R.id.classroomActionBar)
        balanceActionBar = findViewById(R.id.balanceActionBar)
        timetableActionBar = findViewById(R.id.timetableActionBar)
        portalBottomBar = findViewById(R.id.portalBottomBar)
        btnStagePage = findViewById(R.id.btnStagePage)
        btnAutoCollect = findViewById(R.id.btnAutoCollectAll)
        btnCaptureClassroom = findViewById(R.id.btnCaptureClassroom)
        btnReadBalanceNow = findViewById(R.id.btnReadBalanceNow)
        btnCaptureTimetable = findViewById(R.id.btnCaptureTimetable)

        tvErrorBanner.setOnClickListener {
            tvErrorBanner.visibility = View.GONE
        }

        etUrl.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                loadFromUrlBar()
                true
            } else {
                false
            }
        }
        findViewById<MaterialButton>(R.id.btnGoUrl).setOnClickListener {
            loadFromUrlBar()
        }
        findViewById<MaterialButton>(R.id.btnShortcutPortal).setOnClickListener {
            navigateTo(PortalUrls.PORTAL_HOME_URL)
        }
        findViewById<MaterialButton>(R.id.btnShortcutJwxt).setOnClickListener {
            navigateTo(PortalUrls.JWXT_CLASSROOM_URL)
        }
        findViewById<MaterialButton>(R.id.btnShortcutJwglxt).setOnClickListener {
            navigateTo(PortalUrls.JWGLXT_HTTPS_URL)
        }
        findViewById<MaterialButton>(R.id.btnBack).setOnClickListener {
            if (webView.canGoBack()) {
                hideErrorBanner()
                webView.goBack()
            } else {
                closeWithoutResult()
            }
        }
        findViewById<MaterialButton>(R.id.btnRefresh).setOnClickListener {
            hideErrorBanner()
            if (mode == MODE_CLASSROOM) {
                stopAutoPagination(resetButtons = true)
            }
            webView.reload()
        }
        findViewById<MaterialButton>(R.id.btnClose).setOnClickListener {
            closeWithoutResult()
        }

        when (mode) {
            MODE_CLASSROOM -> {
                portalBottomBar.visibility = View.VISIBLE
                tvStatus.visibility = View.VISIBLE
                classroomActionBar.visibility = View.VISIBLE
                balanceActionBar.visibility = View.GONE
                timetableActionBar.visibility = View.GONE

                btnStagePage.setOnClickListener {
                    if (!autoPaginating) {
                        requestClassroomCapture(CAPTURE_MODE_STAGE)
                    }
                }
                btnAutoCollect.setOnClickListener {
                    if (autoPaginating) {
                        stopAutoPagination(resetButtons = false)
                        if (collectedPages.isNotEmpty()) {
                            finalizeAndReturnClassroom()
                        } else {
                            updateClassroomUi()
                        }
                    } else {
                        startAutoPagination()
                    }
                }
                btnCaptureClassroom.setOnClickListener {
                    if (autoPaginating) {
                        stopAutoPagination(resetButtons = false)
                        if (collectedPages.isNotEmpty()) {
                            finalizeAndReturnClassroom()
                            return@setOnClickListener
                        }
                    }
                    if (collectedPages.isNotEmpty()) {
                        requestClassroomCapture(CAPTURE_MODE_APPEND_AND_FINISH)
                    } else {
                        requestClassroomCapture(CAPTURE_MODE_SINGLE_AND_FINISH)
                    }
                }
                updateClassroomUi()
            }

            MODE_BALANCE -> {
                portalBottomBar.visibility = View.VISIBLE
                tvStatus.visibility = View.VISIBLE
                classroomActionBar.visibility = View.GONE
                balanceActionBar.visibility = View.VISIBLE
                timetableActionBar.visibility = View.GONE
                tvStatus.text = getString(R.string.balance_login_hint)

                btnReadBalanceNow.setOnClickListener {
                    webView.evaluateJavascript(JS_FIND_BALANCE_MANUAL, null)
                }
            }

            MODE_TIMETABLE -> {
                portalBottomBar.visibility = View.VISIBLE
                tvStatus.visibility = View.VISIBLE
                classroomActionBar.visibility = View.GONE
                balanceActionBar.visibility = View.GONE
                timetableActionBar.visibility = View.VISIBLE
                tvStatus.text = getString(R.string.timetable_login_tip)

                btnCaptureTimetable.setOnClickListener {
                    requestClassroomCapture(CAPTURE_MODE_SINGLE_AND_FINISH)
                }
            }

            else -> {
                portalBottomBar.visibility = View.GONE
                tvStatus.visibility = View.GONE
                classroomActionBar.visibility = View.GONE
                balanceActionBar.visibility = View.GONE
                timetableActionBar.visibility = View.GONE
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        // 允许系统密码管理器自动填充；App 本身绝不保存或读取账号密码
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            webView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
        }

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false

            // 去掉默认 "; wv" 标记，防止学校门户/教务识别为 WebView 拒绝加载或强制跳转
            val rawUa = userAgentString.orEmpty()
            val cleanedUa = rawUa
                .replace("; wv", "")
                .replace(";wv", "")
                .replace("Version/4.0 ", "")
            if (cleanedUa.isNotBlank()) {
                userAgentString = cleanedUa
            }
        }

        // 南邮统一身份认证跨子域 Cookie 必须同时开启一/第三方 Cookie 并及时 flush
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        // 在 loadUrl 前注入内部采集接口
        webView.addJavascriptInterface(PortalCaptureBridge(), CAPTURE_BRIDGE_NAME)

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                val scheme = request.url.scheme?.lowercase()
                // 对 http:// 和 https:// 一律返回 false，确保在当前 WebView 内加载不跳外部浏览器
                return scheme != "http" && scheme != "https"
            }

            @Suppress("DEPRECATION")
            override fun shouldOverrideUrlLoading(view: WebView, url: String?): Boolean {
                val lower = url?.lowercase().orEmpty()
                return !(lower.startsWith("http://") || lower.startsWith("https://"))
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                hideErrorBanner()
                updateUrlBar(url)
                if (mode == MODE_BALANCE) {
                    stopBalanceScan()
                }
            }

            override fun onPageFinished(view: WebView, url: String?) {
                updateUrlBar(url)
                CookieManager.getInstance().flush()

                if (mode == MODE_BALANCE) {
                    startBalanceScan()
                } else if (autoPaginating && waitingForNextPage) {
                    mainHandler.removeCallbacks(pollNextPageRunnable)
                    mainHandler.postDelayed({
                        if (autoPaginating && waitingForNextPage) {
                            waitingForNextPage = false
                            requestClassroomCapture(CAPTURE_MODE_AUTO_LOOP)
                        }
                    }, 450L)
                }
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                updateUrlBar(url)
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError
            ) {
                if (request.isForMainFrame) {
                    val host = request.url.host?.lowercase().orEmpty()
                    val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        error.errorCode
                    } else {
                        ERROR_HOST_LOOKUP
                    }
                    val isIntranetTarget = host in INTRANET_FALLBACK_HOSTS
                    val isNetworkUnreachable = code == ERROR_HOST_LOOKUP ||
                        code == ERROR_CONNECT || code == ERROR_TIMEOUT
                    if (isIntranetTarget && isNetworkUnreachable &&
                        System.currentTimeMillis() - lastAutoFallbackAt > 4000L
                    ) {
                        lastAutoFallbackAt = System.currentTimeMillis()
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                Toast.makeText(
                                    this@PortalWebViewActivity,
                                    R.string.intranet_fallback_toast,
                                    Toast.LENGTH_LONG
                                ).show()
                                tvStatus.visibility = View.VISIBLE
                                tvStatus.text = getString(R.string.intranet_fallback_toast)
                                mainHandler.post {
                                    if (!isFinishing && !isDestroyed) {
                                        navigateTo(PortalUrls.PORTAL_HOME_URL)
                                    }
                                }
                            }
                        }
                        return
                    }
                    val desc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        "${error.errorCode} ${error.description}"
                    } else {
                        "网页加载错误"
                    }
                    showErrorBanner("加载失败 [$desc]\n${request.url}")
                }
            }

            @Suppress("DEPRECATION")
            override fun onReceivedError(
                view: WebView,
                errorCode: Int,
                description: String?,
                failingUrl: String?
            ) {
                showErrorBanner("加载失败 [$errorCode ${description.orEmpty()}]\n${failingUrl.orEmpty()}")
            }

            override fun onReceivedHttpError(
                view: WebView,
                request: WebResourceRequest,
                errorResponse: WebResourceResponse
            ) {
                if (request.isForMainFrame) {
                    val code = errorResponse.statusCode
                    val reason = errorResponse.reasonPhrase.orEmpty()
                    showErrorBanner("HTTP 错误 [$code $reason]\n${request.url}")
                }
            }

            override fun onReceivedSslError(
                view: WebView,
                handler: SslErrorHandler,
                error: SslError
            ) {
                val reason = when (error.primaryError) {
                    SslError.SSL_EXPIRED -> "证书已过期"
                    SslError.SSL_IDMISMATCH -> "域名与证书不匹配"
                    SslError.SSL_NOTYETVALID -> "证书尚未生效"
                    SslError.SSL_UNTRUSTED -> "证书不受系统信任"
                    SslError.SSL_DATE_INVALID -> "证书日期无效"
                    else -> "SSL 握手失败 (${error.primaryError})"
                }
                showErrorBanner("SSL 错误 [$reason]\n${error.url.orEmpty()}")
                handler.cancel()
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                currentPageProgress = newProgress
                if (newProgress in 1..99) {
                    progressBar.visibility = View.VISIBLE
                    progressBar.progress = newProgress
                } else {
                    progressBar.visibility = View.GONE
                }
            }

            /**
             * 拦截 target="_blank" / window.open() 新窗口（例如在 i.njupt.edu.cn 门户里点「教务管理系统」），
             * 通过临时 WebView 拿到目标 URL 后直接在当前主 WebView 中加载。
             */
            override fun onCreateWindow(
                view: WebView,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val tempWebView = WebView(this@PortalWebViewActivity).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    settings.userAgentString = view.settings.userAgentString
                }
                CookieManager.getInstance().setAcceptThirdPartyCookies(tempWebView, true)
                tempWebView.webViewClient = object : WebViewClient() {
                    private var handled = false

                    private fun forwardToMain(targetUrl: String?) {
                        if (handled || targetUrl.isNullOrBlank()) return
                        val lower = targetUrl.lowercase()
                        if (lower.startsWith("http://") || lower.startsWith("https://")) {
                            handled = true
                            mainHandler.post {
                                if (!isFinishing && !isDestroyed) {
                                    navigateTo(targetUrl)
                                }
                                tempWebView.stopLoading()
                                tempWebView.destroy()
                            }
                        }
                    }

                    override fun shouldOverrideUrlLoading(
                        v: WebView,
                        request: WebResourceRequest
                    ): Boolean {
                        forwardToMain(request.url.toString())
                        return true
                    }

                    @Suppress("DEPRECATION")
                    override fun shouldOverrideUrlLoading(v: WebView, url: String?): Boolean {
                        forwardToMain(url)
                        return true
                    }

                    override fun onPageStarted(v: WebView, url: String?, favicon: Bitmap?) {
                        forwardToMain(url)
                    }
                }
                transport.webView = tempWebView
                resultMsg.sendToTarget()
                return true
            }
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (mode == MODE_CLASSROOM && autoPaginating) {
                    stopAutoPagination(resetButtons = true)
                    return
                }
                if (webView.canGoBack()) {
                    hideErrorBanner()
                    webView.goBack()
                } else {
                    closeWithoutResult()
                }
            }
        })
    }

    private fun loadFromUrlBar() {
        val raw = etUrl.text?.toString()?.trim().orEmpty()
        if (raw.isEmpty()) return
        val normalized = if (raw.startsWith("http://", ignoreCase = true) ||
            raw.startsWith("https://", ignoreCase = true)
        ) {
            raw
        } else {
            "https://$raw"
        }
        hideKeyboard()
        etUrl.clearFocus()
        navigateTo(normalized)
    }

    private fun normalizePortalUrl(raw: String): String {
        val trimmed = raw.trim()
        val lower = trimmed.lowercase()
        return when {
            lower.contains("ehall.njupt.edu.cn") -> PortalUrls.PORTAL_HOME_URL
            lower.startsWith("https://jwxt.njupt.edu.cn") ->
                "http://" + trimmed.substring("https://".length)
            lower.startsWith("https://jwglxt.njupt.edu.cn") ->
                "http://" + trimmed.substring("https://".length)
            else -> trimmed
        }
    }

    private fun navigateTo(url: String) {
        val safeUrl = normalizePortalUrl(url)
        hideErrorBanner()
        updateUrlBar(safeUrl)
        webView.loadUrl(safeUrl)
    }

    private fun updateUrlBar(url: String?) {
        if (!url.isNullOrBlank() && !etUrl.hasFocus()) {
            etUrl.setText(url)
        }
    }

    private fun showErrorBanner(message: String) {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                tvErrorBanner.text = "$message（点此关闭提示）"
                tvErrorBanner.visibility = View.VISIBLE
            }
        }
    }

    private fun hideErrorBanner() {
        if (tvErrorBanner.visibility == View.VISIBLE) {
            tvErrorBanner.visibility = View.GONE
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(etUrl.windowToken, 0)
    }

    private fun closeWithoutResult() {
        stopAutoPagination(resetButtons = false)
        stopBalanceScan()
        CookieManager.getInstance().flush()
        if (mode == MODE_BALANCE) {
            val data = Intent().putExtra(EXTRA_ERROR_REASON, getString(R.string.balance_not_found))
            setResult(Activity.RESULT_CANCELED, data)
        } else {
            setResult(Activity.RESULT_CANCELED)
        }
        finish()
    }

    // ==================== 空教室抓取逻辑 ====================

    private fun startAutoPagination() {
        autoPaginating = true
        waitingForNextPage = false
        pollAttempts = 0
        updateClassroomUi()
        requestClassroomCapture(CAPTURE_MODE_AUTO_LOOP)
    }

    private fun stopAutoPagination(resetButtons: Boolean) {
        autoPaginating = false
        waitingForNextPage = false
        mainHandler.removeCallbacks(pollNextPageRunnable)
        if (resetButtons && mode == MODE_CLASSROOM) {
            updateClassroomUi()
        }
    }

    private fun requestClassroomCapture(captureMode: String) {
        val script = JS_CAPTURE_PAGE_TEMPLATE.replace("__MODE__", captureMode)
        webView.evaluateJavascript(script, null)
    }

    private fun updateClassroomUi() {
        val count = collectedPages.size
        if (autoPaginating) {
            btnStagePage.isEnabled = false
            btnAutoCollect.text = getString(R.string.action_stop_and_return, maxOf(1, count))
            btnCaptureClassroom.isEnabled = false
            tvStatus.text = getString(R.string.classroom_auto_running, count)
        } else {
            btnStagePage.isEnabled = true
            btnCaptureClassroom.isEnabled = true
            btnStagePage.text = if (count > 0) {
                getString(R.string.action_append_page_count, count)
            } else {
                getString(R.string.action_append_page)
            }
            btnAutoCollect.text = getString(R.string.action_auto_collect_all)
            btnCaptureClassroom.text = if (count > 0) {
                getString(R.string.action_bring_back_all, count)
            } else {
                getString(R.string.action_capture_classroom_current)
            }
            tvStatus.text = if (count > 0) {
                getString(R.string.classroom_manual_staged, count)
            } else {
                getString(R.string.classroom_login_tip)
            }
        }
    }

    private fun finalizeAndReturnClassroom() {
        if (collectedPages.isEmpty()) {
            updateClassroomUi()
            Toast.makeText(this, R.string.classroom_capture_empty, Toast.LENGTH_SHORT).show()
            return
        }
        if (!finishedOnce.compareAndSet(false, true)) return

        val merged = collectedPages.joinToString("\n<!-- classroom-page-break -->\n")
        val base64 = Base64.encodeToString(
            merged.toByteArray(Charsets.UTF_8),
            Base64.NO_WRAP
        )
        val token = ClassroomResultStore.put(base64)
        CookieManager.getInstance().flush()

        val data = Intent().putExtra(EXTRA_RESULT_TOKEN, token)
        setResult(Activity.RESULT_OK, data)
        finish()
    }

    // ==================== 余额扫描逻辑 ====================

    private fun startBalanceScan() {
        if (finishedOnce.get()) return
        balanceScanning = true
        lastCandidateBalance = ""
        stableBalanceHits = 0
        btnReadBalanceNow.text = getString(R.string.action_read_balance_now)
        mainHandler.removeCallbacks(balanceScanRunnable)
        // 延迟启动首次扫描：给门户 Vue/SPA 异步接口留出刷新时间，避免刚进页面抓到占位 0
        mainHandler.postDelayed(balanceScanRunnable, INITIAL_BALANCE_SCAN_DELAY_MS)
    }

    private fun stopBalanceScan() {
        balanceScanning = false
        lastCandidateBalance = ""
        stableBalanceHits = 0
        mainHandler.removeCallbacks(balanceScanRunnable)
    }

    private fun finishWithBalance(formattedAmount: String) {
        if (!finishedOnce.compareAndSet(false, true)) return
        stopBalanceScan()
        CookieManager.getInstance().flush()
        val data = Intent().putExtra(EXTRA_BALANCE, formattedAmount)
        setResult(Activity.RESULT_OK, data)
        finish()
    }

    // ==================== 内部采集桥接 ====================

    @Keep
    inner class PortalCaptureBridge {
        @Keep
        @JavascriptInterface
        fun onPageCaptured(
            html: String?,
            fingerprint: String?,
            hasNext: Boolean,
            captureMode: String?
        ) {
            runOnUiThread {
                if ((mode != MODE_CLASSROOM && mode != MODE_TIMETABLE) || isFinishing || isDestroyed) return@runOnUiThread

                val safeHtml = html.orEmpty()
                val fp = fingerprint?.ifBlank { safeHtml.length.toString() } ?: safeHtml.length.toString()

                if (safeHtml.isBlank()) {
                    if (autoPaginating) {
                        stopAutoPagination(resetButtons = false)
                        if (collectedPages.isNotEmpty()) {
                            finalizeAndReturnClassroom()
                        } else {
                            updateClassroomUi()
                            Toast.makeText(
                                this@PortalWebViewActivity,
                                R.string.classroom_capture_empty,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    } else {
                        Toast.makeText(
                            this@PortalWebViewActivity,
                            R.string.classroom_capture_empty,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    return@runOnUiThread
                }

                if (mode == MODE_TIMETABLE) {
                    collectedPages.clear()
                    collectedPages.add(safeHtml)
                    finalizeAndReturnClassroom()
                    return@runOnUiThread
                }

                val isNew = collectedFingerprints.add(fp)
                if (isNew) {
                    collectedPages.add(safeHtml)
                }
                lastCapturedFingerprint = fp

                when (captureMode) {
                    CAPTURE_MODE_STAGE -> {
                        updateClassroomUi()
                        val msg = if (isNew) {
                            getString(R.string.classroom_page_staged_toast, collectedPages.size)
                        } else {
                            getString(R.string.classroom_page_dup_toast)
                        }
                        Toast.makeText(this@PortalWebViewActivity, msg, Toast.LENGTH_SHORT).show()
                    }

                    CAPTURE_MODE_SINGLE_AND_FINISH,
                    CAPTURE_MODE_APPEND_AND_FINISH -> {
                        finalizeAndReturnClassroom()
                    }

                    CAPTURE_MODE_AUTO_LOOP -> {
                        updateClassroomUi()
                        if (!autoPaginating || !hasNext || !isNew || collectedPages.size >= MAX_AUTO_PAGES) {
                            stopAutoPagination(resetButtons = false)
                            finalizeAndReturnClassroom()
                            return@runOnUiThread
                        }
                        waitingForNextPage = true
                        pollAttempts = 0
                        webView.evaluateJavascript(JS_CLICK_NEXT_PAGE, null)
                        mainHandler.removeCallbacks(pollNextPageRunnable)
                        mainHandler.postDelayed(pollNextPageRunnable, POLL_INTERVAL_MS)
                    }
                }
            }
        }

        @Keep
        @JavascriptInterface
        fun onFingerprintChecked(currentFingerprint: String?) {
            runOnUiThread {
                if (mode != MODE_CLASSROOM || !autoPaginating || !waitingForNextPage) return@runOnUiThread
                val fp = currentFingerprint.orEmpty()
                if (fp.isNotBlank() && fp != lastCapturedFingerprint) {
                    waitingForNextPage = false
                    mainHandler.removeCallbacks(pollNextPageRunnable)
                    requestClassroomCapture(CAPTURE_MODE_AUTO_LOOP)
                }
            }
        }

        @Keep
        @JavascriptInterface
        fun onNextClickResult(clicked: Boolean) {
            runOnUiThread {
                if (mode == MODE_CLASSROOM && !clicked && autoPaginating) {
                    stopAutoPagination(resetButtons = false)
                    finalizeAndReturnClassroom()
                }
            }
        }

        @Keep
        @JavascriptInterface
        fun onBalanceFound(rawAmount: String?, isManual: Boolean) {
            if (mode != MODE_BALANCE || finishedOnce.get()) return
            val cleaned = rawAmount?.trim() ?: return
            if (!BALANCE_PATTERN.matches(cleaned)) return
            val numeric = cleaned.toDoubleOrNull() ?: return
            val formatted = String.format(java.util.Locale.US, "%.2f", numeric)

            runOnUiThread {
                if (isFinishing || isDestroyed || finishedOnce.get()) return@runOnUiThread

                // 手动点击底部按钮：尊重用户当前看到的画面（即使真实余额确为 0.00 也立即带回）
                if (isManual) {
                    finishWithBalance(formatted)
                    return@runOnUiThread
                }

                // 自动扫描模式：绝不自动抓取 0 / 0.00（门户异步刷新前常显示 0 占位）
                if (numeric <= 0.0) {
                    lastCandidateBalance = ""
                    stableBalanceHits = 0
                    tvStatus.text = getString(R.string.balance_waiting_zero_hint)
                    btnReadBalanceNow.text = getString(R.string.action_read_balance_now)
                    return@runOnUiThread
                }

                // 非零余额：需连续多次扫描结果一致（防止数字滚动动画中途抢抓）才自动返回
                if (formatted == lastCandidateBalance) {
                    stableBalanceHits += 1
                } else {
                    lastCandidateBalance = formatted
                    stableBalanceHits = 1
                }

                tvStatus.text = getString(R.string.balance_stabilizing_hint, formatted)
                btnReadBalanceNow.text = getString(R.string.action_confirm_balance_now, formatted)

                if (stableBalanceHits >= REQUIRED_STABLE_BALANCE_HITS) {
                    finishWithBalance(formatted)
                }
            }
        }

        @Keep
        @JavascriptInterface
        fun onManualBalanceNotFound() {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(
                        this@PortalWebViewActivity,
                        R.string.balance_manual_not_found_toast,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
    }

    override fun onStop() {
        super.onStop()
        CookieManager.getInstance().flush()
    }

    override fun onDestroy() {
        stopAutoPagination(resetButtons = false)
        stopBalanceScan()
        CookieManager.getInstance().flush()
        webView.removeJavascriptInterface(CAPTURE_BRIDGE_NAME)
        webView.destroy()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URL = "extra_portal_url"
        const val EXTRA_MODE = "extra_portal_mode"
        const val MODE_CLASSROOM = "classroom"
        const val MODE_BALANCE = "balance"
        const val MODE_TIMETABLE = "timetable"
        const val MODE_BROWSE = "browse"

        const val EXTRA_RESULT_TOKEN = "extra_classroom_result_token"
        const val EXTRA_BALANCE = "extra_balance_yuan"
        const val EXTRA_ERROR_REASON = "extra_balance_error"

        private const val CAPTURE_BRIDGE_NAME = "PortalCapture"

        private const val CAPTURE_MODE_STAGE = "stage"
        private const val CAPTURE_MODE_SINGLE_AND_FINISH = "single"
        private const val CAPTURE_MODE_APPEND_AND_FINISH = "append_finish"
        private const val CAPTURE_MODE_AUTO_LOOP = "auto"

        private const val MAX_AUTO_PAGES = 25
        private const val POLL_INTERVAL_MS = 550L
        private const val MAX_POLL_ATTEMPTS = 9

        private const val INITIAL_BALANCE_SCAN_DELAY_MS = 2500L
        private const val BALANCE_SCAN_INTERVAL_MS = 1100L
        private const val REQUIRED_STABLE_BALANCE_HITS = 3
        private val BALANCE_PATTERN = Regex("^[0-9]{1,6}(\\.[0-9]{1,2})?$")
        private val INTRANET_FALLBACK_HOSTS = setOf(
            "jwglxt.njupt.edu.cn",
            "ehall.njupt.edu.cn",
            "my.njupt.edu.cn",
            "shurp.njupt.edu.cn"
        )

        fun createIntent(context: Context, url: String, mode: String): Intent {
            return Intent(context, PortalWebViewActivity::class.java).apply {
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_MODE, mode)
            }
        }

        private const val JS_CAPTURE_PAGE_TEMPLATE = """
            (function() {
              function collectDocs(doc, list) {
                try {
                  if (!doc || !doc.documentElement) return;
                  list.push(doc);
                  var frames = doc.querySelectorAll('iframe, frame');
                  for (var i = 0; i < frames.length; i++) {
                    try {
                      var cd = frames[i].contentDocument ||
                        (frames[i].contentWindow && frames[i].contentWindow.document);
                      if (cd && cd.documentElement) collectDocs(cd, list);
                    } catch (e) {}
                  }
                } catch (e) {}
              }

              function isVisible(el) {
                if (!el) return false;
                var style = el.ownerDocument && el.ownerDocument.defaultView
                  ? el.ownerDocument.defaultView.getComputedStyle(el)
                  : null;
                if (style && (style.display === 'none' || style.visibility === 'hidden')) return false;
                var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
                return !rect || (rect.width > 0 && rect.height > 0);
              }

              function isDisabled(el) {
                if (!el) return true;
                if (el.disabled) return true;
                var cls = String(el.className || '');
                if (/disabled|ui-state-disabled|layui-disabled|is-disabled|active-none/i.test(cls)) return true;
                if (el.getAttribute && el.getAttribute('aria-disabled') === 'true') return true;
                var parent = el.parentElement;
                if (parent && /disabled|ui-state-disabled/i.test(String(parent.className || ''))) return true;
                return false;
              }

              function findNextButton(docs) {
                var selectors = [
                  '#next_pager', '#next_tabGrid', '[id^="next_"]',
                  '.ui-pg-button[title*="下一"]', '.ui-pg-button[title*="Next"]',
                  '.layui-laypage-next', '.btn-next', '.ant-pagination-next button',
                  'a.next', 'button.next', 'li.next > a'
                ];
                for (var d = 0; d < docs.length; d++) {
                  var doc = docs[d];
                  for (var s = 0; s < selectors.length; s++) {
                    var el = doc.querySelector(selectors[s]);
                    if (el && isVisible(el) && !isDisabled(el)) return el;
                  }
                  var candidates = doc.querySelectorAll('a, button, span, input[type="button"]');
                  for (var i = 0; i < candidates.length; i++) {
                    var c = candidates[i];
                    var txt = String(c.innerText || c.value || c.title || '').replace(/\s+/g, '');
                    if (/^(下一页|下页|Next|>|›|»)$/i.test(txt) && isVisible(c) && !isDisabled(c)) {
                      return c;
                    }
                  }
                }
                return null;
              }

              function tableFingerprint(docs) {
                var chunks = [];
                for (var d = 0; d < docs.length; d++) {
                  var tables = docs[d].querySelectorAll('table');
                  for (var t = 0; t < tables.length; t++) {
                    var txt = String(tables[t].innerText || '').replace(/\s+/g, ' ').trim();
                    if (txt.length > 20) chunks.push(txt);
                  }
                }
                var joined = chunks.join('|');
                return joined.length + ':' + joined.slice(0, 600) + ':' + joined.slice(-300);
              }

              var docs = [];
              collectDocs(document, docs);
              var htmlParts = [];
              for (var i = 0; i < docs.length; i++) {
                if (i > 0) htmlParts.push('\n<!-- same-origin-iframe-' + i + ' -->\n');
                htmlParts.push(docs[i].documentElement.outerHTML || '');
              }
              var merged = htmlParts.join('\n');
              var fp = tableFingerprint(docs);
              var hasNext = !!findNextButton(docs);
              if (window.PortalCapture && typeof window.PortalCapture.onPageCaptured === 'function') {
                window.PortalCapture.onPageCaptured(merged, fp, hasNext, '__MODE__');
              }
            })();
        """

        private const val JS_CHECK_FINGERPRINT = """
            (function() {
              function collectDocs(doc, list) {
                try {
                  if (!doc || !doc.documentElement) return;
                  list.push(doc);
                  var frames = doc.querySelectorAll('iframe, frame');
                  for (var i = 0; i < frames.length; i++) {
                    try {
                      var cd = frames[i].contentDocument ||
                        (frames[i].contentWindow && frames[i].contentWindow.document);
                      if (cd && cd.documentElement) collectDocs(cd, list);
                    } catch (e) {}
                  }
                } catch (e) {}
              }
              var docs = [];
              collectDocs(document, docs);
              var chunks = [];
              for (var d = 0; d < docs.length; d++) {
                var tables = docs[d].querySelectorAll('table');
                for (var t = 0; t < tables.length; t++) {
                  var txt = String(tables[t].innerText || '').replace(/\s+/g, ' ').trim();
                  if (txt.length > 20) chunks.push(txt);
                }
              }
              var joined = chunks.join('|');
              var fp = joined.length + ':' + joined.slice(0, 600) + ':' + joined.slice(-300);
              if (window.PortalCapture && typeof window.PortalCapture.onFingerprintChecked === 'function') {
                window.PortalCapture.onFingerprintChecked(fp);
              }
            })();
        """

        private const val JS_CLICK_NEXT_PAGE = """
            (function() {
              function collectDocs(doc, list) {
                try {
                  if (!doc || !doc.documentElement) return;
                  list.push(doc);
                  var frames = doc.querySelectorAll('iframe, frame');
                  for (var i = 0; i < frames.length; i++) {
                    try {
                      var cd = frames[i].contentDocument ||
                        (frames[i].contentWindow && frames[i].contentWindow.document);
                      if (cd && cd.documentElement) collectDocs(cd, list);
                    } catch (e) {}
                  }
                } catch (e) {}
              }
              function isVisible(el) {
                if (!el) return false;
                var style = el.ownerDocument && el.ownerDocument.defaultView
                  ? el.ownerDocument.defaultView.getComputedStyle(el)
                  : null;
                if (style && (style.display === 'none' || style.visibility === 'hidden')) return false;
                var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
                return !rect || (rect.width > 0 && rect.height > 0);
              }
              function isDisabled(el) {
                if (!el) return true;
                if (el.disabled) return true;
                var cls = String(el.className || '');
                if (/disabled|ui-state-disabled|layui-disabled|is-disabled|active-none/i.test(cls)) return true;
                if (el.getAttribute && el.getAttribute('aria-disabled') === 'true') return true;
                var parent = el.parentElement;
                if (parent && /disabled|ui-state-disabled/i.test(String(parent.className || ''))) return true;
                return false;
              }
              var docs = [];
              collectDocs(document, docs);
              var selectors = [
                '#next_pager', '#next_tabGrid', '[id^="next_"]',
                '.ui-pg-button[title*="下一"]', '.ui-pg-button[title*="Next"]',
                '.layui-laypage-next', '.btn-next', '.ant-pagination-next button',
                'a.next', 'button.next', 'li.next > a'
              ];
              var target = null;
              for (var d = 0; d < docs.length && !target; d++) {
                var doc = docs[d];
                for (var s = 0; s < selectors.length && !target; s++) {
                  var el = doc.querySelector(selectors[s]);
                  if (el && isVisible(el) && !isDisabled(el)) target = el;
                }
                if (!target) {
                  var candidates = doc.querySelectorAll('a, button, span, input[type="button"]');
                  for (var i = 0; i < candidates.length; i++) {
                    var c = candidates[i];
                    var txt = String(c.innerText || c.value || c.title || '').replace(/\s+/g, '');
                    if (/^(下一页|下页|Next|>|›|»)$/i.test(txt) && isVisible(c) && !isDisabled(c)) {
                      target = c;
                      break;
                    }
                  }
                }
              }
              var clicked = false;
              if (target) {
                try {
                  target.click();
                  clicked = true;
                } catch (e) {}
              }
              if (window.PortalCapture && typeof window.PortalCapture.onNextClickResult === 'function') {
                window.PortalCapture.onNextClickResult(clicked);
              }
            })();
        """

        private fun buildFindBalanceJs(isManual: Boolean): String = """
            (function() {
              var isManual = ${isManual};
              if (!isManual && document.readyState && document.readyState !== 'complete') {
                return;
              }

              function collectDocs(doc, out) {
                try {
                  if (!doc || !doc.body) return;
                  out.push(doc);
                  var frames = doc.querySelectorAll('iframe, frame');
                  for (var i = 0; i < frames.length; i++) {
                    try {
                      var cd = frames[i].contentDocument ||
                        (frames[i].contentWindow && frames[i].contentWindow.document);
                      if (cd && cd.body) collectDocs(cd, out);
                    } catch (e) {}
                  }
                } catch (e) {}
              }

              function cleanCandidateSegment(seg, kw) {
                var s = String(seg || '').split(kw).join(' ');
                // 去除日期、时间以及非金额类的数量词（如 0本、0条、0节、0封、0项）
                s = s.replace(/\d{4}[-/.年]\d{1,2}[-/.月]\d{1,2}日?/g, ' ');
                s = s.replace(/\d{1,2}:\d{2}(?::\d{2})?/g, ' ');
                s = s.replace(/\d+\s*(?:条|封|个|本|节|次|门|项|人|天|周|篇|张)/g, ' ');
                return s.trim();
              }

              function pickAmountFromSegment(seg, kw) {
                var s = cleanCandidateSegment(seg, kw);
                if (!s) return null;
                // 若紧邻出现加载中或横线占位且无货币数字，判定为仍在加载
                if (/(加载中|获取中|查询中|刷新中|loading)/i.test(s)) return null;

                // 优先匹配带 ¥/￥ 或「元」或标准两位小数的金额
                var mStrong = /(?:[¥￥]\s*([0-9]{1,5}(?:\.[0-9]{1,2})?))|(([0-9]{1,5}\.[0-9]{1,2})\s*元?)|(([0-9]{1,5})\s*元)/.exec(s);
                if (mStrong) {
                  return mStrong[1] || mStrong[3] || mStrong[5] || null;
                }
                if (/^[-—\s.]+$/.test(s)) return null;
                var mPlain = /(?:^|[^\d.])([0-9]{1,5}(?:\.[0-9]{1,2})?)(?!\d)/.exec(s);
                return mPlain ? mPlain[1] : null;
              }

              var OTHER_WIDGET_RE = /(待办|消息|未读|图书|借阅|课程|课表|邮件|邮箱|通知|公告|学分|绩点|排名|考勤)/;

              function findInDomByKeyword(doc, kw) {
                var nodes = doc.body.querySelectorAll('span, div, p, li, td, a, label, strong, b, em');
                for (var i = 0; i < nodes.length; i++) {
                  var el = nodes[i];
                  if (el.children && el.children.length > 5) continue;
                  var own = String(el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim();
                  if (!own || own.indexOf(kw) === -1 || own.length > 60) continue;

                  // 先在当前节点自身找，再向上找小型卡片容器（严禁跨入含其它指标词的父容器）
                  var cur = el;
                  for (var up = 0; up < 4 && cur; up++) {
                    var boxTxt = String(cur.innerText || cur.textContent || '').replace(/\s+/g, ' ').trim();
                    if (boxTxt.length > 96) break;
                    var stripped = boxTxt.split(kw).join(' ').trim();
                    if (up > 0 && OTHER_WIDGET_RE.test(stripped)) break;
                    if (/(加载中|获取中|查询中|刷新中|loading|--|——)/i.test(stripped) && !/[0-9]/.test(stripped)) {
                      return '__LOADING__';
                    }
                    var found = pickAmountFromSegment(boxTxt, kw);
                    if (found !== null) return found;
                    cur = cur.parentElement;
                  }
                }
                return null;
              }

              function findInLinesByKeyword(doc, kw) {
                var raw = String(doc.body.innerText || doc.body.textContent || '');
                if (raw.indexOf(kw) === -1) return null;
                var lines = raw.split(/[\r\n]+/);
                for (var i = 0; i < lines.length; i++) {
                  var line = lines[i].trim();
                  if (line.indexOf(kw) === -1) continue;
                  var win = [
                    i > 0 ? lines[i - 1].trim() : '',
                    line,
                    i + 1 < lines.length ? lines[i + 1].trim() : ''
                  ].filter(function(x) {
                    return x.length > 0 && x.length <= 40 && !/(待办|消息|图书|课程|邮件|通知|学分|绩点)/.test(x);
                  }).join(' ');
                  var found = pickAmountFromSegment(win, kw);
                  if (found !== null) return found;
                }
                return null;
              }

              var docs = [];
              collectDocs(document, docs);
              var keywords = ['校园卡余额', '一卡通余额', '电子钱包余额', '卡余额'];
              var amount = null;

              for (var d = 0; d < docs.length && !amount; d++) {
                for (var k = 0; k < keywords.length && !amount; k++) {
                  var domRes = findInDomByKeyword(docs[d], keywords[k]);
                  if (domRes === '__LOADING__') {
                    amount = null;
                    d = docs.length;
                    break;
                  }
                  amount = domRes || findInLinesByKeyword(docs[d], keywords[k]);
                }
              }

              if (amount !== null && window.PortalCapture && typeof window.PortalCapture.onBalanceFound === 'function') {
                window.PortalCapture.onBalanceFound(amount, isManual);
              } else if (isManual && window.PortalCapture && typeof window.PortalCapture.onManualBalanceNotFound === 'function') {
                window.PortalCapture.onManualBalanceNotFound();
              }
            })();
        """

        private val JS_FIND_BALANCE_AUTO = buildFindBalanceJs(isManual = false)
        private val JS_FIND_BALANCE_MANUAL = buildFindBalanceJs(isManual = true)
    }
}
