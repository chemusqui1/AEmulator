package app.aemu.importer

import java.io.File
import app.aemu.archive.ArcStreams
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream
import org.apache.commons.compress.compressors.CompressorStreamFactory

/**
 * Samsung CSC (Consumer Software Customization) packages: the carrier / country defaults that live in
 * /system/csc (customer.xml, others.xml, sales_code.dat, ...). Samsung firmware reads them at boot and in several
 * system services; with no real CSC the importer only has an empty stub.
 *
 * Odin ships it as `GT-xxxx-CSC-<code>.tar.md5` holding `csc.rfs`, a small FAT volume with `csc.zip` inside; the
 * zip carries the files of the system/csc folder plus a few carrier apps and libraries. Only the data under system/csc is taken: the
 * carrier apps are bundled extras, and customer.xml may name an input method among them that would then be missing.
 * Content-first: a zip, a (compressed) tar, a FAT image, or any nesting of those is understood whatever its name.
 *
 * Modified for OneAEmu (2026-12-18): from Android 4.1 on the CSC tar (and the single HOME tar of a combined firmware) holds
 * cache.img(.ext4), a sparse ext4 volume whose recovery/sec_csc.zip carries system/csc; it is read too. A multi-CSC package
 * (OXX, OXM: system/csc/<code>/system/csc/... next to a default set) is flattened to one sales code, see [pick].
 */
internal object CscPackage {
    private const val MAX_FILE = 4L shl 20
    private const val MAX_TOTAL = 32L shl 20
    private const val MAX_FILES = 1024
    private const val MAX_NESTED = 160L shl 20

    private val CONTAINER_EXT = Regex("(?i).*\\.(rfs|img|zip|tar|md5|bin|ext4|gz|xz|bz2|tgz|7z)$")
    private val CSC_WORD = Regex("(?i)(^|[^a-z])csc([^a-z]|$)")
    private val SAFE_NAME = Regex("[A-Za-z0-9._+-]+")
    /** The volume a CSC tar of Android 4.1+ keeps the CSC in (recovery/sec_csc.zip). */
    private val CACHE_IMAGE = Regex("(?i)cache\\.img(\\.ext4)?")
    /** Bundled carrier apps, libraries and keyboard dictionaries: only the carrier data under system/csc is wanted. */
    private val SKIPPED_EXT = Regex("(?i).*\\.(apk|so|odex|oat|vdex|ldb|jar)$")
    /** One sales code's set inside a multi-CSC package: system/csc/<code>/system/csc/<file>. */
    private val NESTED = Regex("system/csc/([A-Za-z0-9]{3}|common)/system/csc/([^/]+)")
    private val KNOWN = setOf("customer.xml", "others.xml", "sales_code.dat", "contents.db", "isnew_csc.txt", "feature.xml")

    /** A package or image whose file name says CSC ("GT-I5500-CSC-SERJJ2.tar.md5", "csc.rfs", "CSC_SER.zip"). */
    fun isCscContainer(base: String) = CONTAINER_EXT.matches(base) && CSC_WORD.containsMatchIn(base)

    /** cache.img / cache.img.ext4: of an Odin tar of Android 4.1+, where the CSC is kept (see the class comment). */
    fun isCacheImage(base: String) = CACHE_IMAGE.matches(base)

