/* Added for OneAEmu, 2026-12-18: the backup rows of the app settings. GPL-3.0; see LICENSE and NOTICE.md. */
package app.aemu.ui

import android.os.Environment
import android.os.StatFs
import android.text.format.Formatter
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.Preference
import app.aemu.R
import app.aemu.core.GuestImage
import app.aemu.core.ImageStore
import app.aemu.core.VmBackup
import app.aemu.core.VmBackupService
import app.aemu.core.VmBackupService.State
import app.aemu.core.VmStorageLease
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Back up machines": which machines, then whole or data only (with the sizes and the phone's free space), then the folder.
 * "Restore a backup": the folder, then what each file in it would do. The work runs in [VmBackupService].
 */
internal class VmBackupUi(private val f: AppSettingsFragment, private val backup: Preference, private val restore: Preference) {
    private val ctx get() = f.requireContext()
    private fun size(bytes: Long) = Formatter.formatShortFileSize(ctx, bytes)

    fun bind() {
        backup.setOnPreferenceClickListener { if (!askCancel()) startBackup(); true }
        restore.setOnPreferenceClickListener { if (!askCancel()) startRestore(); true }
        f.lifecycleScope.launch {
            f.repeatOnLifecycle(Lifecycle.State.STARTED) { VmBackupService.state.collect { show(it) } }
        }
    }

    private fun show(s: State) {
        backup.summary = ctx.getString(R.string.bk_backup_sub)
        restore.summary = ctx.getString(R.string.bk_restore_sub)
        when (s) {
            is State.Running -> (if (s.restore) restore else backup).summary =
                if (s.name.isEmpty()) ctx.getString(R.string.bk_working)
                else ctx.getString(R.string.bk_running_summary,
                    ctx.getString(if (s.restore) R.string.bk_restoring else R.string.bk_saving, s.name), s.index + 1, s.total)
            is State.Finished -> {
                var text = if (s.restore) ctx.resources.getQuantityString(R.plurals.bk_restore_result, s.done, s.done)
                    else ctx.resources.getQuantityString(R.plurals.bk_backup_result, s.done, s.done, s.folder)
                if (s.failed.isNotEmpty()) text += "\n" + ctx.getString(R.string.bk_failed_list,
                    s.failed.joinToString("\n") { (name, why) -> if (name.isEmpty()) why else "$name: $why" })
                (if (s.restore) restore else backup).summary = text
            }
            State.Idle -> {}
        }
    }

    /** While a job runs, a tap offers to stop it instead of starting another. */
    private fun askCancel(): Boolean {
        if (!VmBackupService.running) return false
        AlertDialog.Builder(ctx).setMessage(R.string.bk_cancel_q)
            .setPositiveButton(R.string.bk_stop) { _, _ -> VmBackupService.cancel(ctx) }
            .setNegativeButton(R.string.cancel, null).show()
        return true
    }

    /** Every machine must be off: the same lease export and restore take. */
    private suspend fun machinesOff(): Boolean = withContext(Dispatchers.IO) {
        runCatching { VmStorageLease(ctx.filesDir).use { it.acquire() } }.isSuccess
    }

