package cn.xxtintegrate.app

import android.annotation.SuppressLint
import android.webkit.ValueCallback
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TaskPagesTest {
    @Test fun readsDynamicRowsWithoutAWindow() = withView { view ->
        assertFalse(view.isAttachedToWindow)
        val rows = TaskPages(view).read().tasks
        assertEquals(2, rows.size)
        val homework = rows.single { it.kind == "作业" }
        assertEquals("向量练习", homework.title)
        assertTrue(homework.pending)
        assertFalse(homework.completed)
        val exam = rows.single { it.kind == "考试" }
        assertEquals("高等数学", exam.course)
        assertTrue(exam.completed)
        assertFalse(exam.pending)
    }

    @Test fun missingCourseCallbackDoesNotBlockTaskPages() = withView { view ->
        view.stallCourses = true
        val rows = TaskPages(view).read().tasks
        assertTrue(view.courseRequested)
        assertEquals("高等数学", rows.single { it.kind == "作业" }.course)
        assertTrue(rows.single { it.kind == "考试" }.completed)
    }

    @Test fun cancelledExtractionCannotCompleteOrFailItsRetry() = withView { view ->
        val pages = TaskPages(view)
        view.holdNextResult = true
        coroutineScope {
            val initial = launch { pages.read() }
            val staleResult = view.heldResult.await()
            initial.cancelAndJoin()
            assertTrue(initial.isCancelled)
            view.onNextLoad = { staleResult.onReceiveValue("null") }
            val retry = pages.read().tasks
            assertEquals(2, retry.size)
            assertTrue(retry.single { it.kind == "作业" }.pending)
        }
    }

    @Test fun examTimeoutKeepsCachedExamAndRefreshesHomework() = withView { view ->
        val old = SyncedTask("old", "英语", "听力", "考试", "未参加", "", false, true)
        view.stallExams = true
        val result = TaskPages(view).read(listOf(old))
        assertTrue(result.tasks.contains(old))
        assertEquals("向量练习", result.tasks.single { it.kind == "作业" }.title)
        assertTrue(result.warning.orEmpty().contains("考试"))
        assertTrue(result.warning.orEmpty().contains("超时"))
        view.stallExams = false
        val retry = TaskPages(view).read(result.tasks)
        assertFalse(retry.tasks.contains(old))
        assertTrue(retry.warning == null)
    }

    @Test fun readsAlternateHomeworkMarkupWithoutOptionRole() = withView { view ->
        view.homeworkHtml = """
            <ul class="nav">
              <li data="/work?taskrefId=6&amp;courseId=23">
                <h3 class="title">阅读笔记</h3>
                <span class="course">大学语文</span>
                <span class="status">已提交</span>
                <span class="fr">剩余 1 天</span>
              </li>
            </ul>
        """
        val result = TaskPages(view).read()
        val task = result.tasks.single { it.kind == "作业" }
        assertEquals("阅读笔记", task.title)
        assertEquals("大学语文", task.course)
        assertEquals("剩余 1 天", task.due)
        assertTrue(task.completed)
        assertFalse(task.pending)
        assertFalse(result.diagnostics.contains(task.title))
        assertFalse(result.diagnostics.contains(task.course))
    }

    @Test fun waitsForRowsBeyondTheOldPollingWindow() = withView { view ->
        view.homeworkDelayMs = 2_500
        view.temporaryEmpty = true
        val task = TaskPages(view).read().tasks.single { it.kind == "作业" }
        assertEquals("向量练习", task.title)
    }

    @Test fun originalMarkupRecoversRowsClearedByPageScripts() = withView { view ->
        view.homeworkHtml = """
            <form style="display:none"><input type="password"></form>
            <main>作业列表</main>
            <script>
              let requests = 0;
              window.fetch = async (url, options) => {
                if (url !== location.href || options.mode !== 'same-origin' || ++requests !== 1)
                  throw new Error('Expected a single request for the current list');
                return new Response(`<ul class="work-list">
                  <li data="/work?workId=16&courseId=17">
                    <h4>课后巩固</h4><span class="status">已提交，打回重做</span>
                  </li>
                </ul>`);
              };
            </script>
        """
        val result = TaskPages(view).read()
        val task = result.tasks.single { it.kind == "作业" }
        assertTrue(result.diagnostics.contains("原始页面"))
        assertEquals("高等数学", task.course)
        assertEquals("课后巩固", task.title)
        assertFalse(task.completed)
        assertTrue(task.pending)
    }

    @Test fun desktopTableSuppliesExamsMissingFromMobile() = withView { view ->
        view.mobileHtml = EMPTY_EXAMS
        view.desktopHtml = DESKTOP_EXAM
        val exam = TaskPages(view).read().tasks.single { it.kind == "考试" }
        assertEquals("期末考试（笔试）", exam.title)
        assertEquals("高等数学", exam.course)
        assertTrue(exam.completed)
        assertFalse(exam.pending)
    }

    @Test fun matchingExamIdsAcrossLayoutsAreMergedDespiteTitleAndClassDifferences() = withView { view ->
        view.desktopHtml = DESKTOP_EXAM
        val result = TaskPages(view).read()
        assertTrue(view.desktopRequested)
        val exam = result.tasks.single { it.kind == "考试" }
        assertEquals("高等数学", exam.course)
        assertTrue(exam.completed)
    }

    @Test fun explicitEmptyListsSucceed() = withView { view ->
        view.homeworkHtml = """<div class="empty">暂无作业</div>"""
        view.mobileHtml = EMPTY_EXAMS
        val result = TaskPages(view).read()
        assertTrue(result.tasks.isEmpty())
        assertTrue(result.warning == null)
    }

    @Test fun unrecognizedPagesAreNotEmptyListsAndDiagnosticsExcludePageContent() = withView { view ->
        val otherPage = """
            <h1>隐私课程标题</h1>
            <a href="https://example.invalid/?student=private-marker">个人主页</a>
        """
        view.homeworkHtml = otherPage
        view.mobileHtml = otherPage
        view.desktopHtml = otherPage
        try {
            TaskPages(view).read()
            error("Unknown documents must not be treated as an empty account")
        } catch (error: PageFailure) {
            assertTrue(error.diagnostics.isNotBlank())
            for (fragment in listOf("隐私课程标题", "个人主页", "private-marker", "https://", "高等数学")) {
                assertFalse(error.diagnostics.contains(fragment))
            }
        }
    }

    @Test fun unrecognizedHomeworkRowsPreserveCacheAndDoNotHideFreshExams() = withView { view ->
        val cached = SyncedTask("cached", "物理", "力学", "作业", "未提交", "", false, true)
        view.homeworkHtml = """<div class="empty">暂无作业</div>
            <ul class="nav"><li><div role="option"><span>未提交</span></div></li></ul>"""
        val result = TaskPages(view).read(listOf(cached))
        assertEquals(cached, result.tasks.single { it.kind == "作业" })
        assertEquals("期末考试", result.tasks.single { it.kind == "考试" }.title)
        assertTrue(result.warning.orEmpty().contains("作业"))
    }

    @Test fun singleLoginPromptDoesNotHideValidExams() = withView { view ->
        view.homeworkHtml = SIGN_IN
        view.desktopHtml = DESKTOP_EXAM
        val result = TaskPages(view).read()
        assertTrue(result.warning.orEmpty().contains("登录"))
        assertEquals("考试", result.tasks.single().kind)
    }

    @Test fun loginFormAtAllTaskUrlsRequiresLogin() = withView { view ->
        view.homeworkHtml = SIGN_IN
        view.mobileHtml = SIGN_IN
        view.desktopHtml = SIGN_IN
        try {
            TaskPages(view).read()
            error("A login form is not an empty or unknown task list")
        } catch (_: LoginRequired) {
            // A session can expire without a redirect to the login domain.
        }
    }

    private fun withView(test: suspend (LocalView) -> Unit) = runBlocking {
        withContext(Dispatchers.Main) {
            val view = LocalView()
            try {
                withTimeout(35_000) { test(view) }
            } finally {
                view.destroy()
            }
        }
    }

    private companion object {
        const val SIGN_IN = """<form><input type="text" name="account"><input type="password"><button>登录</button></form>"""
        const val EMPTY_EXAMS = """<div class="empty">暂无考试</div>"""
        const val DESKTOP_EXAM = """
            <table class="dataTable"><tr class="dataTr">
              <td>1</td><td>期末考试（笔试）</td><td>2026-12-20 09:00 至 2026-12-20 10:00</td>
              <td>60 分钟</td><td>已结束</td><td>已完成</td><td>---</td><td>在线</td>
              <td><a onclick="go('/exam?moocId=17&amp;clazzid=37&amp;refer=%2Fdetail%3FexamId%3D8')">查看</a></td>
            </tr></table>
        """
    }

    @SuppressLint("SetJavaScriptEnabled")
    private class LocalView : WebView(InstrumentationRegistry.getInstrumentation().targetContext) {
        var courseRequested = false
        var desktopRequested = false
        var stallCourses = false
        var stallExams = false
        var homeworkDelayMs = 200
        var temporaryEmpty = false
        var homeworkHtml: String? = null
        var mobileHtml = """
            <ul class="ks_list"><li data="/exam?examId=8&amp;courseId=17">
              <dl><dt>期末考试</dt><dd>已结束</dd></dl><span class="ks_state">已交卷</span>
            </li></ul>
        """
        var desktopHtml = EMPTY_EXAMS
        var holdNextResult = false
        val heldResult = CompletableDeferred<ValueCallback<String>>()
        var onNextLoad: (() -> Unit)? = null

        init {
            settings.blockNetworkLoads = true
            settings.javaScriptEnabled = true
        }

        override fun evaluateJavascript(script: String, resultCallback: ValueCallback<String>?) {
            if (holdNextResult && resultCallback != null) {
                holdNextResult = false
                heldResult.complete(resultCallback)
                return
            }
            super.evaluateJavascript(script, resultCallback)
        }

        override fun loadUrl(url: String) {
            onNextLoad?.also { onNextLoad = null }?.invoke()
            val html = when {
                url.contains("/mycourse/backclazzdata") -> {
                    courseRequested = true
                    if (stallCourses) return
                    """<pre>{"channelList":[{"content":{"course":{"data":[{"id":17,"name":"高等数学"}]}}}]}</pre>"""
                }
                url.contains("/work/stu-work") -> homeworkHtml ?: """
                    <ul class="nav">${if (temporaryEmpty) "<li class='empty'>暂无作业</li>" else ""}</ul>
                    <script>
                      setTimeout(() => document.querySelector('ul').innerHTML = `
                        <li data="/work?taskrefId=5&amp;courseId=17"><div role="option">
                          <p>向量练习</p><span class="status">未提交</span>
                          <span>高等数学</span><span class="fr">剩余 2 天</span>
                        </div></li>`, $homeworkDelayMs);
                    </script>
                """
                url.contains("/exam-ans/") && stallExams -> return
                url.contains("/exam-ans/exam/phone/examcode") -> mobileHtml
                url.contains("/exam-ans/exam/test/examcode/examlist") -> {
                    desktopRequested = true
                    desktopHtml
                }
                else -> error("Unexpected page in offline test")
            }
            loadDataWithBaseURL(url, "<!doctype html><meta charset=utf-8><body>$html", "text/html", "UTF-8", url)
        }
    }
}
