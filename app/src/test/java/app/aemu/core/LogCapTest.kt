package app.aemu.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LogCapTest {
    @Test
    fun aTextLogKeepsItsNewestWholeLines() {
        val f = File.createTempFile("cap", ".log")
        try {
            f.writeText((1..1000).joinToString("") { "line $it\n" })
            assertTrue(LogCap.keepTail(f, 100, text = true))
            val lines = f.readLines()
            assertTrue(lines.first().startsWith("=== older lines dropped"))
            assertEquals("line 1000", lines.last())
            assertTrue(lines.drop(1).all { it.startsWith("line ") })
            assertTrue(f.length() <= 100 + lines.first().length + 1)
        } finally { f.delete() }
    }

    @Test
    fun aBinaryLogKeepsExactlyItsTail() {
        val f = File.createTempFile("cap", ".bin")
        try {
            val data = ByteArray(1000) { it.toByte() }
            f.writeBytes(data)
            assertTrue(LogCap.keepTail(f, 300, text = false))
            assertTrue(data.copyOfRange(700, 1000).contentEquals(f.readBytes()))
        } finally { f.delete() }
    }

    @Test
    fun aSmallLogIsLeftAlone() {
        val f = File.createTempFile("cap", ".log")
        try {
            f.writeText("short\n")
            assertFalse(LogCap.keepTail(f, 100, text = true))
            assertEquals("short\n", f.readText())
        } finally { f.delete() }
    }
}
