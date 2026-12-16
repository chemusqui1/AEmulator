/* Added for OneAEmu, 2026-12-16. GPL-3.0. */
package app.aemu.core

/**
 * The guest ownership table (root/dhd.owners) keys each row by the host's (st_dev, st_ino) of the file. st_dev of the
 * app's data partition is not stable: after the phone restarts, Android 17 may give the device-mapper block device
 * another minor number (seen on the S25+: 0xfe60 before, 0xfe51 after, and older tables had more). Every row then
 * pointed at a device that no longer exists, and the guest saw its apps' files as root's: the Google app died over and
 * over in DexClassLoader ("Optimized data directory ... is not owned by the current user"), and anything else that
 * checks a file's owner failed the same way.
 *
 * Rows whose device has the same major number as the data partition now (the device mapper) and another minor are moved
 * to the current number. Rows of any other device (a shared folder, a FUSE mount) are left as they are. The order of the
 * rows is kept, so a later row still wins over an earlier one for the same inode.
 */
internal object OwnersDevRemap {
    /** The rows rewritten to [cur] (hex, 16 digits as in the table), or null when nothing needs to change. */
    fun remap(lines: List<String>, cur: Long): List<String>? {
        val curHex = hex(cur)
        val wantMajor = major(cur)
        var changed = false
        val out = lines.map { l ->
            val dev = l.substringBefore(' ', "").takeIf { it.length == 16 }?.toULongOrNull(16)?.toLong()
            if (dev != null && dev != cur && major(dev) == wantMajor) { changed = true; curHex + l.substring(16) } else l
        }
        return if (changed) out else null
    }

    /** Linux's major() of a dev_t: bits 8-19 and 32-63. */
    fun major(dev: Long): Long = ((dev ushr 8) and 0xfff) or ((dev ushr 32) and 0xfff.inv().toLong())

    fun hex(dev: Long): String = String.format("%016x", dev)
}
