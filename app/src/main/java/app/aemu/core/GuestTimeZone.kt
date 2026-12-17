package app.aemu.core

import java.io.File
import java.nio.ByteBuffer

/**
 * The time zone the guest is given. The firmware's time zone database is years old, so the phone's zone name is only
 * passed where that database knows the name and gives it the phone's current offset; otherwise the guest gets the
 * offset alone (Etc/GMT±n), as before.
 *
 * Added 2026-12-17: Samsung's setup wizard (Galaxy S5 5.0) does not list Etc/GMT-1 on its date page, shows the first
 * zone it has (Pacific/Majuro, GMT+12) and saves it when the page is passed: the clock was eleven hours ahead.
 */
object GuestTimeZone {
    fun pick(root: File, zone: java.util.TimeZone = java.util.TimeZone.getDefault(), nowMs: Long = System.currentTimeMillis()): String {
        val hostOffset = zone.getOffset(nowMs) / 1000
        val id = zone.id
        if (id.contains('/') && !id.startsWith("Etc/")) {
            val db = File(root, "system/usr/share/zoneinfo/tzdata")
            val guest = runCatching { if (db.isFile) offsetIn(db.readBytes(), id, nowMs / 1000) else null }.getOrNull()
            if (guest == hostOffset) return id
        }
        val h = hostOffset / 3600
        return if (h == 0) "Etc/GMT" else "Etc/GMT" + (if (h > 0) "-$h" else "+${-h}")
    }

    /** UTC offset in seconds that zone [id] of a bionic tzdata file gives at [nowSec], null when the file does not have it */
    fun offsetIn(tzdata: ByteArray, id: String, nowSec: Long): Int? {
        val b = ByteBuffer.wrap(tzdata)
        if (tzdata.size < 24 || !String(tzdata, 0, 6, Charsets.US_ASCII).startsWith("tzdata")) return null
        val indexOff = b.getInt(12); val dataOff = b.getInt(16); val end = b.getInt(20)
        if (indexOff < 24 || dataOff <= indexOff || end < dataOff || end > tzdata.size) return null
        var p = indexOff
        while (p + 52 <= dataOff) {
            val nameEnd = (p until p + 40).firstOrNull { tzdata[it] == 0.toByte() } ?: (p + 40)
            if (String(tzdata, p, nameEnd - p, Charsets.US_ASCII) == id) {
                val start = dataOff + b.getInt(p + 40); val len = b.getInt(p + 44)
                if (start < dataOff || len < 44 || start + len > tzdata.size) return null
                return tzifOffset(ByteBuffer.wrap(tzdata, start, len).slice(), nowSec)
            }
            p += 52
        }
        return null
    }

    /** the version 1 part of a TZif record: the offset of the last transition at or before [nowSec] */
    private fun tzifOffset(z: ByteBuffer, nowSec: Long): Int? {
        if (z.get(0) != 'T'.code.toByte() || z.get(1) != 'Z'.code.toByte()) return null
        val timeCnt = z.getInt(32); val typeCnt = z.getInt(36)
        if (timeCnt < 0 || typeCnt <= 0) return null
        val times = 44; val idx = times + 4 * timeCnt; val types = idx + timeCnt
        if (types + 6 * typeCnt > z.limit()) return null
        var type = -1
        for (i in 0 until timeCnt) if (z.getInt(times + 4 * i).toLong() <= nowSec) type = z.get(idx + i).toInt() and 0xff
        if (type < 0) type = (0 until typeCnt).firstOrNull { z.get(types + 6 * it + 4).toInt() == 0 } ?: 0
        if (type >= typeCnt) return null
        return z.getInt(types + 6 * type)
    }
}
