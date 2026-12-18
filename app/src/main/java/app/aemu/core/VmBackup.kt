/* Added for OneAEmu, 2026-12-18: backup of every machine to a folder, and its restore. GPL-3.0; see LICENSE and NOTICE.md. */
package app.aemu.core

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import app.aemu.AppPrefs
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult.CONTINUE
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * A backup is a folder ("OneAEmu yyyy-MM-dd HH.mm") the person picks with the system's folder picker, so it lives outside the
 * app and survives an uninstall: one .aessvm per machine ([VmArchive], the same file as VM settings > Export) and
 * [APP_FILE] with the app's own settings and the library's folders.
 *
 * A machine is saved either whole (system, settings and data) or without its system: then it is much smaller, and the
 * restore puts its data and settings onto a machine imported again from the same firmware ([VmArchiveStorage.restoreData]).
 */
internal object VmBackup {
    const val EXT = ".aessvm"
    const val APP_FILE = "oneaemu-app.json"
    private const val MIME = "application/octet-stream"

    // ---------------------------------------------------------------- backup

    /** Bytes the backup of [img] will roughly take: gzip packs a firmware tree to about 60 %. */
    fun estimate(ctx: Context, img: GuestImage, withSystem: Boolean): Long {
        val paths = VmPaths(ctx, img.id)
        val data = ImageStore.du(File(paths.root, "data"))
        val all = if (withSystem) ImageStore.du(paths.dir) else data
        return all * 6 / 10
    }

    class Result(val done: List<String>, val failed: List<Pair<String, String>>, val folder: String)

