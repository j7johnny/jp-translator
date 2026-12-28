package tw.jptranslator

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.CrashReporter

class CrashReporterTest {
    /** 2026-12-27 手機上的紀錄：系統的上限是 0，在背景就會被關，不是 App 耗資源。 */
    @Test
    fun backgroundCleanUpIsNotReportedAsHeavyUse() {
        assertTrue(CrashReporter.wasIdle("[EXCESSIVE CPU USAGE] excessive cpu 90 during 300024 dur=139057 limit=0"))
        assertFalse(CrashReporter.wasIdle("[EXCESSIVE CPU USAGE] excessive cpu 90000 during 300024 dur=139057 limit=2"))
        assertFalse(CrashReporter.wasIdle("excessive binder traffic"))
        assertFalse(CrashReporter.wasIdle(null))
    }
}
