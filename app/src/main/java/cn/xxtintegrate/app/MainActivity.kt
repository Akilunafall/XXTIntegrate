package cn.xxtintegrate.app

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.time.LocalDateTime

private val Ink = Color(0xFF202A35)
private val Muted = Color(0xFF596773)
private val Canvas = Color(0xFFF5F7F8)
private val Teal = Color(0xFF116B63)
private val TealPale = Color(0xFFDDF2ED)
private val Amber = Color(0xFF9A5D0B)
private val AmberPale = Color(0xFFFFEED3)
private val Rose = Color(0xFFAA4D4B)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(android.graphics.Color.rgb(245,247,248), android.graphics.Color.rgb(245,247,248)),
            navigationBarStyle = SystemBarStyle.light(android.graphics.Color.rgb(245,247,248), android.graphics.Color.rgb(245,247,248))
        )
        setContent { AppTheme { TaskApp() } }
    }
}

@Composable
private fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = lightColorScheme(
        primary = Teal, onPrimary = Color.White, primaryContainer = TealPale,
        secondary = Amber, background = Canvas, surface = Color.White,
        surfaceVariant = Color(0xFFEDF1F2), onSurface = Ink, onSurfaceVariant = Muted,
        error = Rose, outline = Color(0xFFE1E7E9)
    ), content = content)
}

