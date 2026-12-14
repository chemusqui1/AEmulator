/* Added for OneAEmu, 2026-12-14. GPL-3.0. */
package app.aemu.core

/**
 * Samsung Galaxy A5 2016 (SM-A510F, TouchWiz 5.1.1, Exynos 7580): SurfaceFlinger dies a few seconds into the boot,
 * either on the main thread in ConsumerBase::acquireBufferLocked or on a binder thread in ~sp<IBinder> while
 * BnSurfaceComposer::onTransact frees a Vector<ComposerState>. Both objects had their vtable word zeroed.
 *
 * Cause: Samsung's 32-bit libgui, in android::Surface::queueBuffer, treats every queued buffer's handle as the handle of
 * its Exynos gralloc. It reads a word at handle+0x74 (when it is not zero, the four words after it are copied into the
 * Surface), and on the way out it clears the five words handle+0x74..0x87:
 *
 *     ldr  r4, [r4, #0x3c]      ; ANativeWindowBuffer::handle
 *     ldr  r0, [r4, #0x74]      ; e4 6b 60 6f, then cbz r0
 *     ...
 *     str  r1, [r4, #0x74]      ; r1 = 0
 *     str  r1, [r4, #0x78]
 *     str  r1, [r4, #0x7c]
 *     str.w r1, [r4, #0x80]
 *     str.w r1, [r4, #0x84]
 *
 * The engine's gralloc hands out the default gralloc's handle, 40 bytes. The heap allocator puts the next object right
 * after it, so the stores zeroed the first words of a neighbouring object: a BufferQueue consumer or a layer's handle.
 * (Found with the translator's OA_WATCH memory watch: the zeroing store came from libgui+0x3b922 with r4 = the handle.)
 *
 * The fix makes the read give 0 (`movs r0, #0`, so the copy is skipped, as for any handle that does not carry those
 * fields) and replaces the five stores with Thumb no-ops of the same sizes. No gralloc that runs under the engine fills
 * those fields, so nothing is lost.
 *
 * The match is by code, not by build: the load must be followed by `cbz r0`, the store sequence must follow it within
 * [MAX_GAP] bytes, and each must occur exactly once. Anything else is left alone.
 */
internal object SamsungQueueBufferPatch {
    const val PATCHED = 1
    const val ALREADY = 0
    const val ABSENT = -1

    /** ldr r4, [r4, #0x3c]; ldr r0, [r4, #0x74] */
    private val LOAD = bytes(0xe4, 0x6b, 0x60, 0x6f)
    /** ldr r4, [r4, #0x3c]; movs r0, #0 */
    private val LOAD_FIXED = bytes(0xe4, 0x6b, 0x00, 0x20)
    /** str r1, [r4, #0x74]; str r1, [r4, #0x78]; str r1, [r4, #0x7c]; str.w r1, [r4, #0x80]; str.w r1, [r4, #0x84] */
    private val STORES = bytes(0x61, 0x67, 0xa1, 0x67, 0xe1, 0x67, 0xc4, 0xf8, 0x80, 0x10, 0xc4, 0xf8, 0x84, 0x10)
    /** nop; nop; nop; nop.w; nop.w */
    private val STORES_FIXED = bytes(0x00, 0xbf, 0x00, 0xbf, 0x00, 0xbf, 0xaf, 0xf3, 0x00, 0x80, 0xaf, 0xf3, 0x00, 0x80)
    /** In the A5's libgui the stores are 0x188 bytes after the load. */
    const val MAX_GAP = 0x400

    fun apply(d: ByteArray): Int {
        val load = unique(d, LOAD) { i -> isCbzR0(d, i + LOAD.size) }
        val loadFixed = unique(d, LOAD_FIXED) { i -> isCbzR0(d, i + LOAD_FIXED.size) }
        val stores = unique(d, STORES)
        val storesFixed = unique(d, STORES_FIXED)
        fun near(l: Int, s: Int) = l >= 0 && s > l && s - l <= MAX_GAP
        if (load >= 0 && near(load, stores) && loadFixed < 0) {
            LOAD_FIXED.copyInto(d, load)
            STORES_FIXED.copyInto(d, stores)
            return PATCHED
        }
        if (load < 0 && stores < 0 && near(loadFixed, storesFixed)) return ALREADY
        return ABSENT
    }

    /** Thumb `cbz r0, <forward>`: 0xb1/0xb3 high byte, Rn = 0 in the low three bits. */
    private fun isCbzR0(d: ByteArray, i: Int): Boolean {
        if (i + 1 >= d.size) return false
        val lo = d[i].toInt() and 0xff
        val hi = d[i + 1].toInt() and 0xff
        return (hi == 0xb1 || hi == 0xb3) && (lo and 7) == 0
    }

    /** The only offset where [p] occurs (and [ok] holds), -1 if none, -2 if more than one. Thumb code is 2-aligned. */
    private fun unique(d: ByteArray, p: ByteArray, ok: (Int) -> Boolean = { true }): Int {
        var found = -1
        var i = 0
        while (i + p.size <= d.size) {
            var j = 0
            while (j < p.size && d[i + j] == p[j]) j++
            if (j == p.size && ok(i)) { if (found >= 0) return -2; found = i }
            i += 2
        }
        return found
    }

    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
}
