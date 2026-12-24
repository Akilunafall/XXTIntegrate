package cn.xxtintegrate.app

import android.net.Uri
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import kotlin.coroutines.resume

internal class LoginRequired(val diagnostics: String = "") : IllegalStateException("请重新登录学习通")
internal class PageFailure(message: String, val diagnostics: String = "") : IllegalStateException(message)
internal data class SyncResult(val tasks: List<SyncedTask>, val warning: String?, val diagnostics: String)

private enum class ListPage(val label: String, val url: String, val timeout: Long) {
    COURSES("课程", "https://mooc1-api.chaoxing.com/mycourse/backclazzdata?view=json&mcode=", 3_500),
    HOMEWORK("作业", "https://mooc1-api.chaoxing.com/work/stu-work", 7_500),
    MOBILE("考试列表", "https://mooc1-api.chaoxing.com/exam-ans/exam/phone/examcode", 6_500),
    TABLE("考试表格", "https://mooc1.chaoxing.com/exam-ans/exam/test/examcode/examlist?edition=1&nohead=0&fid=", 6_500)
}

private class Snapshot(private val data: JSONObject) {
    val state = data.optString("state")
    val rows = data.optJSONArray("rows") ?: JSONArray()
    val candidates = data.optInt("candidates")
    val recognized get() = state == "empty" || state == "courses" || (state == "rows" && rows.length() > 0)
    val partial get() = state == "rows" && candidates > rows.length()
    // Only fixed labels and integer counts are allowed in a shareable report.
    fun description(): String = when (state) {
        "courses" -> "读到 ${rows.length()} 门"
        "rows" -> "候选 $candidates，读到 ${rows.length()}" + when (data.optString("source")) {
            "html" -> "（原始页面）"
            "frame" -> "（内嵌列表）"
            else -> ""
        }
        "empty" -> "页面明确显示为空"
        "fields" -> "候选 $candidates，缺少标题"
        "shell" -> "有列表，未加载出条目"
        "restricted" -> "需要验证或限制访问"
        "frame" -> "内嵌页未识别"
        "blank" -> "页面空白"
        "json" -> "数据格式未识别"
        else -> "页面结构未识别"
    } + if (!recognized && state != "restricted" && data.has("li")) {
        val fallback = when (data.optString("fallback")) {
            "failed" -> "原页加载失败"
            "read" -> "原页也未识别"
            else -> "原页未返回"
        }
        "（列表项 ${data.optInt("li")}，表格行 ${data.optInt("tr")}，内嵌页 ${data.optInt("frames")}，$fallback）"
    } else ""
}

/** One attached WebView is used sequentially. Neither page text nor URLs enter the report. */
internal class TaskPages(private val webView: WebView) {
    private val report = mutableListOf<String>()
    val diagnostics: String get() = report.joinToString("\n", prefix = "同步诊断 0.2.2\n")

    suspend fun read(cached: List<SyncedTask> = emptyList(), onStage: (String) -> Unit = {}): SyncResult {
        report.clear()
        val assets = webView.context.assets
        val reader = withContext(Dispatchers.IO) {
            assets.open("read-lists.js").bufferedReader().use { it.readText() }
        }
        val failures = linkedMapOf<ListPage, String>()
        suspend fun readPage(page: ListPage): Snapshot? {
            onStage("正在读取${page.label}")
            val snapshot = try {
                load(page, reader)
            } catch (_: LoginRequired) {
                report += "${page.label}：需要登录"
                // A login prompt on one list must not discard results from the other lists.
                failures[page] = "需要重新登录"
                return null
            } catch (error: PageFailure) {
                report += "${page.label}：${error.message}"
                failures[page] = error.message.orEmpty()
                return null
            }
            report += "${page.label}：${snapshot.description()}"
            if (!snapshot.recognized || snapshot.partial) {
                failures[page] = if (snapshot.partial) "部分条目未识别" else snapshot.description()
            }
            return snapshot.takeIf { it.recognized }
        }

        val courseRows = readPage(ListPage.COURSES)?.rows ?: JSONArray()
        val courseNames = buildMap {
            for (i in 0 until courseRows.length()) {
                val item = courseRows.getJSONObject(i)
                put(item.getString("id"), item.getString("name"))
            }
        }
        val homework = readPage(ListPage.HOMEWORK)
        val mobile = readPage(ListPage.MOBILE)
        val desktop = readPage(ListPage.TABLE)
        val problems = failures.filterKeys { it != ListPage.COURSES }
        val warning = problems.entries.joinToString("；") { (page, reason) -> "${page.label}：${reason.substringBefore('（')}" }
        if (homework == null && mobile == null && desktop == null) {
            if (problems.containsValue("需要重新登录")) throw LoginRequired(diagnostics)
            throw PageFailure(if (problems.containsValue("需要验证或限制访问")) "请在学习通完成验证后重试"
                else "作业和考试均未读到，请查看下方诊断", diagnostics)
        }
        val work = parseTasks(homework?.rows, "作业", courseNames)
        val exams = mergeExams(parseTasks(mobile?.rows, "考试", courseNames),
            parseTasks(desktop?.rows, "考试", courseNames))
        // A partial page may update known IDs, but cannot prove that other tasks disappeared.
        val keepWork = ListPage.HOMEWORK in failures
        val keepExams = ListPage.MOBILE in failures || ListPage.TABLE in failures
        val retained = cached.filter { old ->
            if (old.kind == "作业") keepWork && work.none { it.id == old.id }
            else keepExams && exams.none { sameExam(it, old) }
        }
        val all = (work + exams + retained).distinctBy { it.id }
        val note = warning.takeIf { it.isNotEmpty() }?.let {
            if (retained.isEmpty()) it else "$it。已保留上次的记录"
        }
        return SyncResult(all, note, diagnostics)
    }