@Composable
private fun TaskApp() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("xxt", android.content.Context.MODE_PRIVATE) }
    val syncer = remember { ChaoxingSync(context) }
    var tasks by remember { mutableStateOf(loadTasks(prefs)) }
    var tab by remember { mutableIntStateOf(0) }
    var filter by remember { mutableStateOf("未完成") }
    var courseFilter by remember { mutableStateOf("全部") }
    var busy by remember { mutableStateOf(false) }
    var loggedIn by remember { mutableStateOf(syncer.hasSession) }
    var accountOpen by remember { mutableStateOf(!loggedIn) }
    var syncJob by remember { mutableStateOf<Job?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var syncError by remember { mutableStateOf<String?>(null) }
    var diagnostics by remember { mutableStateOf("") }
    var syncStage by remember { mutableStateOf("") }
    var lastSync by remember { mutableStateOf(prefs.getString("lastSync", null)) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val courses = remember(tasks) { tasks.map { it.course }.distinct().sorted() }
    val ordered = remember(tasks) {
        val deadlines = tasks.associate { it.id to (parseDeadline(it.due) ?: LocalDateTime.MAX) }
        tasks.sortedWith(compareBy<SyncedTask> { !it.pending }.thenBy { it.completed }.thenBy { deadlines[it.id] })
    }
    val shown = remember(ordered, courseFilter, filter) {
        ordered.asSequence()
        .filter { courseFilter == "全部" || it.course == courseFilter }
        .filter { filter == "全部" || (filter == "未完成" && it.pending) || (filter == "已完成" && it.completed) }
        .toList()
    }
    fun copyReport() {
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("同步诊断", diagnostics))
        notice = "已复制同步诊断"
    }
    fun persist(value: List<SyncedTask>) {
        tasks = value
        prefs.edit().putString("tasks", JSONArray().apply { value.forEach { put(it.toJson()) } }.toString()).apply()
    }
    fun doSync() {
        if (busy || accountOpen) return
        syncError = null
        diagnostics = ""
        if (!loggedIn) { accountOpen = true; return }
        busy = true
        syncStage = "正在准备同步"
        syncJob = scope.launch {
            try {
                val (synced, warning, report) = syncer.sync(tasks) { syncStage = it }
                persist(synced)
                syncError = warning
                diagnostics = report
                if (warning == null) {
                    lastSync = java.text.SimpleDateFormat("M月d日 HH:mm", java.util.Locale.CHINA).format(java.util.Date())
                    prefs.edit().putString("lastSync", lastSync).apply()
                    notice = if (synced.isEmpty()) "学习通列表暂无任务" else "已更新 ${synced.size} 项任务"
                }
                if (synced.none { it.course == courseFilter }) courseFilter = "全部"
                if (synced.none { it.pending } && filter == "未完成") filter = "全部"
            } catch (error: CancellationException) {
                throw error
            } catch (error: LoginRequired) {
                loggedIn = false
                syncError = error.message
                diagnostics = error.diagnostics
            } catch (error: PageFailure) {
                syncError = error.message
                diagnostics = error.diagnostics
            } catch (_: Exception) {
                syncError = "${syncStage.removePrefix("正在")}失败，请重试"
            } finally {
                busy = false
                syncStage = ""
            }
        }
    }
    fun closeLogin() {
        syncer.stopLogin()
        accountOpen = false
    }
    BackHandler(enabled = accountOpen) { closeLogin() }
    LaunchedEffect(Unit) { if (loggedIn) doSync() }
    LaunchedEffect(accountOpen) {
        if (accountOpen) {
            syncer.login {
                if (accountOpen) {
                    // An interactive sign-in may switch accounts. Don't merge the old user's
                    // cached tasks into a partial response for this login.
                    persist(emptyList())
                    prefs.edit().remove("lastSync").apply()
                    lastSync = null
                    courseFilter = "全部"
                    filter = "未完成"
                    accountOpen = false
                    loggedIn = true
                    tab = 0
                    doSync()
                }
            }
        }
    }
    Box(Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = Canvas,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                NavigationBar(containerColor = Color.White, tonalElevation = 1.dp) {
                    listOf("待办", "课程", "设置").forEachIndexed { index, label ->
                        NavigationBarItem(selected = tab == index, onClick = { tab = index }, icon = {}, label = { Text(label) })
                    }
                }
            }
        ) { padding ->
            when (tab) {
                0 -> TaskScreen(tasks, shown, courses, filter, courseFilter, lastSync, busy, syncStage, syncError, loggedIn,
                    diagnostics, ::copyReport,
                    { filter = it }, { courseFilter = it }, {
                        if (busy) {
                            syncJob?.cancel()
                            notice = "已取消同步"
                        } else doSync()
                    }, Modifier.padding(padding))
                1 -> CourseScreen(tasks, { courseFilter = it; filter = "全部"; tab = 0 }, Modifier.padding(padding))
                else -> SettingsScreen(loggedIn, lastSync, tasks.size, busy, diagnostics.isNotEmpty(), ::copyReport,
                    { syncError = null; diagnostics = ""; accountOpen = true },
                    {
                        syncer.clearSession()
                        diagnostics = ""
                        loggedIn = false; syncError = null; lastSync = null
                        tasks = emptyList(); courseFilter = "全部"
                        prefs.edit().remove("tasks").remove("lastSync").apply()
                        notice = "已退出学习通账号"
                    },
                    {
                        persist(emptyList()); lastSync = null; courseFilter = "全部"
                        diagnostics = ""; syncError = null
                        prefs.edit().remove("lastSync").apply()
                        notice = "本机任务缓存已清除"
                    }, Modifier.padding(padding))
            }
        }
        // Keep the same native view attached across the login → sync transition only.
        if (accountOpen || busy) {
            val host = if (accountOpen) {
                Modifier.fillMaxSize().background(Color.White).safeDrawingPadding().imePadding()
            } else {
                // Keep a phone-sized viewport for responsive and lazy-rendered lists.
                Modifier.fillMaxSize().zIndex(-1f).alpha(0f).clearAndSetSemantics { }
            }
            Column(host) {
                if (accountOpen) LoginHeader(::closeLogin)
                AndroidView(
                    factory = { syncer.webView },
                    modifier = Modifier.fillMaxSize(),
                    onRelease = { syncer.release(it) },
                    update = { view ->
                        view.importantForAccessibility = if (accountOpen) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                            else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                        view.isFocusableInTouchMode = accountOpen
                        view.isFocusable = accountOpen
                        view.setOnTouchListener(if (accountOpen) null else View.OnTouchListener { _, _ -> true })
                        if (!accountOpen) view.clearFocus()
                    }
                )
            }
        }
        notice?.let { message -> LaunchedEffect(message) { snackbar.showSnackbar(message); notice = null } }
    }
}

