package app.aemu.core

import org.junit.Assert.*
import org.junit.Test

class OwnersDevRemapTest {
    private val cur = 0xfe51L
    private fun row(dev: Long, ino: Int, uid: Int) = String.format("%016x %016x %08x %08x", dev, ino, uid, uid)

    @Test fun movesEveryOldMinorOfTheSameMajor() {
        val rows = listOf(row(0xfe60, 1, 10010), row(0xfe3a, 2, 1000), row(0xe5, 3, 1023), row(cur, 4, 10010))
        val out = OwnersDevRemap.remap(rows, cur)!!
        assertEquals(listOf(row(cur, 1, 10010), row(cur, 2, 1000), row(0xe5, 3, 1023), row(cur, 4, 10010)), out)
        assertTrue(out.all { it.length == 51 })
    }

    @Test fun leavesATableThatIsCurrentAlone() {
        assertNull(OwnersDevRemap.remap(listOf(row(cur, 1, 1), row(0xe5, 2, 2)), cur))
        assertNull(OwnersDevRemap.remap(emptyList(), cur))
        assertNull(OwnersDevRemap.remap(listOf("garbage"), cur))
    }

    @Test fun majorOfALargeDevT() {
        assertEquals(0xfeL, OwnersDevRemap.major(0xfe51))
        assertEquals(0x103L, OwnersDevRemap.major(0x10351))
    }
}