    fun backup(ctx: Context, tree: Uri, ids: List<String>, withSystem: Boolean,
               progress: (index: Int, total: Int, name: String) -> Unit, cancelled: () -> Boolean): Result {
        val cr = ctx.contentResolver
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val folderName = "OneAEmu " + SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.ROOT).format(Date())
        val folder = DocumentsContract.createDocument(cr, parent, DocumentsContract.Document.MIME_TYPE_DIR, folderName)
            ?: throw IOException("Cannot create the backup folder")
        val done = ArrayList<String>()
        val failed = ArrayList<Pair<String, String>>()
        val images = ids.mapNotNull { ImageStore.get(ctx, it) }
        for ((i, img) in images.withIndex()) {
            if (cancelled()) break
            progress(i, images.size, img.name)
            val file = DocumentsContract.createDocument(cr, folder, MIME, fileName(img))
            if (file == null) { failed += img.name to "Cannot create the file"; continue }
            runCatching {
                VmArchiveStorage.export(ctx, img, VmArchive.Selection(system = withSystem, config = true, data = true), file) {
                    if (cancelled()) throw IOException("cancelled")
                }
            }.onSuccess { done += img.name }.onFailure {
                runCatching { DocumentsContract.deleteDocument(cr, file) }
                failed += img.name to (it.userMessageOrNull(ctx) ?: it.message ?: it.javaClass.simpleName)
            }
        }
        runCatching {
            DocumentsContract.createDocument(cr, folder, "application/json", APP_FILE)?.let { uri ->
                cr.openOutputStream(uri, "wt")?.use { it.write(appSettings(ctx).toString(2).toByteArray()) }
            }
        }
        return Result(done, failed, folderName)
    }

    private fun fileName(img: GuestImage) =
        img.name.replace(Regex("[^\\p{L}\\p{N} ._-]"), "_").take(80).trim().ifEmpty { "VM" } + " (${img.id})$EXT"

    // ---------------------------------------------------------------- app settings

    /** Small files the app keeps next to the machines (window options, controller profiles...), besides its preferences. */
    private fun settingFiles(ctx: Context): List<File> = ctx.filesDir.listFiles().orEmpty().filter {
        it.isFile && !Files.isSymbolicLink(it.toPath()) && it.length() < 1_048_576 &&
            !it.name.endsWith(".lock") && !it.name.startsWith("live-vm") && it.name != "profileInstalled"
    }

    fun appSettings(ctx: Context): JSONObject {
        val prefs = JSONObject()
        for ((k, v) in AppPrefs.prefs(ctx).all) {
            val t = when (v) { is Boolean -> "b"; is Int -> "i"; is Long -> "l"; is Float -> "f"; is String -> "s"; is Set<*> -> "S"; else -> continue }
            prefs.put(k, JSONObject().put("t", t).put("v", if (v is Set<*>) JSONArray(v.toList()) else v))
        }
        val files = JSONObject()
        for (f in settingFiles(ctx)) runCatching { files.put(f.name, f.readText()) }
        return JSONObject().put("version", 1).put("prefs", prefs).put("files", files)
    }

    /** [ids]: old machine id to the id it has now, for the library's folders and order. */
    fun restoreAppSettings(ctx: Context, json: JSONObject, ids: Map<String, String>) {
        val edit = AppPrefs.prefs(ctx).edit()
        val prefs = json.optJSONObject("prefs") ?: JSONObject()
        for (k in prefs.keys()) {
            val o = prefs.getJSONObject(k)
            when (o.optString("t")) {
                "b" -> edit.putBoolean(k, o.getBoolean("v"))
                "i" -> edit.putInt(k, o.getInt("v"))
                "l" -> edit.putLong(k, o.getLong("v"))
                "f" -> edit.putFloat(k, o.getDouble("v").toFloat())
                "s" -> edit.putString(k, if (k == "library_layout") remapIds(o.getString("v"), ids) else o.getString("v"))
                "S" -> edit.putStringSet(k, o.getJSONArray("v").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() })
            }
        }
        edit.commit()
        val files = json.optJSONObject("files") ?: JSONObject()
        for (name in files.keys()) {
            if (name.contains('/') || name.startsWith(".") || name.endsWith(".lock") || name.startsWith("live-vm")) continue
            runCatching { File(ctx.filesDir, name).writeText(files.getString(name)) }
        }
    }

    internal fun remapIds(layout: String, ids: Map<String, String>): String {
        if (ids.all { (a, b) -> a == b }) return layout
        // ids are 6 letters/digits and appear in the layout only as whole JSON strings
        return Regex("\"([a-z0-9]{6})\"").replace(layout) { m -> "\"" + (ids[m.groupValues[1]] ?: m.groupValues[1]) + "\"" }
    }

    // ---------------------------------------------------------------- restore

    enum class Action { NEW, DATA, PRESENT, NO_ROM, BAD }

    /** One backup file and what restoring it would do; [target] is the machine that receives a data-only backup. */
    class Entry(val uri: Uri, val file: String, val id: String, val name: String, val model: String, val release: String,
                val source: String, val withSystem: Boolean, val action: Action, val target: GuestImage? = null)

    class Scan(val entries: List<Entry>, val app: Uri?)

    fun scan(ctx: Context, tree: Uri): Scan {
        val files = ArrayList<Pair<Uri, String>>()
        var app: Uri? = null
        fun walk(doc: String, depth: Int) {
            for ((childDoc, name, mime) in children(ctx, tree, doc)) {
                val uri = DocumentsContract.buildDocumentUriUsingTree(tree, childDoc)
                when {
                    mime == DocumentsContract.Document.MIME_TYPE_DIR -> if (depth < 1) walk(childDoc, depth + 1)
                    name.endsWith(EXT, true) -> files += uri to name
                    name == APP_FILE && (app == null || depth == 0) -> app = uri
                }
            }
        }
        walk(DocumentsContract.getTreeDocumentId(tree), 0)
        val machines = ImageStore.list(ctx)
        val fingerprints = HashMap<String, String>()
        fun fp(img: GuestImage) = fingerprints.getOrPut(img.id) { VmArchiveStorage.fingerprint(VmPaths(ctx, img.id)) }
        val taken = HashSet<String>()
        val entries = files.sortedBy { it.second.lowercase() }.map { (uri, name) ->
            runCatching {
                val profile = (ctx.contentResolver.openInputStream(uri) ?: throw IOException("unreadable")).use { VmArchive.profile(it) }
                val o = JSONObject(profile.json)
                val img = GuestImage.fromJson(o)
                val romFp = o.optString("aessvmRomFingerprint")
                fun entry(action: Action, target: GuestImage? = null) = Entry(uri, name, img.id, img.name,
                    listOf(img.brand, img.model).filter { it.isNotBlank() }.joinToString(" "), img.release, img.sourceName,
                    profile.selection.system, action, target)
                when {
                    profile.selection.system -> entry(if (machines.any { it.id == img.id }) Action.PRESENT else Action.NEW)
                    !profile.selection.data -> entry(Action.BAD)
                    else -> {
                        val same = machines.filter { it.model == img.model && romFp.isNotBlank() && fp(it) == romFp }
                        val target = same.firstOrNull { it.id == img.id }
                            ?: same.filter { it.id !in taken }.let { free -> free.firstOrNull { it.name == img.name } ?: free.firstOrNull() }
                        if (target == null) entry(Action.NO_ROM) else { taken += target.id; entry(Action.DATA, target) }
                    }
                }
            }.getOrElse { Entry(uri, name, "", name, "", "", "", false, Action.BAD) }
        }
        return Scan(entries, app)
    }

    private fun children(ctx: Context, tree: Uri, doc: String): List<Triple<String, String, String>> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, doc)
        val out = ArrayList<Triple<String, String, String>>()
        ctx.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
            while (c.moveToNext()) out += Triple(c.getString(0), c.getString(1) ?: "", c.getString(2) ?: "")
        }
        return out
    }

    fun restore(ctx: Context, entries: List<Entry>, app: Uri?,
                progress: (index: Int, total: Int, name: String) -> Unit, cancelled: () -> Boolean): Result {
        val done = ArrayList<String>()
        val failed = ArrayList<Pair<String, String>>()
        val ids = HashMap<String, String>()
        for ((i, e) in entries.withIndex()) {
            if (cancelled()) break
            progress(i, entries.size, e.name)
            val check = { _: String -> if (cancelled()) throw IOException("cancelled") }
            runCatching {
                when (e.action) {
                    Action.NEW -> VmArchiveStorage.restore(ctx, e.uri, keepId = true, check)
                    Action.DATA -> VmArchiveStorage.restoreData(ctx, e.target!!, e.uri, check)
                    else -> throw IllegalStateException("nothing to restore")
                }
            }.onSuccess { ids[e.id] = it.id; done += it.name }
                .onFailure { failed += e.name to (it.userMessageOrNull(ctx) ?: it.message ?: it.javaClass.simpleName) }
        }
        if (app != null && !cancelled()) runCatching {
            val json = ctx.contentResolver.openInputStream(app)?.use { JSONObject(it.readBytes().toString(Charsets.UTF_8)) }
            if (json != null) restoreAppSettings(ctx, json, ids)
        }
        return Result(done, failed, "")
    }

    /** Deletes a tree without following links out of it. */
    fun deleteTree(dir: File) {
        if (!Files.exists(dir.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
        Files.walkFileTree(dir.toPath(), object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(p: Path, a: BasicFileAttributes) = CONTINUE.also { p.toFile().setWritable(true, false) }
            override fun visitFile(p: Path, a: BasicFileAttributes) = CONTINUE.also { Files.delete(p) }
            override fun postVisitDirectory(p: Path, e: IOException?) = CONTINUE.also { if (e != null) throw e; Files.delete(p) }
        })
    }
}
