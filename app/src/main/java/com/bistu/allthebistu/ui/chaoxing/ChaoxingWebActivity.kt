package com.bistu.allthebistu.ui.chaoxing

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import com.bistu.allthebistu.data.prefs.AppSettings
import com.bistu.allthebistu.data.prefs.SettingsStore
import com.bistu.allthebistu.ui.theme.Study1Theme

/**
 * 用内置 WebView 打开超星的某个页面（作业详情、考试入口…）。
 *
 * **为什么不丢给系统浏览器**：超星的详情页要靠登录 Cookie 才打得开，
 * 系统浏览器是另一个进程、另一套 Cookie，跳过去只会看到登录页 ——
 * 用户刚在 App 里登过，再被要求登一次会以为登了个寂寞。
 * 这里用的 WebView 和登录页共享同一个 [CookieManager]，会话直接复用。
 *
 * 和登录页的区别：这是**看内容**的页面，不是表单，所以老老实实白底 + 顶栏，
 * 不做透明剥离那一套（那套是为了让登录表单融进渐变，内容页反而看不清）。
 */
class ChaoxingWebActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val url = intent.getStringExtra(EXTRA_URL).orEmpty()
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()

        setContent {
            // 和登录页同一个理由：不把用户选的主题传进去，标题栏会出现白字压白底
            val context = LocalContext.current
            val settingsStore = remember { SettingsStore(context) }
            val settings by settingsStore.settings.collectAsState(initial = AppSettings())

            Study1Theme(themeMode = settings.themeMode, uiStyle = settings.uiStyle) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    ChaoxingWebScreen(
                        url = url,
                        title = title,
                        onBack = { finish() },
                        onWebViewCreated = { webViewRef = it }
                    )
                }
            }
        }

        // 网页里有链接会一直往里跳，返回键应该先回退网页，退到底才关页
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    val web = webViewRef
                    if (web != null && web.canGoBack()) web.goBack() else finish()
                }
            }
        )
    }

    private var webViewRef: WebView? = null

    @Composable
    private fun ChaoxingWebScreen(
        url: String,
        title: String,
        onBack: () -> Unit,
        onWebViewCreated: (WebView) -> Unit
    ) {
        val colors = MaterialTheme.colorScheme
        var loading by remember { mutableStateOf(true) }
        val view = LocalView.current
        val darkBackground = colors.background.luminance() < 0.5f

        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkBackground
                isAppearanceLightNavigationBars = !darkBackground
            }
        }

        Column(Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "← 返回",
                    fontSize = 13.sp,
                    color = colors.onBackground,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onBack)
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                )
                Text(
                    text = title.ifBlank { "学习通" },
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onBackground,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 64.dp)
                )
            }

            Box(Modifier.fillMaxWidth().height(2.dp)) {
                if (loading) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(2.dp),
                        color = colors.primary,
                        trackColor = Color.Transparent
                    )
                }
            }

            AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .windowInsetsPadding(WindowInsets.navigationBars),
                factory = { ctx ->
                    createWebView(ctx, url) { _, _ ->
                        loading = false
                        // 不拿网页标题覆盖我们传进来的标题：超星的详情页标题常常是
                        // 空、是「404」、或者一长串课程名，反而把「第三章习题」这种
                        // 用户真正需要的信息挤掉
                    }.also(onWebViewCreated)
                }
            )
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(
        ctx: Context,
        url: String,
        onFinished: (String, String) -> Unit
    ): WebView {
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)

        val web = WebView(ctx)
        // 同上：实例级设置必须落在真正加载页面的那个 WebView 上，
        // 作业详情页里有跨域 iframe（附件预览），第三方 Cookie 不放行会显示空白
        cm.setAcceptThirdPartyCookies(web, true)

        return web.apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            // 详情页里有附件预览，允许混合内容，否则 http 资源会被拦成空白
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            setBackgroundColor(AndroidColor.WHITE)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: android.webkit.WebResourceRequest?
                ): Boolean {
                    val uri = request?.url ?: return false
                    val scheme = uri.scheme?.lowercase().orEmpty()
                    if (scheme != "http" && scheme != "https") {
                        return true
                    }
                    return false
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    onFinished(url.orEmpty(), view?.title.orEmpty())
                }
            }
            loadUrl(url)
        }
    }

    companion object {
        private const val EXTRA_URL = "extra_web_url"
        private const val EXTRA_TITLE = "extra_web_title"

        fun start(context: Context, url: String, title: String) {
            val normalized = normalizeUrl(url) ?: return
            context.startActivity(
                Intent(context, ChaoxingWebActivity::class.java)
                    .putExtra(EXTRA_URL, normalized)
                    .putExtra(EXTRA_TITLE, title)
            )
        }

        /**
         * 把解析出来的「作业/考试链接」修成能直接加载的绝对地址。
         *
         * 三种情况都见过：
         *  1. 完整地址 `https://mooc1.chaoxing.com/...`
         *  2. 站点相对路径 `/mooc-ans/work/doHomeWorkNew?...`
         *  3. **`li[data]` 里裹着一坨 JSON**：`{"url":"https://...","workId":...}`
         *     —— 直接把这一整串丢给 WebView 会显示空白页，所以要从中抠出 http 开头那段。
         *
         * 修不出来返回 null，调用方给个 Toast，别去加载一个必然失败的空地址。
         */
        fun normalizeUrl(raw: String?): String? {
            var s = raw?.trim().orEmpty()
            if (s.isEmpty()) return null

            val httpIndex = s.indexOf("http")
            if (httpIndex > 0) {
                s = s.substring(httpIndex).takeWhile {
                    !it.isWhitespace() && it != '"' && it != '\'' && it != ',' && it != '}'
                }
            }
            val candidate = when {
                s.startsWith("https://", ignoreCase = true) || s.startsWith("http://", ignoreCase = true) -> s
                s.startsWith("//") -> "https:$s"
                s.startsWith("/") -> "https://mooc1.chaoxing.com$s"
                s.contains(".") && !s.contains("://") -> "https://$s"
                else -> return null
            }
            val uri = runCatching { android.net.Uri.parse(candidate) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase().orEmpty()
            return if ((scheme == "https" || scheme == "http") && !uri.host.isNullOrBlank()) candidate else null
        }
    }
}
