/* Added for OneAEmu, 2026-12-17: bounded log files, ported from AEmulator CE (ylh440104/AEmulator-CE). GPL-3.0. */
package app.aemu.core

import android.content.Context
import java.io.File
import java.io.RandomAccessFile

/**
 * Keeps the machine's log files from filling the phone. Every service log in run/ is appended to across boots, and
 * the binder trace (binder-warn.log) reached 180 MB on a single machine; CE saw a busy image reach 228 GB overnight.
 * A file over its limit keeps only its newest part, so the last runs stay readable for a bug report.
 *
 * The app setting "Limit the size of logs" switches this off (an empty file [OFF_FLAG] in the app's files): the
 * machine runs in its own process, so a plain file is read instead of the cached preferences.
 */
object LogCap {
    const val OFF_FLAG = "logs-uncapped"

    /** run/<service>.log at boot */
    const val BOOT_MAX = 8L shl 20
    /** a service's log when the service is started (again) */
    const val SPAWN_MAX = 16L shl 20
    /** each guest logcat buffer file in dev/log */
    const val LOGD_MAX = 16L shl 20
    /** what a trimmed text log keeps */
    const val KEEP = 4L shl 20

    fun enabled(ctx: Context): Boolean = !File(ctx.filesDir, OFF_FLAG).exists()

    fun setEnabled(ctx: Context, on: Boolean) {
        val f = File(ctx.filesDir, OFF_FLAG)
        if (on) f.delete() else runCatching { f.createNewFile() }
    }

    /** Trims every log of the run directory that is over [BOOT_MAX]. */
    fun atBoot(ctx: Context, bin: File, log: (String) -> Unit) {
        if (!enabled(ctx)) return
        bin.listFiles()?.filter { it.isFile && it.name.endsWith(".log") && it.length() > BOOT_MAX }?.forEach { f ->
            val was = f.length()
            if (keepTail(f, KEEP, text = true)) log("log ${f.name}: ${was shr 20} MB, kept the newest ${KEEP shr 20} MB")
        }
    }

    /** Trims [f] when a service starts and its log is over [SPAWN_MAX]. */
    fun atSpawn(ctx: Context, f: File) {
        if (enabled(ctx) && f.length() > SPAWN_MAX) keepTail(f, KEEP, text = true)
    }

    /**
     * Keeps the last [keep] bytes of [f] in place. A text log starts again at a line boundary, after a note that
     * older lines were dropped. Returns true when the file was trimmed.
     */
    fun keepTail(f: File, keep: Long, text: Boolean): Boolean = runCatching {
        RandomAccessFile(f, "rw").use { r ->
            val len = r.length()
            if (len <= keep) return@runCatching false
            val tail = ByteArray(keep.toInt())
            r.seek(len - keep); r.readFully(tail)
            var from = 0
            if (text) {
                val nl = tail.indexOf('\n'.code.toByte())
                if (nl in 0 until tail.size - 1) from = nl + 1
            }
            r.setLength(0); r.seek(0)
            if (text) r.write("=== older lines dropped: the log was over ${len shr 20} MB ===\n".toByteArray())
            r.write(tail, from, tail.size - from)
            true
        }
    }.getOrDefault(false)
}
