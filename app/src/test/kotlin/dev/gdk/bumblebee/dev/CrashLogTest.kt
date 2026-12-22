package dev.gdk.bumblebee.dev

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CrashLogTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun log() = CrashLog(tmp.root.resolve("crashes")) { "Bumblebee 1.0 (1)" }

    @Test fun `a crash is saved with its error and stack trace`() {
        val log = log()
        log.record("main", IllegalStateException("no ride"), ts = 1_000L)
        val e = log.entries().single()
        assertEquals(1_000L, e.ts)
        assertEquals("IllegalStateException: no ride", e.title)
        assertTrue(e.text.contains("Bumblebee 1.0 (1)"))
        assertTrue(e.text.contains("on thread main"))
        assertTrue(e.text.contains("CrashLogTest"))
    }

    @Test fun `newest first and only the last ten are kept`() {
        val log = log()
        (1..12).forEach { log.record("main", RuntimeException("n$it"), ts = it * 1_000L) }
        val entries = log.entries()
        assertEquals(CrashLog.KEEP, entries.size)
        assertEquals(12_000L, entries.first().ts)
        assertEquals(3_000L, entries.last().ts)
    }

    @Test fun `share text holds every crash and clear empties the log`() {
        val log = log()
        log.record("main", RuntimeException("first"), ts = 1_000L)
        log.record("io", NullPointerException(), ts = 2_000L)
        val text = log.shareText()
        assertTrue(text.indexOf("NullPointerException") < text.indexOf("first"))
        assertEquals("NullPointerException", log.entries().first().title)
        log.clear()
        assertTrue(log.entries().isEmpty())
    }

    @Test fun `a huge report is cut to size`() {
        val log = log()
        val deep = RuntimeException("x".repeat(40_000))
        log.record("main", deep, ts = 1L)
        assertTrue(log.entries().single().text.length <= CrashLog.MAX_CHARS)
    }

    @Test fun `the handler saves the crash and still passes it on`() {
        val log = log()
        var passedOn: Throwable? = null
        val before = Thread.getDefaultUncaughtExceptionHandler()
        try {
            Thread.setDefaultUncaughtExceptionHandler { _, e -> passedOn = e }
            CrashLog.install(log)
            val boom = IllegalArgumentException("boom")
            Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), boom)
            assertEquals(boom, passedOn)
            assertEquals("IllegalArgumentException: boom", log.entries().single().title)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
    }
}
