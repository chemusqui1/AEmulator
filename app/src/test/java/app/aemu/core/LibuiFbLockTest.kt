package app.aemu.core

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** GrallocProbe.libuiFbLockSlot: Qualcomm's ICS libui calls fbDev->lockBuffer (+0x98) from FramebufferNativeWindow::lockBuffer; AOSP's does not. */
class LibuiFbLockTest {
    private val sym = "_ZN7android23FramebufferNativeWindow10lockBufferEP13ANativeWindowP19ANativeWindowBuffer"

    /** FramebufferNativeWindow::lockBuffer of the GT-S7560's libui (4.0.4, TUR-S7560XXAMGA), 0xf8f0..0xf933. */
    private val qcom = hex("70b500f18405c66e04462846fbf7a8ec2846d4f89840fbf7aaecfff7cbff4ef6d22122460546fff7e3ff" +
        "d6f8983021463046984728464ef6d3212246fff7d8ff002070bd")

    /** AOSP's shape: lock, wait on the condition while the buffer is the front one (calls through the PLT only), unlock, return 0. */
    private val aosp = hex("70b5044600f18405284600f0fbf8d4f8983001e0fbf7a8ec9942fbd02846fbf7aaec002070bd")

    @Test fun qualcommIcsLibuiCallsTheLockBufferSlot() {
        assertEquals(0x98, GrallocProbe.libuiFbLockSlot(elf(qcom)))
    }

    @Test fun aospLockBufferCallsNothingThroughTheDevice() {
        assertNull(GrallocProbe.libuiFbLockSlot(elf(aosp)))
    }

    @Test fun aLibuiWithoutTheSymbolOrNoElfAnswersNull() {
        assertNull(GrallocProbe.libuiFbLockSlot(elf(qcom, name = "_ZN7android23FramebufferNativeWindow11queueBufferEP13ANativeWindowP19ANativeWindowBuffer")))
        assertNull(GrallocProbe.libuiFbLockSlot(ByteArray(0)))
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    /** A minimal ARM ELF32: one PT_LOAD over the whole file at vaddr 0, .dynsym + .dynstr with one Thumb STT_FUNC at 0x200. */
    private fun elf(code: ByteArray, name: String = sym): ByteArray {
        val codeAt = 0x200
        val str = byteArrayOf(0) + name.toByteArray(Charsets.US_ASCII) + byteArrayOf(0)
        val symAt = 0x100; val strAt = 0x140; val shAt = codeAt + code.size + 0x100
        val d = ByteArray(shAt + 3 * 40)
        val b = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
        d[0] = 0x7f; d[1] = 'E'.code.toByte(); d[2] = 'L'.code.toByte(); d[3] = 'F'.code.toByte(); d[4] = 1; d[5] = 1; d[6] = 1
        b.putShort(16, 3); b.putShort(18, 40); b.putInt(20, 1)
        b.putInt(28, 52); b.putInt(32, shAt); b.putShort(40, 52); b.putShort(42, 32); b.putShort(44, 1); b.putShort(46, 40); b.putShort(48, 3)
        b.putInt(52, 1); b.putInt(56, 0); b.putInt(60, 0); b.putInt(64, 0); b.putInt(68, d.size); b.putInt(72, d.size); b.putInt(76, 5)
        // symbol 1: name 1, value codeAt|1 (Thumb), size, STB_GLOBAL|STT_FUNC
        b.putInt(symAt + 16, 1); b.putInt(symAt + 20, codeAt or 1); b.putInt(symAt + 24, code.size); d[symAt + 28] = 0x12; b.putShort(symAt + 30, 1)
        System.arraycopy(str, 0, d, strAt, str.size)
        System.arraycopy(code, 0, d, codeAt, code.size)
        val dynsym = shAt + 40; val dynstr = shAt + 80
        b.putInt(dynsym + 4, 11); b.putInt(dynsym + 16, symAt); b.putInt(dynsym + 20, 32); b.putInt(dynsym + 24, 2); b.putInt(dynsym + 36, 16)
        b.putInt(dynstr + 4, 3); b.putInt(dynstr + 16, strAt); b.putInt(dynstr + 20, str.size)
        return d
    }
}
