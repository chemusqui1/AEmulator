/* Added for OneAEmu, 2026-12-18: runs a backup or a restore of the machines with the screen off or the app closed. GPL-3.0; see LICENSE and NOTICE.md. */
package app.aemu.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import app.aemu.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.concurrent.thread

/** One job at a time; its state is in [state] for the settings screen and in a notification for everyone else. */
class VmBackupService : Service() {
    sealed class State {
        object Idle : State()
        data class Running(val restore: Boolean, val index: Int, val total: Int, val name: String) : State()
        data class Finished(val restore: Boolean, val done: Int, val failed: List<Pair<String, String>>, val folder: String) : State()
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        if (i?.action == CANCEL) { cancel = true; return START_NOT_STICKY }
        goForeground(note(this, getString(R.string.bk_working), null, 0, 0))
        val job = pending
        pending = null
        if (job == null || _state.value is State.Running) { if (_state.value !is State.Running) stopSelf(); return START_NOT_STICKY }
        cancel = false
        _state.value = State.Running(job.restore, 0, job.count, "")
        thread(name = "vm-backup") {
            val ctx = applicationContext
            val progress = { index: Int, total: Int, name: String ->
                _state.value = State.Running(job.restore, index, total, name)
                nm(ctx).notify(ID, note(ctx, ctx.getString(if (job.restore) R.string.bk_restoring else R.string.bk_saving, name),
                    ctx.getString(R.string.bk_count, index + 1, total), index, total))
            }
            val result = runCatching { job.run(ctx, progress) { cancel } }.getOrElse {
                VmBackup.Result(emptyList(), listOf("" to (it.userMessageOrNull(ctx) ?: it.message ?: it.javaClass.simpleName)), "")
            }
            _state.value = State.Finished(job.restore, result.done.size, result.failed, result.folder)
            val title = ctx.getString(when {
                cancel -> R.string.bk_cancelled
                job.restore -> if (result.failed.isEmpty()) R.string.bk_restore_done else R.string.bk_restore_partial
                else -> if (result.failed.isEmpty()) R.string.bk_backup_done else R.string.bk_backup_partial
            })
            stopForeground(STOP_FOREGROUND_REMOVE)
            nm(ctx).notify(ID_DONE, Notification.Builder(ctx, CH_DONE).setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(title).setContentText(ctx.getString(R.string.bk_done_count, result.done.size, result.failed.size))
                .setContentIntent(openSettings(ctx)).setAutoCancel(true).build())
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun goForeground(n: Notification) {
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(ID, n)
    }

    private class Job(val restore: Boolean, val count: Int,
                      val run: (Context, (Int, Int, String) -> Unit, () -> Boolean) -> VmBackup.Result)

    companion object {
        private const val CH = "backup"
        private const val CH_DONE = "backup_done"
        private const val ID = 7301
        private const val ID_DONE = 7302
        private const val CANCEL = "app.aemu.BACKUP_CANCEL"
        private val _state = MutableStateFlow<State>(State.Idle)
        val state: StateFlow<State> = _state
        @Volatile private var pending: Job? = null
        @Volatile private var cancel = false

        val running get() = _state.value is State.Running

        fun backup(ctx: Context, tree: Uri, ids: List<String>, withSystem: Boolean) =
            start(ctx, Job(false, ids.size) { c, p, x -> VmBackup.backup(c, tree, ids, withSystem, p, x) })

        internal fun restore(ctx: Context, entries: List<VmBackup.Entry>, app: Uri?) =
            start(ctx, Job(true, entries.size) { c, p, x -> VmBackup.restore(c, entries, app, p, x) })

        fun cancel(ctx: Context) { cancel = true }

        private fun start(ctx: Context, job: Job) {
            if (running) return
            pending = job
            ctx.startForegroundService(Intent(ctx, VmBackupService::class.java))
        }

        private fun nm(ctx: Context): NotificationManager = ctx.getSystemService(NotificationManager::class.java).also { nm ->
            runCatching {
                nm.createNotificationChannel(NotificationChannel(CH, ctx.getString(R.string.bk_channel), NotificationManager.IMPORTANCE_LOW))
                nm.createNotificationChannel(NotificationChannel(CH_DONE, ctx.getString(R.string.bk_channel_done), NotificationManager.IMPORTANCE_DEFAULT))
            }
        }

        private fun openSettings(ctx: Context): PendingIntent = PendingIntent.getActivity(ctx, 7301,
            Intent(ctx, app.aemu.ui.AppSettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        private fun note(ctx: Context, title: String, text: String?, index: Int, total: Int): Notification {
            nm(ctx)
            val stop = PendingIntent.getService(ctx, 7302, Intent(ctx, VmBackupService::class.java).setAction(CANCEL),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            return Notification.Builder(ctx, CH).setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle(title).setContentText(text).setOngoing(true)
                .setProgress(total, index, total == 0).setContentIntent(openSettings(ctx))
                .addAction(Notification.Action.Builder(null, ctx.getString(R.string.cancel), stop).build())
                .build()
        }
    }
}
