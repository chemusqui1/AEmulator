/* Added for OneAEmu, 2026-12-17: switches for the speed-ups of the 32-bit (KK) engine. GPL-3.0; see LICENSE and NOTICE.md. */
package app.aemu.core

import android.content.Context
import java.io.File

/**
 * The app settings of the "Performance" group. Each is an empty file in the app's files when switched OFF, so the default is on
 * and the VM's own process (TreeFixer runs there) reads the current value without a cached SharedPreferences.
 */
object Perf32 {
    /** TreeFixer.wrapKkGralloc: app frames stay on the phone's GPU instead of going through guest memory twice a frame */
    const val GPU_FRAMES_OFF = "perf-gpu-frames-off"
    /** GuestRunner.noSmc (GUEST_NO_SMC / DHD_NO_SMC): skip write-trap page faults on ARM code pages and rely on ARM cacheflush(2) */
    const val FAST_JIT_OFF = "perf-fast-jit-off"

    fun gpuFrames(ctx: Context): Boolean = !File(ctx.filesDir, GPU_FRAMES_OFF).exists()

    fun setGpuFrames(ctx: Context, on: Boolean) = setFlag(ctx, GPU_FRAMES_OFF, !on)

    fun fastJit(ctx: Context): Boolean = !File(ctx.filesDir, FAST_JIT_OFF).exists()

    fun setFastJit(ctx: Context, on: Boolean) = setFlag(ctx, FAST_JIT_OFF, !on)

    private fun setFlag(ctx: Context, name: String, present: Boolean) {
        val f = File(ctx.filesDir, name)
        if (present) runCatching { f.createNewFile() } else f.delete()
    }
}
