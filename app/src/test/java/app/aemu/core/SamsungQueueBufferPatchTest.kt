package app.aemu.core

import org.junit.Assert.*
import org.junit.Test

class SamsungQueueBufferPatchTest {
    private fun hex(s: String) = s.split(' ').map { it.toInt(16).toByte() }.toByteArray()
    // Samsung SM-A510F libgui.so, Surface::queueBuffer: the load at 0x3b798 and the stores at 0x3b922
    private val load = "e4 6b 60 6f 78 b1"
    private val stores = "61 67 a1 67 e1 67 c4 f8 80 10 c4 f8 84 10"
    private val gap = List(0x40) { "00 bf" }.joinToString(" ")

    @Test fun switchesOffTheReadAndTheStores() {
        val d = hex("aa bb $load $gap $stores cc dd")
        assertEquals(SamsungQueueBufferPatch.PATCHED, SamsungQueueBufferPatch.apply(d))
        assertArrayEquals(hex("aa bb e4 6b 00 20 78 b1 $gap 00 bf 00 bf 00 bf af f3 00 80 af f3 00 80 cc dd"), d)
        assertEquals(SamsungQueueBufferPatch.ALREADY, SamsungQueueBufferPatch.apply(d))
    }

    @Test fun leavesOtherCodeAlone() {
        // no cbz r0 after the load
        val noCbz = hex("e4 6b 60 6f 00 bf $gap $stores")
        assertEquals(SamsungQueueBufferPatch.ABSENT, SamsungQueueBufferPatch.apply(noCbz.copyOf()))
        // stores too far away
        val far = hex("$load ${List(0x300) { "00 bf" }.joinToString(" ")} $stores")
        assertEquals(SamsungQueueBufferPatch.ABSENT, SamsungQueueBufferPatch.apply(far))
        // two store sites
        val twice = hex("$load $gap $stores $stores")
        val copy = twice.copyOf()
        assertEquals(SamsungQueueBufferPatch.ABSENT, SamsungQueueBufferPatch.apply(twice))
        assertArrayEquals(copy, twice)
        assertEquals(SamsungQueueBufferPatch.ABSENT, SamsungQueueBufferPatch.apply(ByteArray(256)))
    }
}