@Composable
private fun TaskScreen(
    all: List<SyncedTask>, shown: List<SyncedTask>, courses: List<String>,
    filter: String, courseFilter: String, lastSync: String?, busy: Boolean,
    syncStage: String, syncError: String?, loggedIn: Boolean,
    diagnostics: String, onCopyReport: () -> Unit,
    onFilter: (String) -> Unit, onCourse: (String) -> Unit, onSync: () -> Unit, modifier: Modifier
) {
    val pending = all.count { it.pending }
    val completed = all.count { it.completed }
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text("课程待办", style = MaterialTheme.typography.headlineSmall, color = Ink, fontWeight = FontWeight.Bold)
                    Text(
                        when {
                            busy -> syncStage
                            syncError != null -> syncError
                            !loggedIn -> "登录后同步作业和考试"
                            lastSync == null -> "同步学习通，集中查看作业和考试"
                            else -> "上次同步：$lastSync"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (syncError != null && !busy) Rose else Muted
                    )
                }
                FilledTonalButton(onClick = onSync, modifier = Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = TealPale, contentColor = Teal)) {
                    Text(when {
                        busy -> "取消"
                        !loggedIn -> "登录学习通"
                        syncError != null -> "重试"
                        else -> "同步"
                    })
                }
            }
        }
        if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (!busy && diagnostics.isNotEmpty() && (syncError != null || all.isEmpty())) item {
            Text(diagnostics, style = MaterialTheme.typography.bodySmall, color = Muted)
            TextButton(onClick = onCopyReport) { Text("复制同步诊断") }
        }
        if (all.isNotEmpty()) item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SummaryTile("未完成", pending, "需要处理", Teal, Modifier.weight(1f))
                SummaryTile("已完成", completed, "已提交", Muted, Modifier.weight(1f))
            }
        }
        if (all.isNotEmpty()) item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("任务", style = MaterialTheme.typography.titleMedium, color = Ink, fontWeight = FontWeight.SemiBold)
                Text("${shown.size} 项", style = MaterialTheme.typography.labelMedium, color = Muted)
            }
            Spacer(Modifier.height(7.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                listOf("未完成", "全部", "已完成").forEach { label ->
                    FilterChip(
                        selected = filter == label,
                        onClick = { onFilter(label) },
                        label = { Text(label) }
                    )
                }
            }
            val others = all.count { !it.completed && !it.pending && (courseFilter == "全部" || it.course == courseFilter) }
            if (others > 0 && filter == "未完成") {
                TextButton(onClick = { onFilter("全部") }) { Text("另有 $others 项已结束或状态未知，查看全部") }
            }
        }
        if (courses.size > 1) item {
            androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                item { FilterChip(selected = courseFilter == "全部", onClick = { onCourse("全部") }, label = { Text("全部课程") }) }
                items(courses) { course ->
                    FilterChip(selected = courseFilter == course, onClick = { onCourse(course) }, label = { Text(course, maxLines = 1, overflow = TextOverflow.Ellipsis) })
                }
            }
        }
        if (shown.isEmpty()) item {
            when {
                all.isNotEmpty() -> EmptyState("没有符合条件的任务", "切换筛选条件查看其他任务。")
                busy -> EmptyState("正在更新任务", "读取完成后，作业和考试会显示在这里。")
                syncError != null && diagnostics.isNotEmpty() -> Unit
                syncError != null -> EmptyState("暂未获取到任务", "请按上方提示重试。")
                lastSync != null -> EmptyState("学习通列表暂无任务", "有新作业或考试时，点「同步」更新。")
                else -> EmptyState("还没有同步任务", "登录学习通后可按课程查看任务。")
            }
        } else items(shown, key = { it.id }) { TaskRow(it) }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                Text("状态来自学习通 · 只读同步", style = MaterialTheme.typography.labelSmall, color = Muted)
            }
        }
    }
}

@Composable
private fun SummaryTile(title: String, count: Int, detail: String, color: Color, modifier: Modifier) {
    Surface(modifier, shape = RoundedCornerShape(14.dp), color = Color.White) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(title, style = MaterialTheme.typography.labelLarge, color = Muted)
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text("$count", style = MaterialTheme.typography.headlineMedium, color = Ink, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(7.dp))
                Text(detail, modifier = Modifier.padding(bottom = 5.dp), style = MaterialTheme.typography.labelSmall, color = color)
            }
        }
    }
}