    /** "system/csc/customer.xml", "csc/customer.xml" or a bare "customer.xml" -> "system/csc/customer.xml"; anything else null. */
    fun target(path: String): String? {
        val parts = path.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.any { it == ".." || !SAFE_NAME.matches(it) }) return null
        val i = parts.indexOfFirst { it.equals("csc", true) }
        val rest = when {
            i == 0 || (i == 1 && parts[0].equals("system", true)) -> parts.drop(i + 1)
            parts.size == 1 && parts[0].lowercase() in KNOWN -> parts
            else -> return null
        }
        if (rest.isEmpty()) return null
        val fixed = rest.dropLast(1) + rest.last().let { if (it.lowercase() in KNOWN) it.lowercase() else it }
        return "system/csc/" + fixed.joinToString("/")
    }

    /**
     * The CSC files of [input] as target path -> bytes. [scratch] receives temporary copies that the caller deletes.
     * Fails when nothing that looks like CSC data (customer.xml or sales_code.dat) is found. [prefer] (sales codes, e.g.
     * from the firmware's file name) and [country] (ISO code) choose the set of a multi-CSC package, see [pick].
     */
    fun read(input: InputStream, name: String, scratch: File, prefer: List<String> = emptyList(), country: String? = null,
             choose: ((List<String>) -> Int)? = null): Map<String, ByteArray> {
        val sink = Sink()
        collect(input, name, scratch, 0, sink)
        val files = pick(sink.files, prefer, country, choose)
        require(files.keys.any { it.endsWith("/customer.xml") || it.endsWith("/sales_code.dat") }) {
            "No CSC data (customer.xml, sales_code.dat) found in this file"
        }
        return files
    }

    /** The sales codes a multi-CSC package has sets for (system/csc/<code>/system/csc/...), sorted; empty for a single CSC. */
    fun codes(files: Map<String, ByteArray>): List<String> =
        files.keys.mapNotNull { NESTED.matchEntire(it)?.groupValues?.get(1) }.filter { it != "common" }.distinct().sorted()

    /**
     * A multi-CSC package flattened to one sales code, as the phone's recovery does from the code in /efs: the default files
     * at the top of system/csc, then common/system/csc, then <code>/system/csc over them; the other codes' folders are dropped.
     * The code is the first of [prefer] the package has, else the first whose others.xml / customer.xml names [country],
     * else none (the default set the package ships at the top). A single CSC is returned as it is.
     * Modified for OneAEmu (2026-12-18): with [choose] (a screen to ask on) and more than one code, the person picks: [choose]
     * gets one label per code ("PHE · SPAIN"), the suggested one first, and answers its position (a negative one keeps the suggestion).
     */
    fun pick(files: Map<String, ByteArray>, prefer: List<String>, country: String?, choose: ((List<String>) -> Int)? = null): Map<String, ByteArray> {
        val codes = codes(files)
        if (codes.isEmpty()) return files
        fun tagOf(code: String, tag: String): String? = listOf("others.xml", "customer.xml").firstNotNullOfOrNull { f ->
            files["system/csc/$code/system/csc/$f"]?.let { Regex("<$tag>\\s*([^<]*?)\\s*</$tag>").find(String(it, Charsets.UTF_8))?.groupValues?.get(1) }
        }
        fun iso(code: String): String? = tagOf(code, "CountryISO")?.takeIf { it.length == 2 }
        val suggested = prefer.map { it.uppercase() }.firstOrNull { it in codes }
            ?: country?.takeIf { it.length == 2 }?.let { c -> codes.firstOrNull { iso(it).equals(c, true) } }
            ?: files["system/csc/sales_code.dat"]?.let { String(it, Charsets.UTF_8).trim().uppercase() }?.takeIf { it in codes }
        val code = if (choose != null && codes.size > 1) {
            val ordered = listOfNotNull(suggested) + codes.filter { it != suggested }
            val i = choose(ordered.map { c -> listOfNotNull(c, tagOf(c, "Country")?.takeIf { it.isNotBlank() }).joinToString(" · ") })
            ordered.getOrNull(i) ?: suggested
        } else suggested
        val out = LinkedHashMap<String, ByteArray>()
        for ((k, v) in files) if (NESTED.matchEntire(k) == null && !Regex("system/csc/([A-Za-z0-9]{3}|common)/.*").matches(k)) out[k] = v
        for (set in listOfNotNull("common", code)) for ((k, v) in files) {
            val m = NESTED.matchEntire(k) ?: continue
            if (m.groupValues[1] == set) out["system/csc/" + m.groupValues[2]] = v
        }
        return out
    }

    private class Sink {
        val files = LinkedHashMap<String, ByteArray>()
        private var total = 0L
        fun put(key: String, s: InputStream) {
            if (SKIPPED_EXT.matches(key)) return
            val b = s.readNBytesLimited(MAX_FILE) ?: return
            check(files.size < MAX_FILES && total + b.size <= MAX_TOTAL) { "CSC package is too large" }
            total += b.size
            files[key] = b
        }
    }

    /** The whole stream, or null (the rest is skipped) when it is larger than [limit]: such a file is no carrier setting. */
    private fun InputStream.readNBytesLimited(limit: Long): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16384)
        while (true) {
            val n = read(buf)
            if (n < 0) break
            if (out.size() + n > limit) { while (read(buf) >= 0) {}; return null }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private class NoClose(s: InputStream) : FilterInputStream(s) { override fun close() {} }

    private fun collect(input: InputStream, name: String, scratch: File, depth: Int, sink: Sink) {
        require(depth <= 5) { "Too many nested archives" }
        val src = input.buffered(65536)
        src.mark(2048)
        val head = ByteArray(2048)
        var count = 0
        while (count < head.size) { val n = src.read(head, count, head.size - count); if (n < 0) break; count += n }
        src.reset()
        val h = head.copyOf(count)
        fun magic(offset: Int, value: String) = count >= offset + value.length &&
            String(h, offset, value.length, Charsets.ISO_8859_1) == value
        val lower = name.lowercase()
        if (magic(0, "PK\u0003\u0004")) {
            ZipArchiveInputStream(src).use { zip ->
                while (true) {
                    val e = zip.nextZipEntry ?: break
                    if (e.isDirectory) continue
                    val t = target(e.name)
                    if (t != null) sink.put(t, NoClose(zip))
                    else if (isCscContainer(e.name.substringAfterLast('/'))) collect(NoClose(zip), e.name.substringAfterLast('/'), scratch, depth + 1, sink)
                }
            }
            return
        }
        val compressed = runCatching { CompressorStreamFactory.detect(src) }.getOrNull()
        if (compressed != null) {
            ArcStreams.byName(compressed, src).use {
                collect(it, lower.substringBeforeLast('.', lower), scratch, depth + 1, sink)
            }
            return
        }
        if (magic(257, "ustar") || lower.endsWith(".tar") || lower.endsWith(".tar.md5")) {
            TarArchiveInputStream(src).use { tar ->
                while (true) {
                    val e = tar.nextTarEntry ?: break
                    if (!e.isFile) continue
                    val base = PartitionNames.stripOdinMd5(e.name.substringAfterLast('/'))
                    val t = target(e.name)
                    if (t != null) sink.put(t, NoClose(tar))
                    // a CSC tar of the first Samsung Androids names its volume cache.rfs, with nothing about CSC in the name;
                    // from 4.1 on it is cache.img(.ext4)
                    else if (isCscContainer(base) || base.endsWith(".rfs", true) || isCacheImage(base)) collect(NoClose(tar), base, scratch, depth + 1, sink)
                }
            }
            return
        }
        // cache.img of Android 4.1+: ext4, usually sparse (Odin flashes it as it is); the CSC is recovery/sec_csc.zip in it
        val sparse = count >= 4 && (h[0].toInt() and 0xff) == 0x3A && (h[1].toInt() and 0xff) == 0xFF &&
            (h[2].toInt() and 0xff) == 0x26 && (h[3].toInt() and 0xff) == 0xED
        val ext4 = count >= 0x43A && (h[0x438].toInt() and 0xff) == 0x53 && (h[0x439].toInt() and 0xff) == 0xEF
        if (sparse || ext4) { collectExt4(src, sparse, scratch, depth, sink); return }
        // Samsung XSR raw flash dump (cache.rfs of the I5700 Spica and its generation): the FAT volume is inside it
        val xsr = app.aemu.importer.tools.FirmwareToolset.isXsrDump(h)
        if (xsr || FatReader.probe(h)) {
            var img = Files.createTempFile(scratch.toPath(), "csc-", ".img").toFile()
            var flat: File? = null
            try {
                img.outputStream().use { src.copyTo(it, 1 shl 16) }
                if (xsr) {
                    flat = app.aemu.importer.tools.FirmwareToolset.unwrapXsr(img, scratch) { }
                    img.delete(); img = flat
                }
                val fat = FatReader.open(img) ?: throw IOException("Not a FAT volume")
                fat.use {
                    for (e in it.files()) {
                        val base = e.path.substringAfterLast('/')
                        val t = target(e.path)
                        if (t != null && e.size <= MAX_FILE) {
                            val tmp = java.io.ByteArrayOutputStream()
                            it.copy(e, tmp, MAX_FILE)
                            sink.put(t, tmp.toByteArray().inputStream())
                        } else if (isCscContainer(base) && e.size in 1..MAX_NESTED) {
                            val nested = Files.createTempFile(scratch.toPath(), "csc-n-", ".bin").toFile()
                            try {
                                nested.outputStream().use { o -> it.copy(e, o) }
                                nested.inputStream().use { s -> collect(s, base, scratch, depth + 1, sink) }
                            } finally { nested.delete() }
                        }
                    }
                }
            } finally { img.delete(); flat?.delete() }
            return
        }
        throw IOException("Not a CSC package")
    }

    private fun collectExt4(src: InputStream, sparse: Boolean, scratch: File, depth: Int, sink: Sink) {
        val img = Files.createTempFile(scratch.toPath(), "csc-", ".img").toFile()
        try {
            img.outputStream().use { src.copyTo(it, 1 shl 16) }
            java.nio.channels.FileChannel.open(img.toPath(), java.nio.file.StandardOpenOption.READ).use { ch ->
                val raw = ChannelSource(ch)
                val fs = Ext4Reader(if (sparse) SparseSource(listOf(raw)) else raw)
                val found = ArrayList<Pair<String, Ext4Reader.Node>>()
                fs.walk { path, node -> if (node.isFile) found.add(path to node) }
                for ((path, node) in found) {
                    val base = path.substringAfterLast('/')
                    val t = target(path)
                    if (t != null && node.size <= MAX_FILE) sink.put(t, fs.readAll(node).inputStream())
                    else if (isCscContainer(base) && node.size in 1..MAX_NESTED) {
                        val nested = Files.createTempFile(scratch.toPath(), "csc-n-", ".bin").toFile()
                        try {
                            nested.outputStream().use { o -> fs.copy(node, o) }
                            nested.inputStream().use { s -> collect(s, base, scratch, depth + 1, sink) }
                        } finally { nested.delete() }
                    }
                }
            }
        } finally { img.delete() }
    }
}
