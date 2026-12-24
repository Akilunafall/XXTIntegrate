package cn.xxtintegrate.app

import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val DATE = """(?:\d{4}[-./]\d{1,2}[-./]\d{1,2}|\d{4}年\d{1,2}月\d{1,2}日)"""
private const val CLOCK = """\d{1,2}:\d{2}(?::\d{2})?"""
private const val STAMP = """$DATE(?:(?:[ T]|(?<=日))$CLOCK)?"""
private const val END = """(?:截止(?:时间|日期|至)?|结束时间|有效期至)"""
private val single = Regex("""(?:$END *:? *)?($STAMP) *(?:前|截止|结束)?""")
private val range = Regex(
    """(?:(?:考试时间|起止时间|开始时间|开始|从) *:? *)?($STAMP) *(?:开始 *)?""" +
        """(?:至|到|[-~～—–]+|[,，;；]? *$END *:?) *($STAMP|$CLOCK) *(?:截止|结束)?"""
)
private val spaces = Regex("""[\s\u00a0]+""")
private val digits = Regex("""\d+""")
private val timeOnly = Regex(CLOCK)
private val dayLabel = DateTimeFormatter.ofPattern("M月d日", Locale.CHINA)
private val minuteLabel = DateTimeFormatter.ofPattern("M月d日 HH:mm", Locale.CHINA)

/** Match the whole field so a start date with a missing or ambiguous end never becomes a deadline. */
internal fun parseDeadline(raw: String): LocalDateTime? {
    val text = raw.trim().replace(spaces, " ").replace('：', ':')
    try {
        single.matchEntire(text)?.let { return parseStamp(it.groupValues[1]) }
        val (_, from, to) = range.matchEntire(text)?.groupValues ?: return null
        val start = parseStamp(from, LocalTime.MIN)
        val end = if (timeOnly.matches(to)) {
            parseStamp(to, sameDay = start.toLocalDate())
        } else parseStamp(to)
        return end.takeUnless { it.isBefore(start) }
    } catch (_: DateTimeException) {
        return null
    }
}

private fun parseStamp(
    text: String, defaultTime: LocalTime = LocalTime.MAX, sameDay: LocalDate? = null
): LocalDateTime {
    val parts = digits.findAll(text).map { it.value.toInt() }.iterator()
    val day = sameDay ?: LocalDate.of(parts.next(), parts.next(), parts.next())
    val time = if (!parts.hasNext()) defaultTime else
        LocalTime.of(parts.next(), parts.next(), if (parts.hasNext()) parts.next() else 0)
    return day.atTime(time)
}

internal fun deadlineLabel(raw: String): String {
    val deadline = parseDeadline(raw) ?: return raw
    val format = if (deadline.toLocalTime() == LocalTime.MAX) dayLabel else minuteLabel
    return "截止 ${deadline.format(format)}"
}
