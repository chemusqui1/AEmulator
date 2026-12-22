/* OneAEmu, 2026-12-17: hardware video decoding for Android 4.0 - 6.0 guests. GPL-3.0; see LICENSE and NOTICE.md. */
package app.aemu.core

import android.os.Build
import android.os.Process as AProcess
import java.io.File

/**
 * H.264 in the guest decoded by the phone's hardware decoder.
 *
 * Two halves: the host program of RedMagicEMU's video bridge ([EXECUTABLE], native/videobridge/host_decode.c), which
 * decodes on the phone's MediaCodec and serves the guest on the Unix socket /dev/aemu_video; and in the guest an OMX plugin
 * ([PLUGIN_ASSET], native/omxbridge) in the place of the firmware's vendor plugin, /system/lib/libstagefrighthw.so (which
 * TreeFixer sets aside at import). The plugin takes the name of AOSP's software decoder, OMX.google.h264.decoder (and of
 * Samsung's, OMX.SEC.avc.sw.dec, which TouchWiz lists first), so every guest player that used the software decoder gets the phone's, and it makes the firmware's own software decoder when the
 * host program is not running: turned off ([VmSettings.hwVideo]), the plugin leaves the tree and playback is as before.
 */
class HwVideo(private val paths: VmPaths, private val log: (String) -> Unit) {
    companion object {
        const val EXECUTABLE = "libaemuvideohost.so"
        const val PLUGIN_ASSET = "engines/common/libstagefrighthw_aemu.so"
        private const val PLUGIN = "system/lib/libstagefrighthw.so"
        /** a string only the OneAEmu plugin has, so the vendor plugin or the empty stub is never taken for it */
        private val MARK = "OneAEmu hardware video decoder plugin".toByteArray(Charsets.US_ASCII)

        /**
         * 32-bit ARM firmware of Android 4.0 - 6.0 (the OMX plugin interface and a 32-bit mediaserver; later releases run
         * the codecs elsewhere and are not covered) on a phone whose Media NDK can list hardware decoders (Android 10+).
         */
        fun offered(img: GuestImage): Boolean =
            img.arch == GuestArch.ARM && img.api in 14..23 && Build.VERSION.SDK_INT >= 29 &&
                (Build.SUPPORTED_64_BIT_ABIS.contains("arm64-v8a") || Build.SUPPORTED_64_BIT_ABIS.contains("x86_64"))

        internal fun isOurs(f: File): Boolean = f.isFile && f.length() in 1..(1L shl 20) && contains(f.readBytes(), MARK)

        private fun contains(data: ByteArray, needle: ByteArray): Boolean {
            outer@ for (i in 0..data.size - needle.size) {
                for (j in needle.indices) if (data[i + j] != needle[j]) continue@outer
                return true
            }
            return false
        }
    }

    private val socket = File(paths.root, "dev/aemu_video")
    @Volatile private var host: Process? = null

    /**
     * Puts the plugin in the tree, or takes it out ([on] false). Runs before TreeFixer.fixup, whose stub step only fills an
     * empty place, so a tree that needs the empty stub gets it back once the plugin is gone. Returns whether the plugin is in.
     */
    fun prepareTree(img: GuestImage, on: Boolean, open: (String) -> java.io.InputStream): Boolean {
        val f = File(paths.root, PLUGIN)
        val use = on && offered(img)
        if (!use) {
            if (isOurs(f)) {
                f.delete()
                log("hardware video: decoder plugin removed, the guest decodes video in software")
            }
            return false
        }
        // a vendor plugin TreeFixer could not set aside stays (it is not the empty stub, which is 272 bytes of nothing)
        if (f.exists() && !isOurs(f) && f.length() > 4096) {
            log("hardware video: ${f.path.substringAfter("/root/")} is the firmware's own plugin, not replaced")
            return false
        }
        return runCatching {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, ".libstagefrighthw.so.tmp")
            open(PLUGIN_ASSET).use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
            tmp.setReadable(true, false); tmp.setExecutable(true, false)
            check(tmp.renameTo(f)) { "cannot put the plugin in place" }
            true
        }.onFailure { log("hardware video: plugin not installed: ${it.message}") }.getOrDefault(false)
    }

    /** Starts the host decoder program; false (and the guest decodes in software) when it cannot run. */
    fun start(nativeDir: String, start: (ProcessBuilder) -> Process): Boolean {
        stop()
        val exe = File(nativeDir, EXECUTABLE)
        if (!exe.canExecute()) { log("hardware video: $EXECUTABLE is missing, software decoding"); return false }
        socket.parentFile?.mkdirs()
        socket.delete()
        return try {
            val pb = ProcessBuilder(exe.absolutePath, socket.absolutePath, AProcess.myPid().toString())
                .redirectErrorStream(true).redirectOutput(File(paths.bin, "video-host.log"))
            val p = start(pb)
            host = p
            val until = System.currentTimeMillis() + 3_000
            while (!socket.exists() && p.isAlive && System.currentTimeMillis() < until) Thread.sleep(20)
            if (!p.isAlive || !socket.exists()) {
                val why = runCatching { File(paths.bin, "video-host.log").readText().trim().lines().lastOrNull() }.getOrNull()
                p.destroyForcibly(); host = null
                log("hardware video: host decoder did not start${why?.let { " ($it)" } ?: ""}, software decoding")
                false
            } else {
                log("hardware video: H.264 goes to the phone's hardware decoder")
                true
            }
        } catch (e: Exception) {
            host?.destroyForcibly(); host = null
            log("hardware video: host decoder did not start (${e.message}), software decoding")
            false
        }
    }

    fun stop() {
        host?.let { runCatching { it.destroyForcibly() } }
        host = null
        socket.delete()
    }
}
