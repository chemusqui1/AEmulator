/* Modified for AEmulator Sunset through 2026-10-03: host display options, fork links, catalog,
 * experimental unlock and local license/notices.
 * Modified for AEmulator Plus, 2026-10-12: VM screen themes (replace the navigation bar style; merged from Super Plus).
 * Modified for OneAEmu, 2026-12-16: rebuilt as a One UI (SESL) preference screen. GPL-3.0; see NOTICE.md. */
package app.aemu.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog as ComposeAlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.preference.DropDownPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceDataStore
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import app.aemu.AppPrefs
import app.aemu.BuildConfig
import app.aemu.R
import app.aemu.core.VmThemes
import app.aemu.core.userMessageOrNull
import app.aemu.update.AppUpdateManager
import app.aemu.update.ReleaseInfo
import app.aemu.update.UpdateState
import dev.oneuiproject.oneui.layout.ToolbarLayout
import dev.oneuiproject.oneui.preference.ColorPickerPreference
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Modified for AEmulator Sunset on 2026-09-30: fork links and attribution.
 * Modified for AEmulator Plus on 2026-10-04: Plus links; Sunset and original credited as upstream.
 * Modified for OneAEmu on 2026-12-13: OneAEmu repository link; Plus credited as upstream. */
object Links {
    const val GITHUB = "https://github.com/chemusqui1/AEmulator"
    const val AUTHOR = "https://github.com/somerandomusernam2"
    const val PLUS = "https://github.com/somerandomusernam2/AEmulator-Plus"
    const val SUNSET = "https://github.com/drel4/AEmulator-Sunset"
    const val UPSTREAM = "https://github.com/uxazu/AEmulator"
    const val ORIGINAL = "https://t.me/istratiit_ech"
}

/**
 * The app's settings: a SESL ToolbarLayout around a SESL preference list. The few pieces that are rich Compose
 * screens of their own (VM screen theme, navigation defaults, the update flow) open as Compose dialogs in a layer
 * above the list ([dialog], [updateState]).
 */
class AppSettingsActivity : AppCompatActivity() {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppPrefs.wrap(base))

    internal var dialog by mutableStateOf<(@Composable () -> Unit)?>(null)
    private var updateState by mutableStateOf<UpdateState>(UpdateState.Idle)
    private var downloadJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        findViewById<ToolbarLayout>(R.id.toolbar_layout).apply {
            setTitle(getString(R.string.settings))
            showNavigationButtonAsBack = true
        }
        findViewById<ComposeView>(R.id.compose_layer).setContent {
            androidx.compose.runtime.CompositionLocalProvider(LocalSeslHost provides true) { AemuTheme {
                dialog?.invoke()
                UpdateDialog(
                    state = updateState,
                    onDismiss = { updateState = UpdateState.Idle },
                    onStartDownload = ::startDownload,
                    onCancelDownload = { downloadJob?.cancel(); updateState = UpdateState.Idle },
                    onInstall = { file -> AppUpdateManager.installApk(this, file) },
                    onOpenUrl = ::open,
                )
            } }
        }
        if (savedInstanceState == null) supportFragmentManager.beginTransaction()
            .replace(R.id.settings_container, AppSettingsFragment()).commitNow()
    }

    internal fun open(url: String) { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }

    internal fun checkForUpdates() {
        updateState = UpdateState.Checking
        lifecycleScope.launch {
            AppUpdateManager.checkLatestRelease().fold(
                onSuccess = { rel ->
                    updateState = when {
                        rel == null -> UpdateState.UpToDate(BuildConfig.VERSION_NAME, "")
                        AppUpdateManager.isNewerVersion(rel.versionName, BuildConfig.VERSION_NAME) -> UpdateState.Available(rel)
                        else -> UpdateState.UpToDate(BuildConfig.VERSION_NAME, rel.tagName)
                    }
                },
                onFailure = { err ->
                    updateState = UpdateState.Error(err.userMessageOrNull(this@AppSettingsActivity) ?: getString(R.string.update_network_error))
                },
            )
        }
    }

    private fun startDownload(rel: ReleaseInfo) {
        updateState = UpdateState.Downloading(rel, 0f, 0L, rel.sizeBytes)
        downloadJob = lifecycleScope.launch {
            try {
                val file = AppUpdateManager.downloadApk(this@AppSettingsActivity, rel) { progress, downloaded, total ->
                    updateState = UpdateState.Downloading(rel, progress, downloaded, total)
                }
                updateState = UpdateState.ReadyToInstall(rel, file)
                AppUpdateManager.installApk(this@AppSettingsActivity, file)
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    updateState = UpdateState.Error(e.userMessageOrNull(this@AppSettingsActivity) ?: getString(R.string.update_download_failed_generic))
                }
            }
        }
    }
}

