/* Added for OneAEmu, 2026-12-16. GPL-3.0. */
package app.aemu.core

/**
 * Samsung Galaxy S6 (SM-G920F, TouchWiz 6.0.1): the front camera's beauty filter (SecEffectProcessor in the 64-bit
 * libsecimaging.so) hung the camera app on every photo, and once that was past, every photo came out black.
 *
 * 1. Platform::getPreferredInputFormat(true) answers 'NV21' for a platform it does not know (ro.board.platform is the
 *    phone's own SoC here), but an EglImage of an unknown platform can only be RGBA ("Unsupported format for the EglImage:
 *    NV21"): takePicture fails and the app waits forever. For platform 0 (unknown) it now answers 'RGBA', as it already does
 *    for preferNative == false; the known Exynos and Qualcomm platforms keep their answer:
 *
 *        bl   Platform::getCurrentPlatform
 *        cbz  w0, <return 'NV21'>    ->    cbz w0, <return 'RGBA'>
 *
 * 2. The decoded photo (NV21) is then put into an RGBA EglImage by GraphicBufferWrapper::setImageData. That converts only
 *    when the buffer itself is YUV (with Samsung's external CSC module, libsccore_csc.so, Exynos hardware); for an RGBA buffer
 *    it copies the bytes as they are, which leaves this buffer empty. The function now always takes its software path
 *    (SCImage_convert into the locked buffer, the path it uses when the CSC module is missing):
 *
 *        ldr  w3, [x24, #0xc]        ->    b <the path after SCConverter_create gave null>
 *
 * The match is by code, not by build: each sequence must occur exactly once, and the second one's branch target is read
 * from the `cbz x0` that follows the call to SCConverter_create. Anything else is left alone.
 */
internal object SamsungImagingPatch {
    const val PATCHED = 1
    const val ALREADY = 0
    const val ABSENT = -1

    /** getPreferredInputFormat: prologue, `return 'RGBA'` when preferNative is false, bl getCurrentPlatform, cbz w0 */
    private val PREFERRED = intArrayOf(0xa9bf7bfd.toInt(), 0x53001c00, 0x910003fd.toInt(), 0x350000a0, 0x5288ea40, 0x72a82840,
        0xa8c17bfd.toInt(), 0xd65f03c0.toInt(), ANY, 0x34000100)
    private const val PREFERRED_AT = 9
    /** cbz w0, -0x14: back to the `mov w0, 'RGBA'` of the same function */
    private const val PREFERRED_FIXED = 0x34ffff60

    /** setImageData: ldr w3, [x24, #0xc]; mov w0, #0x5559; movk w0, #0x5056, lsl #16; cmp w3, w0 */
    private val FORMAT_CHECK = intArrayOf(0xb9400f03.toInt(), 0x528aab20, 0x72aa0ac0, 0x6b00007f)
    /** ldr w0, [x22, #0x10]; ldr w1, [x22, #0x14]; ldr w2, [x22, #0x18]; bl SCConverter_create; mov x20, x0; cbz x0, <no converter> */
    private val CONVERTER = intArrayOf(0xb94012c0.toInt(), 0xb94016c1.toInt(), 0xb9401ac2.toInt(), ANY, 0xaa0003f4.toInt(), ANY)
    /** In the S6's library the converter call is 0x148 bytes after the check. */
    const val MAX_GAP = 0x400

    private const val ANY = 0x7fffffff

    fun apply(d: ByteArray): Int {
        var changed = false
        var already = 0

        val pref = unique(d, PREFERRED) { i -> isBl(word(d, i + 4 * 8)) }
        val prefFixed = unique(d, PREFERRED.copyOf().also { it[PREFERRED_AT] = PREFERRED_FIXED }) { i -> isBl(word(d, i + 4 * 8)) }
        if (pref >= 0 && prefFixed < 0) { put(d, pref + 4 * PREFERRED_AT, PREFERRED_FIXED); changed = true }
        else if (pref < 0 && prefFixed >= 0) already++

        val conv = unique(d, CONVERTER) { i -> isBl(word(d, i + 12)) && isCbzX0(word(d, i + 20)) }
        if (conv >= 0) {
            val cbz = word(d, conv + 20)
            val target = conv + 20 + 4 * signExtend((cbz ushr 5) and 0x7ffff, 19)
            val check = unique(d, FORMAT_CHECK)
            val fixedCheck = unique(d, intArrayOf(ANY) + FORMAT_CHECK.copyOfRange(1, FORMAT_CHECK.size)) { i ->
                val w = word(d, i)
                (w and 0xfc000000.toInt()) == 0x14000000 && i + 4 * signExtend(w and 0x3ffffff, 26) == target
            }
            if (check >= 0 && conv > check && conv - check <= MAX_GAP && target > conv) {
                put(d, check, 0x14000000 or (((target - check) / 4) and 0x3ffffff))
                changed = true
            } else if (check < 0 && fixedCheck >= 0) already++
        }

        return when {
            changed -> PATCHED
            already == 2 -> ALREADY
            else -> ABSENT
        }
    }

    private fun isBl(w: Int) = (w and 0xfc000000.toInt()) == 0x94000000.toInt()
    private fun isCbzX0(w: Int) = (w and 0xff00001f.toInt()) == 0xb4000000.toInt()
    private fun signExtend(v: Int, bits: Int) = (v shl (32 - bits)) shr (32 - bits)

    private fun word(d: ByteArray, i: Int): Int =
        if (i < 0 || i + 4 > d.size) 0
        else (d[i].toInt() and 0xff) or ((d[i + 1].toInt() and 0xff) shl 8) or ((d[i + 2].toInt() and 0xff) shl 16) or (d[i + 3].toInt() shl 24)

    private fun put(d: ByteArray, i: Int, w: Int) {
        d[i] = w.toByte(); d[i + 1] = (w shr 8).toByte(); d[i + 2] = (w shr 16).toByte(); d[i + 3] = (w shr 24).toByte()
    }

    /** The only 4-aligned offset where the words of [p] occur ([ANY] matches any word, [ok] must hold); -1 if none, -2 if more. */
    private fun unique(d: ByteArray, p: IntArray, ok: (Int) -> Boolean = { true }): Int {
        var found = -1
        var i = 0
        val first = p[0]
        while (i + 4 * p.size <= d.size) {
            if (first == ANY || word(d, i) == first) {
                var j = 1
                while (j < p.size && (p[j] == ANY || word(d, i + 4 * j) == p[j])) j++
                if (j == p.size && ok(i)) { if (found >= 0) return -2; found = i }
            }
            i += 4
        }
        return found
    }
}