    private suspend fun load(page: ListPage, reader: String): Snapshot {
        val expected = Uri.parse(page.url)
        val ready = CompletableDeferred<Unit>()
        fun matches(uri: Uri) = uri.scheme == "https" && uri.host == expected.host &&
            (uri.port == -1 || uri.port == 443) && uri.path?.trimEnd('/') == expected.path
        val client = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame || matches(request.url)) return false
                ready.completeExceptionally(if (request.url.isLoginPage()) LoginRequired() else PageFailure("页面跳转"))
                return true
            }

            override fun onPageFinished(view: WebView, loadedUrl: String?) {
                val uri = Uri.parse(loadedUrl.orEmpty())
                if (uri.isLoginPage()) ready.completeExceptionally(LoginRequired())
                if (matches(uri)) ready.complete(Unit)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame && matches(request.url)) {
                    ready.completeExceptionally(PageFailure("网络加载失败（${error.errorCode}）"))
                }
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (!request.isForMainFrame || !matches(request.url)) return
                val code = response.statusCode
                ready.completeExceptionally(if (code == 401) LoginRequired() else PageFailure("HTTP $code"))
            }
        }
        webView.webViewClient = client
        var last: Snapshot? = null
        try {
            return withTimeoutOrNull(page.timeout) {
                webView.loadUrl(page.url)
                ready.await()
                // Compare consecutive samples: delayed lists may first render a placeholder or one row.
                val waits = longArrayOf(100, 270, 450, 650, 800, 900, 1_000)
                for ((index, wait) in waits.withIndex()) {
                    delay(wait)
                    val current = Uri.parse(webView.url.orEmpty())
                    if (current.isLoginPage()) throw LoginRequired()
                    if (!matches(current)) throw PageFailure("页面跳转")
                    val invocation = "$reader('${page.name}', ${JSONObject.quote(page.url)}, ${index >= 1})"
                    val value = suspendCancellableCoroutine<String?> { continuation ->
                        webView.evaluateJavascript(invocation) { if (continuation.isActive) continuation.resume(it) }
                    }
                    val data = try { JSONObject(value.orEmpty()) } catch (_: JSONException) {
                        throw PageFailure("页面解析失败")
                    }
                    val sample = Snapshot(data)
                    if (sample.state == "login") throw LoginRequired()
                    val previous = last
                    last = sample
                    if (page == ListPage.COURSES || sample.state == "restricted") break
                    if (previous?.state == sample.state && sample.recognized && !sample.partial &&
                        previous.rows.toString() == sample.rows.toString() && (sample.state != "empty" || index >= 5)) break
                }
                last
            } ?: last?.takeIf { it.rows.length() > 0 } ?: throw PageFailure("读取超时")
        } finally {
            ready.cancel()
            webView.webViewClient = WebViewClient()
            webView.stopLoading()
        }
    }

    private fun Uri.isLoginPage() = host.orEmpty().let { it.startsWith("passport") && it.endsWith(".chaoxing.com") }
}