/** Every value on the settings screen lives in [AppPrefs] (and the VM defaults in its VmSettings), not in the preference keys. */
private class AppPrefsStore(private val ctx: Context, private val changed: (String) -> Unit) : PreferenceDataStore() {
    private fun host() = AppPrefs.hostUiOptions(ctx)
    private fun defs() = AppPrefs.defaults(ctx)

    override fun getBoolean(key: String, defValue: Boolean): Boolean = when (key) {
        "auto_updates" -> AppPrefs.autoCheckUpdates(ctx)
        "new_home" -> AppPrefs.newHome(ctx)
        "library_3d" -> AppPrefs.library3d(ctx)
        "builtin_browser" -> AppPrefs.builtinBrowser(ctx)
        "tablet_navbar_rotation" -> host().tabletNavbarRotation
        "cutout_barrier" -> host().cutoutBarrier
        "dynamic" -> AppPrefs.dynamicColor(ctx)
        "def_gpu" -> defs().gpu
        "def_vulkan" -> defs().vulkan
        "def_jit" -> defs().jit
        "def_proxy" -> defs().netProxy
        "def_nav" -> defs().showNavBar
        "def_awake" -> defs().keepScreenOn
        "def_led" -> defs().showLed
        else -> defValue
    }

    override fun putBoolean(key: String, value: Boolean) {
        when (key) {
            "auto_updates" -> AppPrefs.setAutoCheckUpdates(ctx, value)
            "new_home" -> AppPrefs.setNewHome(ctx, value)
            "library_3d" -> AppPrefs.setLibrary3d(ctx, value)
            "builtin_browser" -> AppPrefs.setBuiltinBrowser(ctx, value)
            "tablet_navbar_rotation" -> AppPrefs.setHostUiOptions(ctx, host().copy(tabletNavbarRotation = value))
            "cutout_barrier" -> AppPrefs.setHostUiOptions(ctx, host().copy(cutoutBarrier = value))
            "dynamic" -> AppPrefs.setDynamicColor(ctx, value)
            "def_gpu" -> AppPrefs.setDefaults(ctx, defs().copy(gpu = value))
            "def_vulkan" -> AppPrefs.setDefaults(ctx, defs().copy(vulkan = value))
            "def_jit" -> AppPrefs.setDefaults(ctx, defs().copy(jit = value))
            "def_proxy" -> AppPrefs.setDefaults(ctx, defs().copy(netProxy = value))
            "def_nav" -> AppPrefs.setDefaults(ctx, defs().copy(showNavBar = value))
            "def_awake" -> AppPrefs.setDefaults(ctx, defs().copy(keepScreenOn = value))
            "def_led" -> AppPrefs.setDefaults(ctx, defs().copy(showLed = value))
        }
        changed(key)
    }

    override fun getString(key: String, defValue: String?): String? = when (key) {
        "language" -> AppPrefs.language(ctx)
        "theme" -> AppPrefs.theme(ctx).toString()
        else -> defValue
    }

    override fun putString(key: String, value: String?) {
        when (key) {
            "language" -> AppPrefs.setLanguage(ctx, value ?: "")
            "theme" -> AppPrefs.setTheme(ctx, value?.toIntOrNull() ?: AppPrefs.THEME_SYSTEM)
        }
        changed(key)
    }

    override fun getInt(key: String, defValue: Int): Int = when (key) {
        "accent" -> AppPrefs.accentColor(ctx).takeIf { it != 0 } ?: DEFAULT_ACCENT
        else -> defValue
    }

    override fun putInt(key: String, value: Int) {
        if (key == "accent") AppPrefs.setAccentColor(ctx, value or 0xFF000000.toInt())
        changed(key)
    }

    companion object { const val DEFAULT_ACCENT = 0xFF387AFF.toInt() } // SESL's blue
}

class AppSettingsFragment : PreferenceFragmentCompat() {
    private val host get() = requireActivity() as AppSettingsActivity

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        preferenceManager.preferenceDataStore = AppPrefsStore(ctx) { key -> onChanged(key) }
        setPreferencesFromResource(R.xml.app_settings, rootKey)

