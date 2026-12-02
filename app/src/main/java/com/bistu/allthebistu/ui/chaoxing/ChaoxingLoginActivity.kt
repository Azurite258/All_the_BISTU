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
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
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
import androidx.compose.runtime.LaunchedEffect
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
import com.bistu.allthebistu.data.chaoxing.ChaoxingSession
import com.bistu.allthebistu.data.prefs.AppSettings
import com.bistu.allthebistu.data.prefs.SettingsStore
import com.bistu.allthebistu.ui.theme.AppWallpaper
import com.bistu.allthebistu.ui.theme.Study1Theme
import com.bistu.allthebistu.ui.theme.StyleGlow
import com.bistu.allthebistu.ui.theme.WallpaperBackdrop

/**
 * 超星登录页（内嵌 WebView）。
 *
 * 为什么不用原生登录框：超星网页版的密码是 AES 加密提交的，还会随机要验证码、
 * 弹"异地登录"确认。用 WebView 让用户自己登，代码只负责**事后把 Cookie 抓走**，
 * 密码不经过我们任何一行代码——教务登录也是这个思路，保持一致。
 *
 * 登录成功判定：Cookie 里出现 `_uid`/`UID`（学习通登录后的必有字段）。
 * 页面停在 i.chaoxing.com 或 space 首页时自动收 Cookie 并退出；
 * 判定不准时用户也可以点右上角「完成登录」手动收。
 *
 * **界面为什么包一层卡片**：网页本身是超星的纯白移动页，直接铺满屏幕会跟
 * 全 App 的渐变玻璃风格割裂（白底一直顶到状态栏，我们的标题还是白字，啥也看不见）。
 * 所以做成「渐变背景 + 圆角白卡」，网页只活在卡里，观感上它就是本 App 的一张卡。
 */
class ChaoxingLoginActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            // 必须把用户选的主题/风格传进去：直接用 Study1Theme 默认值会「跟随系统」，
            // 系统深色 + 浅色壁纸 = 白字压白底，整个标题栏直接看不见。
            val context = LocalContext.current
            val settingsStore = remember { SettingsStore(context) }
            val settings by settingsStore.settings.collectAsState(initial = AppSettings())
            LaunchedEffect(Unit) { AppWallpaper.refresh(context) }

            Study1Theme(themeMode = settings.themeMode, uiStyle = settings.uiStyle) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = if (AppWallpaper.enabled) Color.Transparent
                    else MaterialTheme.colorScheme.surface
                ) {
                    Box(Modifier.fillMaxSize()) {
                        // 跟主界面同一套背景：壁纸优先，没设壁纸就铺风格自带的光晕。
                        // 少了这一层，背景就是一整张白纸，白卡片的圆角和层次全看不出来。
                        WallpaperBackdrop(scrim = settings.wallpaperScrim)
                        if (!AppWallpaper.enabled) StyleGlow()

                        ChaoxingLoginScreen(
                            onBack = { finish() },
                            onCollected = { count ->
                                Toast.makeText(this@ChaoxingLoginActivity, "登录成功，已保存 $count 个域名的登录态", Toast.LENGTH_SHORT).show()
                                finish()
                            }
                        )
                    }
                }
            }
        }
    }

    companion object {
        private const val LOGIN_URL =
            "https://passport2.chaoxing.com/login?fid=&refer=https%3A%2F%2Fi.chaoxing.com"

        /**
         * 逐层把「纯白背景」抹成透明。
         *
         * 为什么不是一行 CSS：超星的白底不是画在 `body` 上的，而是某几层容器各自铺白，
         * 只改 html/body 看不出效果。所以遍历一遍，凡是计算样式是纯白的容器就掏空；
         * 输入框/按钮/图片跳过（那些白是控件本身的样子，掏了就废了）。
         * 只动背景，不增删节点、不拦截事件，最坏情况也只是"没变化"。
         */
        private const val STRIP_WHITE_JS = """
            (function () {
              try {
                document.documentElement.style.setProperty('background', 'transparent', 'important');
                if (!document.body) return;
                document.body.style.setProperty('background-color', 'transparent', 'important');
                var all = document.body.querySelectorAll('*');
                for (var i = 0; i < all.length; i++) {
                  var el = all[i];
                  var tag = el.tagName.toLowerCase();
                  if (tag === 'input' || tag === 'button' || tag === 'img' ||
                      tag === 'textarea' || tag === 'canvas' || tag === 'svg') continue;
                  var bg = window.getComputedStyle(el).backgroundColor;
                  if (bg === 'rgb(255, 255, 255)' || bg === 'rgb(250, 250, 250)') {
                    el.style.setProperty('background-color', 'transparent', 'important');
                    el.style.setProperty('background-image', 'none', 'important');
                    el.style.setProperty('box-shadow', 'none', 'important');
                  }
                }
              } catch (e) { /* 页面结构变了就算了，登录本身不受影响 */ }
            })();
        """

        fun start(context: Context) {
            context.startActivity(Intent(context, ChaoxingLoginActivity::class.java))
        }
    }

    @Composable
    private fun ChaoxingLoginScreen(onBack: () -> Unit, onCollected: (Int) -> Unit) {
        val colors = MaterialTheme.colorScheme
        var loading by remember { mutableStateOf(true) }
        val view = LocalView.current

        // 背景是浅色渐变，状态栏/导航栏图标必须跟着变深，否则白底白图标等于没有
        val darkBackground = colors.background.luminance() < 0.5f
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkBackground
                isAppearanceLightNavigationBars = !darkBackground
            }
        }

        /** @return 真的收到并落盘了才返回 true —— 调用方靠这个决定要不要放开「正在退出」的闸门 */
        fun collectAndExit(): Boolean {
            val map = mutableMapOf<String, String>()
            val cm = CookieManager.getInstance()
            ChaoxingSession.HOSTS.forEach { host ->
                val cookie = runCatching { cm.getCookie("https://$host") }.getOrNull()
                if (!cookie.isNullOrBlank()) map[host] = cookie
            }
            if (map.isEmpty()) {
                Toast.makeText(this, "还没拿到登录态，请先在页面里登录", Toast.LENGTH_SHORT).show()
                return false
            }
            ChaoxingSession(this).save(map)
            onCollected(map.size)
            return true
        }

        /** 已经登上了吗（Cookie 里有 _uid/UID 就算） */
        fun hasLoginCookie(): Boolean {
            val cookie = CookieManager.getInstance().getCookie("https://i.chaoxing.com").orEmpty()
            return cookie.contains("_uid=") || cookie.contains("UID=")
        }

        /**
         * 返回键：已经登上就顺手把 Cookie 存了再退，没登上就直接退。
         *
         * 这是「自动退出」的兜底 —— 万一登录后落在我们没识别的地址上，
         * 用户点返回也不会白登一次，不需要额外摆一个按钮教他点什么。
         */
        fun back() {
            if (hasLoginCookie()) collectAndExit() else onBack()
        }

        Column(Modifier.fillMaxSize()) {
            // ── 顶栏：左边返回、中间标题，右边留空（不摆任何多余按钮） ──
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
                        .clickable { back() }
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                )
                Text(
                    text = "登录超星学习通",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onBackground,
                    modifier = Modifier.align(Alignment.Center)
                )
            }

            // ── 加载进度：只在加载时占 2dp，不占版面 ──
            Box(Modifier.fillMaxWidth().height(2.dp)) {
                if (loading) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(2.dp),
                        color = colors.primary,
                        trackColor = Color.Transparent
                    )
                }
            }

            // ── 网页：整页透明，表单直接浮在渐变上（不包白卡） ──
            AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .windowInsetsPadding(WindowInsets.navigationBars),
                factory = { ctx ->
                    createWebView(
                        ctx,
                        // 深色模式下不拆白底：网页里的字是深色的，落在深色渐变上会看不清。
                        // 浅色下拆掉白底 = 表单浮在渐变上；深色下保留白底 = 一张白卡，都可读。
                        stripWhite = !darkBackground,
                        onLoading = { loading = it },
                        onLoginDone = { collectAndExit() }
                    )
                }
            )
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(
        ctx: Context,
        stripWhite: Boolean,
        onLoading: (Boolean) -> Unit,
        onLoginDone: () -> Boolean
    ): WebView {
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)

        val web = WebView(ctx)
        // 必须在**真正要用的那个** WebView 上调：setAcceptThirdPartyCookies 是实例级设置，
        // 原来写成 setAcceptThirdPartyCookies(WebView(ctx), true) —— 临时造一个再丢掉，
        // 等于一行都没设，第三方域（passport2 → i.chaoxing.com）的 Cookie 会被丢掉
        cm.setAcceptThirdPartyCookies(web, true)

        return web.apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            // UA 保持系统默认：手机上的 WebView 本来就是移动 UA，和抓 Cookie 的环境一致
            setBackgroundColor(AndroidColor.TRANSPARENT)
            isVerticalScrollBarEnabled = false
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    onLoading(true)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    // 把超星那层白底拆掉，让表单直接落在 App 的渐变上。
                    // 只改背景色/背景图，不动任何 DOM 结构与事件，登录流程不受影响。
                    if (stripWhite) view?.evaluateJavascript(STRIP_WHITE_JS, null)
                    onLoading(false)

                    // 登录成功就自动收 Cookie 并关页。判两次：
                    // 跳转刚完成时 Cookie 有时还没写进 CookieManager，隔 900ms 再判一次兜住这种情况
                    checkLoginDone(url, onLoginDone)
                    view?.postDelayed({ checkLoginDone(url, onLoginDone) }, 900)
                }
            }
            loadUrl(LOGIN_URL)
        }
    }

    /** 已经收过 Cookie 正在退出，防止两次判定重复触发（会连弹两个 Toast） */
    private var exiting = false

    /**
     * 是否已经登录成功。
     *
     * 判定条件两条同时满足：页面落在个人空间/课程页，且 Cookie 里有 `_uid`/`UID`
     * （学习通登录后的必有字段）。只看跳转不看 Cookie 会误判，只看 Cookie 会在
     * 「上次没退干净」时立刻退出，所以两个都要。
     *
     * @param onDone 收 Cookie 的动作，返回 true 表示真的存下来了。
     *   `exiting` 这个闸门只在「存成功」时才关死 —— 否则一次「Cookie 还没落盘」
     *   就会把闸门永久关上，后面页面再怎么跳转都不会再自动退出，用户只能手动点返回。
     */
    private fun checkLoginDone(url: String?, onDone: () -> Boolean) {
        if (exiting || url == null) return
        val uri = runCatching { android.net.Uri.parse(url) }.getOrNull() ?: return
        val host = uri.host?.lowercase().orEmpty()
        val path = uri.path.orEmpty()
        val onHome = host == "i.chaoxing.com" ||
            host == "mooc1.chaoxing.com" ||
            (host.endsWith(".chaoxing.com") && path.startsWith("/space/"))
        if (!onHome) return
        val cookie = CookieManager.getInstance().getCookie("https://i.chaoxing.com").orEmpty()
        if (!ChaoxingSession.hasKeyCookie(mapOf("i.chaoxing.com" to cookie))) return
        exiting = true
        if (!onDone()) exiting = false
    }
}
