/* AEmulator Sunset addition, 2026-10-03. GPL-3.0; see LICENSE. */
package app.aemu.core

import app.aemu.R
import android.content.Context
import android.net.Uri
import android.system.Os
import java.io.File
import java.util.Locale
import org.json.JSONObject

internal object VmArchiveStorage {
    fun export(ctx: Context, img: GuestImage, selection: VmArchive.Selection, uri: Uri, progress: (String) -> Unit) {
        VmStorageLease(ctx.filesDir).use { lease ->
            lease.acquire()
            GuestStorageWriters.requireIdle(ctx)
            val paths = VmPaths(ctx, img.id)
            val owners = HashMap<String, Pair<Long, Long>>()
            if (paths.owners.isFile) paths.owners.forEachLine { line ->
                val fields = line.trim().split(Regex("\\s+"))
                if (fields.size == 4) runCatching {
                    owners[fields.take(2).joinToString(" ")] = fields[2].toLong(16) to fields[3].toLong(16)
                }
            }
            val profile = img.copy(baseId = "").toJson().put("aessvmIncludesData", selection.data)
                .put("aessvmIncludesConfig", selection.config)
                .put("aessvmRomFingerprint", fingerprint(paths))
            if (!selection.config) profile.remove("settings")
            val json = profile.toString(2)
            (ctx.contentResolver.openOutputStream(uri, "wt") ?: localizedError("Cannot open export file", R.string.err_cannot_open_export_file)).use { out ->
                VmArchive.export(paths.dir, json, selection, out, { file ->
                    val st = Os.lstat(file.path)
                    val key = String.format(Locale.ROOT, "%016x %016x", st.st_dev, st.st_ino)
                    val pair = owners[key] ?: (0L to 0L)
                    VmArchive.Metadata(st.st_mode, pair.first, pair.second)
                }, progress)
            }
        }
    }

    data class SettingsImport(val image: GuestImage, val fingerprint: String) {
        fun differs(ctx: Context, target: GuestImage): Boolean =
            image.brand != target.brand || image.model != target.model || image.api != target.api ||
            image.release != target.release || image.skin != target.skin ||
            fingerprint.isBlank() || fingerprint != VmArchiveStorage.fingerprint(VmPaths(ctx, target.id))
    }

    internal fun fingerprint(paths: VmPaths): String = runCatching {
        PropArea.parseProps(File(paths.root, "system/build.prop").readText())["ro.build.fingerprint"].orEmpty()
    }.getOrDefault("")

    fun readSettings(ctx: Context, uri: Uri): SettingsImport {
        val profile = (ctx.contentResolver.openInputStream(uri) ?: localizedError("Cannot open archive", R.string.err_cannot_open_archive)).use { VmArchive.profile(it) }
        require(profile.selection.config) { "Archive does not include settings" }
        val json = JSONObject(profile.json)
        require(json.has("settings")) { "Archive does not include settings" }
        return SettingsImport(GuestImage.fromJson(json), json.optString("aessvmRomFingerprint"))
    }

    /** [keepId]: the machine's id inside the archive is reused when no machine has it, so its SD card folder ("name (id)") is found again. */
    fun restore(ctx: Context, uri: Uri, keepId: Boolean = false, progress: (String) -> Unit): GuestImage {
        VmStorageLease(ctx.filesDir).use { lease ->
            lease.acquire()
            GuestStorageWriters.requireIdle(ctx)
            val wanted = if (!keepId) null else runCatching {
                (ctx.contentResolver.openInputStream(uri) ?: return@runCatching null).use { JSONObject(VmArchive.profile(it).json).optString("id") }
            }.getOrNull()?.takeIf { it.matches(Regex("[a-z0-9]{6}")) && !File(ImageStore.imagesDir(ctx), it).exists() }
            val id = wanted ?: ImageStore.newId(ctx)
            val paths = VmPaths(ctx, id)
            check(paths.dir.mkdir())
            try {
                val rows = StringBuilder()
                val json = (ctx.contentResolver.openInputStream(uri) ?: localizedError("Cannot open VM archive", R.string.err_cannot_open_vm_archive)).use { input ->
                    VmArchive.restore(input, paths.dir, { file, mode -> Os.chmod(file.path, mode and 0xfff) }, { file, uid, gid ->
                        val st = Os.lstat(file.path)
                        rows.append(String.format(Locale.ROOT, "%016x %016x %08x %08x\n", st.st_dev, st.st_ino, uid, gid))
                    }, progress)
                }
                paths.owners.writeText(rows.toString())
                val img = GuestImage.fromJson(JSONObject(json)).copy(id = id, baseId = "",
                    createdAt = System.currentTimeMillis(), lastBootMs = 0, bootCount = 0,
                    sizeBytes = ImageStore.du(paths.dir))
                ImageStore.save(ctx, img)
                return img
            } catch (t: Throwable) { ImageStore.delete(ctx, id); throw t }
        }
    }

    /**
     * Added for OneAEmu, 2026-12-18: puts the data partition and the settings of a backup without the system onto [target],
     * a machine imported from the same firmware. The machine's own /data and /cache are erased first (see [VmDataReset]).
     */
    fun restoreData(ctx: Context, target: GuestImage, uri: Uri, progress: (String) -> Unit): GuestImage {
        VmStorageLease(ctx.filesDir).use { lease ->
            lease.acquire()
            GuestStorageWriters.requireIdle(ctx)
            val paths = VmPaths(ctx, target.id)
            val tmp = File(paths.dir, "restore.tmp")
            VmBackup.deleteTree(tmp)
            check(tmp.mkdir())
            try {
                val rows = StringBuilder()
                val json = (ctx.contentResolver.openInputStream(uri) ?: localizedError("Cannot open VM archive", R.string.err_cannot_open_vm_archive)).use { input ->
                    VmArchive.restore(input, tmp, { file, mode -> Os.chmod(file.path, mode and 0xfff) }, { file, uid, gid ->
                        val st = Os.lstat(file.path)
                        rows.append(String.format(Locale.ROOT, "%016x %016x %08x %08x\n", st.st_dev, st.st_ino, uid, gid))
                    }, progress, requireSystem = false)
                }
                val profile = JSONObject(json)
                val data = File(tmp, "root/data")
                require(data.isDirectory) { "Archive does not include data" }
                val fp = profile.optString("aessvmRomFingerprint")
                require(fp.isNotBlank() && fp == fingerprint(paths)) { "The backup was made from another firmware" }
                VmDataReset.reset(ImageStore.imagesDir(ctx), target.id) { file ->
                    val st = Os.lstat(file.path)
                    String.format(Locale.ROOT, "%016x %016x", st.st_dev, st.st_ino)
                }
                // a rename keeps every inode, so the rows read above stay right
                java.nio.file.Files.move(data.toPath(), File(paths.root, "data").toPath())
                File(paths.root, "cache").let { if (!it.exists()) { it.mkdir(); Os.chmod(it.path, "771".toInt(8)) } }
                paths.owners.appendText(rows.toString())
                val saved = GuestImage.fromJson(profile)
                val img = target.copy(name = saved.name, settings = if (profile.has("settings")) saved.settings else target.settings,
                    lastBootMs = saved.lastBootMs, bootCount = saved.bootCount, oneTimeNote = "",
                    sizeBytes = 0)
                val done = img.copy(sizeBytes = ImageStore.du(paths.dir) - ImageStore.du(tmp))
                ImageStore.save(ctx, done)
                return done
            } finally { VmBackup.deleteTree(tmp) }
        }
    }
}
