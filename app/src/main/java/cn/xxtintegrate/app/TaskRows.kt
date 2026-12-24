package cn.xxtintegrate.app

import org.json.JSONArray

private val returned = Regex("打回|退回|重做|重交|重新提交")
private val submitted = Regex("已提交|已完成|待批阅|待批改|已批阅|已批改|已交卷|已交作业|已评分|已批分")
private val unsubmitted = Regex("未提交|未交|待提交|未完成|进行中|待开始|未开始|未参加|未作答|未答题|待考|未考|答题中|待作答|待完成")
private val ended = Regex("已结束|已截止|已过期|已关闭")
private const val UNKNOWN = "未识别课程"

internal fun parseTasks(rows: JSONArray?, kind: String, courses: Map<String, String>): List<SyncedTask> {
    if (rows == null) return emptyList()
    return List(rows.length()) { index ->
        val row = rows.getJSONObject(index)
        val title = row.getString("title")
        val courseId = row.optString("courseId")
        val classId = row.optString("classId")
        val taskId = row.optString("taskId")
        val course = row.optString("course").ifBlank { courses[courseId] ?: UNKNOWN }
        val key = if (taskId.isNotBlank()) "${courseId.ifBlank { course }}|$classId|$taskId" else "$course|$title"
        val status = row.optString("status")
        val redo = returned.containsMatchIn(status)
        val completed = !redo && submitted.containsMatchIn(status)
        val closed = row.optBoolean("ended") || ended.containsMatchIn(status)
        val pending = !completed && (redo || unsubmitted.containsMatchIn(status)) && !(closed && kind == "考试")
        SyncedTask(
            "$kind:$key", course, title, kind,
            if (closed && !completed && !pending) "已结束" else status.ifBlank { "状态未知" },
            row.optString("due"), completed, pending
        )
    }
}

// Mobile and desktop can disagree on title and omit different identifiers.
// Never collapse two known, distinct classes or two different IDs by title.
private fun SyncedTask.examIdentity(): List<String>? =
    id.removePrefix("考试:").split('|').takeIf { it.size == 3 && it.last().isNotBlank() }

internal fun sameExam(first: SyncedTask, second: SyncedTask): Boolean {
    if (first.id == second.id) return true
    val left = first.examIdentity()
    val right = second.examIdentity()
    if (left != null && right != null) {
        return left[2] == right[2] && (left[0] == right[0] || left[0] == UNKNOWN || right[0] == UNKNOWN) &&
            (left[1].isBlank() || right[1].isBlank() || left[1] == right[1])
    }
    return first.title == second.title &&
        (first.course == second.course || first.course == UNKNOWN || second.course == UNKNOWN)
}

internal fun mergeExams(mobile: List<SyncedTask>, desktop: List<SyncedTask>): List<SyncedTask> {
    val result = mobile.distinctBy { it.id }.toMutableList()
    for (entry in desktop) {
        val index = result.indexOfFirst { sameExam(it, entry) }
        if (index == -1) {
            result += entry
            continue
        }
        val current = result[index]
        val bestStatus = when {
            entry.completed || current.status == "状态未知" -> entry
            current.completed || entry.status == "状态未知" -> current
            else -> entry
        }
        result[index] = bestStatus.copy(
            id = if (current.examIdentity() != null) current.id else entry.id,
            course = if (current.course == UNKNOWN) entry.course else current.course,
            due = if (parseDeadline(entry.due) != null || current.due.isBlank()) entry.due else current.due
        )
    }
    return result
}