@Composable
private fun TaskRow(task: SyncedTask) {
    val overdue = task.pending && parseDeadline(task.due)?.isBefore(LocalDateTime.now()) == true
    val due = deadlineLabel(task.due).ifBlank { task.status }
    Surface(Modifier.fillMaxWidth(), color = Color.White, shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.padding(horizontal = 15.dp, vertical = 13.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${task.course}  ·  ${task.kind}", style = MaterialTheme.typography.labelMedium, color = Teal, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(4.dp))
                    Text(task.title, style = MaterialTheme.typography.bodyLarge, color = Ink, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(8.dp))
                StatusText(
                    when {
                        task.completed -> "已完成"
                        overdue -> "已逾期"
                        task.pending -> "未完成"
                        else -> task.status.takeIf { it.length in 1..6 } ?: "状态未知"
                    },
                    task.completed,
                    overdue
                )
            }
            Spacer(Modifier.height(7.dp))
            Text(due, style = MaterialTheme.typography.labelSmall, color = if (overdue) Rose else Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun StatusText(text: String, completed: Boolean, overdue: Boolean) {
    val foreground = if (completed) Teal else if (overdue) Rose else Amber
    val background = if (completed) TealPale else if (overdue) Color(0xFFFBE8E7) else AmberPale
    Text(text, Modifier.clip(CircleShape).background(background).padding(horizontal = 9.dp, vertical = 5.dp), color = foreground, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium)
}

@Composable
private fun EmptyState(title: String, body: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = Ink, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(5.dp))
        Text(body, style = MaterialTheme.typography.bodySmall, color = Muted)
    }
}

@Composable
private fun CourseScreen(tasks: List<SyncedTask>, onChoose: (String) -> Unit, modifier: Modifier) {
    val groups = tasks.groupBy { it.course }.toSortedMap()
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp, 18.dp, 20.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text("课程", style = MaterialTheme.typography.headlineSmall, color = Ink, fontWeight = FontWeight.Bold)
            Text("按科目查看待办数量", style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        if (groups.isEmpty()) item { EmptyState("还没有课程", "登录学习通并同步后，课程会显示在这里。") }
        items(groups.keys.toList()) { course ->
            val rows = groups.getValue(course)
            val pending = rows.count { it.pending }
            Surface(Modifier.fillMaxWidth().clickable { onChoose(course) }, color = Color.White, shape = RoundedCornerShape(14.dp)) {
                Row(Modifier.padding(15.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(course, style = MaterialTheme.typography.titleMedium, color = Ink, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        Text("${rows.size} 项任务 · ${rows.count { it.completed }} 项已完成", style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                    Text("$pending 项待办", color = if (pending > 0) Amber else Teal, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun SettingsScreen(loggedIn: Boolean, lastSync: String?, taskCount: Int, busy: Boolean,
    hasReport: Boolean, onCopyReport: () -> Unit, onLogin: () -> Unit, onLogout: () -> Unit, onClear: () -> Unit, modifier: Modifier) {
    Column(modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("设置", style = MaterialTheme.typography.headlineSmall, color = Ink, fontWeight = FontWeight.Bold)
        Surface(color = Color.White, shape = RoundedCornerShape(14.dp)) {
            Column(Modifier.padding(15.dp)) {
                Text("学习通账号", style = MaterialTheme.typography.titleMedium, color = Ink, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(if (loggedIn) "已登录 · 会话保存在本机 WebView" else "尚未登录", style = MaterialTheme.typography.bodySmall, color = Muted)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onLogin, enabled = !busy) { Text(if (loggedIn) "重新登录" else "登录学习通") }
                    if (loggedIn) TextButton(onClick = onLogout, enabled = !busy) { Text("退出") }
                }
            }
        }
        Surface(color = Color.White, shape = RoundedCornerShape(14.dp)) {
            Column(Modifier.padding(15.dp)) {
                Text("同步记录", style = MaterialTheme.typography.titleMedium, color = Ink, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text("本机缓存 $taskCount 项 · ${lastSync ?: "尚未同步"}", style = MaterialTheme.typography.bodySmall, color = Muted)
                if (hasReport) TextButton(onClick = onCopyReport) { Text("复制同步诊断") }
                Spacer(Modifier.height(7.dp))
                TextButton(onClick = onClear, enabled = !busy) { Text("清除本机任务缓存") }
            }
        }
        Text("任务状态由学习通同步；应用不会自动提交、修改或完成任务。", style = MaterialTheme.typography.bodySmall, color = Muted)
    }
}

@Composable
private fun LoginHeader(onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onClose) { Text("返回") }
        Text("登录学习通", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}

private fun loadTasks(prefs: android.content.SharedPreferences): List<SyncedTask> = runCatching {
    val json = JSONArray(prefs.getString("tasks", "[]"))
    (0 until json.length()).mapNotNull { i ->
        val item = json.getJSONObject(i)
        if (item.optString("source") != "chaoxing") return@mapNotNull null
        val status = item.optString("status", "状态未知")
        val pending = item.optBoolean("pending", !item.optBoolean("completed") && isPendingStatus(status))
        SyncedTask(item.getString("id"), item.optString("course", "未识别课程"), item.optString("title", ""),
            item.optString("kind", "作业"), item.optString("status", "状态未知"),
            item.optString("due", ""), item.optBoolean("completed"), pending)
    }
}.getOrDefault(emptyList())

private fun isPendingStatus(status: String) =
    Regex("未提交|未交|待提交|未完成|进行中|待开始").containsMatchIn(status)