    private fun startBackup() = f.lifecycleScope.launch {
        if (!machinesOff()) { Toast.makeText(ctx, R.string.bk_vms_running, Toast.LENGTH_LONG).show(); return@launch }
        backup.summary = ctx.getString(R.string.bk_working)
        // the saved sizes are from the import: a booted machine has grown since
        val images = withContext(Dispatchers.IO) { ImageStore.list(ctx).map { it to ImageStore.du(app.aemu.core.VmPaths(ctx, it.id).dir) } }
        backup.summary = ctx.getString(R.string.bk_backup_sub)
        if (images.isEmpty()) { Toast.makeText(ctx, R.string.bk_none, Toast.LENGTH_LONG).show(); return@launch }
        val checked = BooleanArray(images.size) { true }
        val labels = images.map { (img, bytes) -> "${img.name}\nAndroid ${img.release} · ${size(bytes)}" }.toTypedArray()
        AlertDialog.Builder(ctx).setTitle(R.string.bk_pick_machines)
            .setMultiChoiceItems(labels, checked) { _, i, on -> checked[i] = on }
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.bk_next) { _, _ ->
                val chosen = images.filterIndexed { i, _ -> checked[i] }.map { it.first }
                if (chosen.isNotEmpty()) chooseKind(chosen)
            }.show()
    }

    private fun chooseKind(chosen: List<GuestImage>) = f.lifecycleScope.launch {
        val (full, light) = withContext(Dispatchers.IO) {
            chosen.sumOf { VmBackup.estimate(ctx, it, true) } to chosen.sumOf { VmBackup.estimate(ctx, it, false) }
        }
        val free = runCatching { StatFs(Environment.getExternalStorageDirectory().path).availableBytes }.getOrDefault(0L)
        var withSystem = full < free
        val items = arrayOf<CharSequence>(
            ctx.getString(R.string.bk_kind_full, size(full)) + "\n" + ctx.getString(R.string.bk_kind_full_sub),
            ctx.getString(R.string.bk_kind_light, size(light)) + "\n" + ctx.getString(R.string.bk_kind_light_sub))
        AlertDialog.Builder(ctx).setTitle(ctx.getString(R.string.bk_kind) + "\n" + ctx.getString(R.string.bk_free, size(free)))
            .setSingleChoiceItems(items, if (withSystem) 0 else 1) { _, i -> withSystem = i == 0 }
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.bk_choose_folder) { _, _ ->
                f.pickFolder { tree -> VmBackupService.backup(ctx.applicationContext, tree, chosen.map { it.id }, withSystem) }
            }.show()
    }

    private fun startRestore() = f.lifecycleScope.launch {
        if (!machinesOff()) { Toast.makeText(ctx, R.string.bk_vms_running, Toast.LENGTH_LONG).show(); return@launch }
        f.pickFolder { tree -> f.lifecycleScope.launch {
            restore.summary = ctx.getString(R.string.bk_scanning)
            val scan = withContext(Dispatchers.IO) { runCatching { VmBackup.scan(ctx, tree) }.getOrNull() }
            restore.summary = ctx.getString(R.string.bk_restore_sub)
            if (scan == null || scan.entries.isEmpty()) { Toast.makeText(ctx, R.string.bk_found_none, Toast.LENGTH_LONG).show(); return@launch }
            chooseRestore(scan)
        } }
    }

    private fun chooseRestore(scan: VmBackup.Scan) {
        val doable = scan.entries.filter { it.action == VmBackup.Action.NEW || it.action == VmBackup.Action.DATA }
        val labels = ArrayList<CharSequence>()
        for (e in doable) labels += if (e.action == VmBackup.Action.NEW) ctx.getString(R.string.bk_item_new, e.name)
            else ctx.getString(R.string.bk_item_data, e.name, e.target!!.name)
        if (scan.app != null) labels += ctx.getString(R.string.bk_item_app)
        val checked = BooleanArray(labels.size) { true }
        val notes = scan.entries.mapNotNull { e -> when (e.action) {
            VmBackup.Action.PRESENT -> ctx.getString(R.string.bk_skipped_present, e.name)
            VmBackup.Action.NO_ROM -> ctx.getString(R.string.bk_skipped_rom, e.name,
                e.source.ifBlank { listOf(e.model, e.release).filter { it.isNotBlank() }.joinToString(" ") })
            VmBackup.Action.BAD -> ctx.getString(R.string.bk_skipped_bad, e.file)
            else -> null
        } }
        fun list() {
            AlertDialog.Builder(ctx).setTitle(R.string.bk_pick_restore)
                .setMultiChoiceItems(labels.toTypedArray(), checked) { _, i, on -> checked[i] = on }
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.bk_restore_go) { _, _ ->
                    val entries = doable.filterIndexed { i, _ -> checked[i] }
                    val app = scan.app?.takeIf { checked[labels.size - 1] }
                    if (entries.isNotEmpty() || app != null) VmBackupService.restore(ctx.applicationContext, entries, app)
                }.show()
        }
        // a dialog with a list has no room for a message: what is left out comes first, on its own
        if (notes.isEmpty()) { list(); return }
        val b = AlertDialog.Builder(ctx).setTitle(R.string.bk_pick_restore).setMessage(notes.joinToString("\n"))
            .setNegativeButton(R.string.cancel, null)
        if (labels.isNotEmpty()) b.setPositiveButton(R.string.bk_next) { _, _ -> list() }
        b.show()
    }
}
