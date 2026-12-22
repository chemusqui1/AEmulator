/* Added for OneAEmu on 2026-12-16: a machine's settings as a One UI (SESL) screen. GPL-3.0; see NOTICE.md. */
package app.aemu.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.lifecycleScope
import app.aemu.AppPrefs
import app.aemu.R
import app.aemu.core.GuestImage
import app.aemu.core.ImageStore
import app.aemu.core.VmSettings
import com.google.android.material.tabs.TabLayout
import dev.oneuiproject.oneui.layout.ToolbarLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The settings of one machine: SESL ToolbarLayout (title, the machine's name, back, Save) and SESL tabs over the same
 * Compose settings the library's sheet used to show ([SettingsSheet] with a [VmSettingsEmbed]). Save hands the result
 * to the library ([Pending]), which writes it the way it always did (LibraryModel.updateSettings).
 */
class VmSettingsActivity : AppCompatActivity() {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppPrefs.wrap(base))

    private val embed = VmSettingsEmbed()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(EXTRA_ID) ?: return finish()
        setContentView(R.layout.activity_vm_settings)
        val toolbar = findViewById<ToolbarLayout>(R.id.toolbar_layout)
        toolbar.setTitle(getString(R.string.settings))
        toolbar.showNavigationButtonAsBack = true
        toolbar.applyAdaptiveExpansion(this)

        val tabs = findViewById<TabLayout>(R.id.tabs)
        // no "All" tab here: one long page of every setting was hard to find anything in, each tab stays short
        val shown = SettingsCategory.entries.filter { it != SettingsCategory.ALL }
        shown.forEach { tabs.addTab(tabs.newTab().setText(it.titleRes)) }
        // the tabs scroll: fade the edges so a cut-off tab reads as "more this way" rather than a clipped label
        tabs.isHorizontalFadingEdgeEnabled = true
        tabs.setFadingEdgeLength((40 * resources.displayMetrics.density).toInt())
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) { embed.category = shown[tab.position] }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })
        lifecycleScope.launch { snapshotFlow { embed.canSave }.collect { invalidateOptionsMenu() } }

        lifecycleScope.launch {
            val img = withContext(Dispatchers.IO) { ImageStore.get(this@VmSettingsActivity, id) } ?: return@launch finish()
            toolbar.setSubtitle(img.name)
            findViewById<ComposeView>(R.id.settings_content).setContent {
                CompositionLocalProvider(LocalSeslHost provides true) {
                    AemuTheme {
                        SettingsSheet(img, onDismiss = ::finish, embed = embed, onSave = { s, name ->
                            Pending.put(img, s, name); finish()
                        })
                    }
                }
            }
        }
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
        menuInflater.inflate(R.menu.menu_vm_settings, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: android.view.Menu): Boolean {
        menu.findItem(R.id.menu_save)?.isEnabled = embed.canSave
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean =
        if (item.itemId == R.id.menu_save) { if (embed.canSave) embed.save(); true } else super.onOptionsItemSelected(item)

    /** A saved result on its way to the library (same process; the library picks it up when it resumes). */
    object Pending {
        private var value: Triple<GuestImage, VmSettings, String>? = null
        @Synchronized fun put(img: GuestImage, s: VmSettings, name: String) { value = Triple(img, s, name) }
        @Synchronized fun take(): Triple<GuestImage, VmSettings, String>? = value.also { value = null }
    }

    companion object {
        private const val EXTRA_ID = "image_id"
        fun start(ctx: Context, img: GuestImage) =
            ctx.startActivity(Intent(ctx, VmSettingsActivity::class.java).putExtra(EXTRA_ID, img.id))
    }
}