        pref("about").summary = getString(R.string.as_version, BuildConfig.VERSION_NAME) + "\n" + getString(R.string.as_about)
        click("catalog") { startActivity(Intent(ctx, RomCatalogActivity::class.java)) }
        pref("check_updates").summary = getString(R.string.as_check_updates_sub, BuildConfig.VERSION_NAME)
        click("check_updates") { host.checkForUpdates() }

        pref("tablet_navbar_rotation").isVisible =
            app.aemu.core.HostDisplayPolicy.rotateWindow(resources.configuration.smallestScreenWidthDp)
        updateVmThemeSummary()
        click("vm_theme") { host.dialog = { ThemeSheet(onDismiss = { host.dialog = null; updateVmThemeSummary() }) } }

        findPreference<ListPreference>("language")!!.apply {
            entries = AppPrefs.LANGUAGES.map { (_, name) -> name.ifEmpty { getString(R.string.as_lang_system) } }.toTypedArray()
            entryValues = AppPrefs.LANGUAGES.map { it.first }.toTypedArray()
            value = AppPrefs.language(ctx)
            summaryProvider = Preference.SummaryProvider<ListPreference> { it.entry }
        }
        findPreference<DropDownPreference>("theme")!!.apply {
            entries = arrayOf(getString(R.string.as_theme_system), getString(R.string.as_theme_light), getString(R.string.as_theme_dark))
            entryValues = arrayOf("0", "1", "2")
            value = AppPrefs.theme(ctx).toString()
            summaryProvider = Preference.SummaryProvider<DropDownPreference> { it.entry }
        }
        updateAccent()
        click("accent_reset") { AppPrefs.setAccentColor(ctx, 0); onChanged("accent") }

        updateDefaults()
        click("def_navigation") { host.dialog = { NavigationDefaultsDialog(onDismiss = { host.dialog = null }) } }

        click("link_author") { host.open(Links.AUTHOR) }
        click("link_original") { host.open(Links.ORIGINAL) }
        click("link_github") { host.open(Links.GITHUB) }
        pref("link_plus").title = getString(R.string.as_upstream_row, "AEmulator Plus")
        click("link_plus") { host.open(Links.PLUS) }
        pref("link_sunset").title = getString(R.string.as_upstream_row, "AEmulator Sunset")
        click("link_sunset") { host.open(Links.SUNSET) }
        pref("link_upstream").title = getString(R.string.as_original_row, "AEmulator")
        click("link_upstream") { host.open(Links.UPSTREAM) }
        click("legal") { showLegal() }
    }

    private fun pref(key: String): Preference = findPreference(key)!!
    private fun click(key: String, action: () -> Unit) {
        pref(key).setOnPreferenceClickListener { action(); true }
    }

    private fun onChanged(key: String) {
        when (key) {
            // the language, the light / dark theme and the colors are applied by recreating the screen
            "theme" -> AppPrefs.applyNightMode(requireContext()) // recreates the AppCompat screens itself
            "language", "accent", "dynamic" -> requireActivity().recreate()
            "def_gpu" -> updateDefaults()
        }
    }

    private fun updateVmThemeSummary() {
        pref("vm_theme").summary = VmThemes.displayName(requireContext(), VmThemes.selected(requireContext()))
    }

    private fun updateAccent() {
        val accent = AppPrefs.accentColor(requireContext())
        findPreference<ColorPickerPreference>("accent")!!.summary =
            if (accent == 0) getString(R.string.as_accent_default_oneui) else "#%06X".format(accent and 0xFFFFFF)
        pref("accent_reset").isVisible = accent != 0
        pref("dynamic").isVisible = Build.VERSION.SDK_INT >= 31 && accent == 0
    }

    private fun updateDefaults() {
        pref("def_vulkan").isVisible = AppPrefs.defaults(requireContext()).gpu
    }

    private fun showLegal() {
        val ctx = requireContext()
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

/** The navigation defaults (button bar keys and order, trackball, input methods): the same block as in a VM's settings. */
@Composable
private fun NavigationDefaultsDialog(onDismiss: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var defaults by remember { mutableStateOf(AppPrefs.defaults(ctx)) }
    ComposeAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.nav_buttons)) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                NavigationSettings(defaults) { s -> defaults = s; AppPrefs.setDefaults(ctx, s) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}
