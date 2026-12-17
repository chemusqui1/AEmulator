/* Added for OneAEmu on 2026-12-16: the One UI "About" page (version, updates, author, credits, licenses).
 * GPL-3.0; see NOTICE.md. */
package app.aemu.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.lifecycleScope
import app.aemu.AppPrefs
import app.aemu.BuildConfig
import app.aemu.R
import app.aemu.core.userMessageOrNull
import app.aemu.update.AppUpdateManager
import app.aemu.update.ReleaseInfo
import app.aemu.update.UpdateState
import dev.oneuiproject.oneui.layout.AppInfoLayout
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Samsung's "About" page (oneui-design AppInfoLayout): name, version, the update check with its Update / Retry
 * button, the author, and buttons for the source code, the credits of the projects OneAEmu comes from and the
 * licenses. The download itself shows the same progress dialog as before, on a Compose layer above.
 */
class AboutActivity : AppCompatActivity() {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppPrefs.wrap(base))

    private lateinit var info: AppInfoLayout
    private var updateState by mutableStateOf<UpdateState>(UpdateState.Idle)
    private var latest: ReleaseInfo? = null
    private var downloadJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_about)
        info = findViewById(R.id.app_info_layout)
        info.addOptionalText(getString(R.string.about_by, "chemusqui1"))
        info.addOptionalText(getString(R.string.as_about))
        info.setMainButtonClickListener {
            val rel = latest
            if (info.updateStatus == AppInfoLayout.Status.UpdateAvailable && rel != null) startDownload(rel) else check()
        }
        findViewById<android.view.View>(R.id.about_github).setOnClickListener { open(Links.GITHUB) }
        findViewById<android.view.View>(R.id.about_credits).setOnClickListener { showCredits() }
        findViewById<android.view.View>(R.id.about_licenses).setOnClickListener { showLegal(this) }
        findViewById<ComposeView>(R.id.compose_layer).setContent {
            CompositionLocalProvider(LocalSeslHost provides true) {
                AemuTheme {
                    UpdateDialog(
                        state = updateState,
                        onDismiss = { updateState = UpdateState.Idle },
                        onStartDownload = ::startDownload,
                        onCancelDownload = { downloadJob?.cancel(); updateState = UpdateState.Idle },
                        onInstall = { file -> AppUpdateManager.installApk(this, file) },
                        onOpenUrl = ::open,
                    )
                }
            }
        }
        check()
    }

    private fun open(url: String) { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }

    private fun check() {
        info.updateStatus = AppInfoLayout.Status.Loading
        lifecycleScope.launch {
            AppUpdateManager.checkLatestRelease().fold(
                onSuccess = { rel ->
                    latest = rel
                    info.updateStatus = if (rel != null && AppUpdateManager.isNewerVersion(rel.versionName, BuildConfig.VERSION_NAME))
                        AppInfoLayout.Status.UpdateAvailable else AppInfoLayout.Status.NoUpdate
                },
                onFailure = { err ->
                    info.updateStatus = AppInfoLayout.Status.Failed(err.userMessageOrNull(this@AboutActivity) ?: getString(R.string.update_network_error))
                },
            )
        }
    }

    private fun startDownload(rel: ReleaseInfo) {
        updateState = UpdateState.Downloading(rel, 0f, 0L, rel.sizeBytes)
        downloadJob = lifecycleScope.launch {
            try {
                val file = AppUpdateManager.downloadApk(this@AboutActivity, rel) { progress, downloaded, total ->
                    updateState = UpdateState.Downloading(rel, progress, downloaded, total)
                }
                updateState = UpdateState.ReadyToInstall(rel, file)
                info.updateStatus = AppInfoLayout.Status.UpdateDownloaded
                AppUpdateManager.installApk(this@AboutActivity, file)
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    updateState = UpdateState.Error(e.userMessageOrNull(this@AboutActivity) ?: getString(R.string.update_download_failed_generic))
                }
            }
        }
    }

    /** The projects OneAEmu comes from, each opening its page. */
    private fun showCredits() {
        val rows = listOf(
            getString(R.string.as_upstream_row, "AEmulator Plus") + "\nsomerandomusernam2" to Links.PLUS,
            getString(R.string.as_upstream_row, "AEmulator Sunset") + "\ndrel4" to Links.SUNSET,
            getString(R.string.as_ported_row, "AEmulator X") + "\nafonsocarolas" to Links.AEMULATOR_X,
            getString(R.string.as_ported_row, "RedMagicEMU") + "\npoohpiggy" to Links.REDMAGIC_EMU,
            getString(R.string.as_ported_row, "AEmulator CE") + "\nylh440104" to Links.AEMULATOR_CE,
            getString(R.string.as_original_row, "AEmulator") + "\nuxazu" to Links.UPSTREAM,
            getString(R.string.as_orig) + "\nt.me/istratiit_ech" to Links.ORIGINAL,
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.about_credits)
            .setItems(rows.map { it.first }.toTypedArray()) { _, i -> open(rows[i].second) }
            .setPositiveButton(R.string.close, null)
            .show()
    }

    companion object {
        /** The license and modification notices shipped in the APK, in a SESL dialog. */
        fun showLegal(ctx: Context) {
            val notices = listOf("NOTICE.md", "license-audit.md", "LICENSE").joinToString("\n\n") { file ->
                ctx.assets.open("legal/$file").bufferedReader().use { it.readText() }
            }
            val text = android.widget.TextView(ctx).apply {
                this.text = notices
                setTextIsSelectable(true)
                textSize = 12f
                val pad = (20 * resources.displayMetrics.density).toInt()
                setPadding(pad, pad / 2, pad, pad / 2)
            }
            AlertDialog.Builder(ctx)
                .setTitle(R.string.as_license_notices)
                .setView(android.widget.ScrollView(ctx).apply { addView(text) })
                .setPositiveButton(R.string.close, null)
                .show()
        }
    }
}
