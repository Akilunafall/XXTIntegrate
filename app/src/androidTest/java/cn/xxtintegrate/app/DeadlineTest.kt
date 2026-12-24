package cn.xxtintegrate.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeadlineTest {
    @Test fun examRangeUsesItsEndIncludingSeconds() {
        val raw = "2026-12-23 09:00 至 2026-12-24 18:00:30"
        assertEquals(LocalDateTime.of(2026, 12, 24, 18, 0, 30), parseDeadline(raw))
        assertEquals("截止 12月24日 18:00", deadlineLabel(raw))
    }

    @Test fun clockOnlyEndUsesTheStartDate() {
        val expected = LocalDateTime.of(2026, 12, 24, 11, 30)
        for (raw in listOf("考试时间：2026/12/24 9:00-11:30", "2026年12月24日09:00 ～ 11:30:00")) {
            assertEquals(raw, expected, parseDeadline(raw))
        }
    }

    @Test fun dateWithoutTimeRemainsOpenForTheEntireDay() {
        val raw = "截止日期：2026-2-9"
        assertEquals(LocalDate.of(2026, 2, 9).atTime(LocalTime.MAX), parseDeadline(raw))
        assertEquals("截止 2月9日", deadlineLabel(raw))
        assertEquals("截止 12月24日 08:05", deadlineLabel("截止时间：2026-12-24 8:05"))
    }

    @Test fun uncertainOrMalformedDeadlinesStayVerbatim() {
        for (raw in listOf(
            "剩余 2 天", "距截止还有 15 分钟", "开始时间：2026-12-24 18:00", "2026-12-24 18:00 开始",
            "2026-12-24 至 无截止时间", "2026-12-24 18:00 - 16:00", "2026-02-30", "2026-03-01 29:30"
        )) {
            assertNull(raw, parseDeadline(raw))
            assertEquals(raw, raw, deadlineLabel(raw))
        }
    }
}
