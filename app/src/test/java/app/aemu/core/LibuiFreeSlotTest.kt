package app.aemu.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** GrallocProbe.freeSlotFrom: the alloc_device_t slot GraphicBufferAllocator::free calls, from the Galaxy S5's real code */
class LibuiFreeSlotTest {
    private fun thumb(vararg half: Int) = ByteArray(half.size * 2 + 0x80).also { b ->
        half.forEachIndexed { i, h -> b[2 * i] = h.toByte(); b[2 * i + 1] = (h shr 8).toByte() }
    }

    // Galaxy S5 6.0.1 (SM-G900F): ldr r0,[r4]; mov r1,r5; ldr r2,[r0,#0x44]; blx r2
    @Test fun otherRegisterThanR3() = assertEquals(0x44, GrallocProbe.freeSlotFrom(thumb(0xb088, 0x6820, 0x4629, 0x6c42, 0x4790), 0))

    // Galaxy S5 5.0: ldr r3,[r0,#0x44]; add r5,pc; blx r3
    @Test fun oneInstructionBetween() = assertEquals(0x44, GrallocProbe.freeSlotFrom(thumb(0x4d14, 0x6c43, 0x447d, 0x4798), 0))

    // Samsung 4.4 extended layout: ldr r3,[r0,#0x48]; blx r3
    @Test fun slot48() = assertEquals(0x48, GrallocProbe.freeSlotFrom(thumb(0x6c83, 0x4798), 0))

    // ldr r3,[r0,#0x44]; movs r3,#0; blx r3: the register is overwritten before the call, not this pattern
    @Test fun registerOverwrittenInBetween() = assertNull(GrallocProbe.freeSlotFrom(thumb(0x6c43, 0x2300, 0x4798), 0))

    // ldr r3,[r4,#0x44]; blx r3: loaded from another object than the device in r0
    @Test fun otherBaseIgnored() = assertNull(GrallocProbe.freeSlotFrom(thumb(0x6c63, 0x4798), 0))
}
