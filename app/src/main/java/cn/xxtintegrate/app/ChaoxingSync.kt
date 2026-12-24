package cn.xxtintegrate.app

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal data class SyncedTask(
    val id: String,
    val course: String,
    val title: String,
    val kind: String,
    val status: String,
    val due: String,
    val completed: Boolean,
    val pending: Boolean
) {
    fun toJson() = JSONObject().put("id", id).put("course", course).put("title", title)
        .put("kind", kind).put("status", status).put("due", due)
        .put("completed", completed).put("pending", pending)
        .put("source", "chaoxing")
}

@SuppressLint("SetJavaScriptEnabled")
internal class ChaoxingSync(private val context: Context) {
    private var activeView: WebView? = null
    val webView: WebView
        get() = activeView ?: WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.userAgentString = settings.userAgentString + " XXTIntegrate/0.2"
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            activeView = this
        }

    init {
        CookieManager.getInstance().setAcceptCookie(true)
    }

    val hasSession: Boolean
        get() = CookieManager.getInstance().getCookie("https://mooc1-api.chaoxing.com")
            ?.let { it.contains("_uid=") || it.contains("UID=") || it.contains("uid=") } == true

    fun login(onLoggedIn: () -> Unit) {
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                val host = android.net.Uri.parse(url ?: "").host.orEmpty()
                if (host.endsWith(".chaoxing.com") && !host.startsWith("passport") && hasSession) {
                    onLoggedIn()
                }
            }
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                val uri = android.net.Uri.parse(url ?: "")
                return uri.scheme != "https" || !uri.host.orEmpty().endsWith(".chaoxing.com")
            }
        }
        webView.loadUrl(LOGIN_URL)
    }

    fun stopLogin() {
        activeView?.apply {
            webViewClient = WebViewClient()
            stopLoading()
        }
    }

    suspend fun sync(cached: List<SyncedTask>, onStage: (String) -> Unit): SyncResult = withContext(Dispatchers.Main) {
        if (!hasSession) throw LoginRequired()
        val pages = TaskPages(webView)
        withTimeoutOrNull(25_000) { pages.read(cached, onStage) }
            ?: throw PageFailure("同步超时，请检查网络后重试", pages.diagnostics)
    }

    fun clearSession() {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        activeView?.clearCache(true)
    }

    fun release(view: WebView) {
        if (activeView === view) activeView = null
        view.webViewClient = WebViewClient()
        view.stopLoading()
        view.destroy()
    }

    companion object {
        private const val LOGIN_URL =
            "https://passport2.chaoxing.com/login?fid=0&refer=https%3A%2F%2Fmooc1-api.chaoxing.com%2Fwork%2Fstu-work"
    }
}
