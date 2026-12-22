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
import app.aemu.ui.sesl.AlertDialog as ComposeAlertDialog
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
 * Modified for OneAEmu on 2026-12-13: OneAEmu repository link; Plus credited as upstream.
 * Modified for OneAEmu on 2026-12-17: AEmulator X link (ported features); RedMagicEMU link (hardware video decoding). */
object Links {
    const val GITHUB = "https://github.com/chemusqui1/AEmulator"
    const val AUTHOR = "https://github.com/somerandomusernam2"
    const val PLUS = "https://github.com/somerandomusernam2/AEmulator-Plus"
    const val SUNSET = "https://github.com/drel4/AEmulator-Sunset"
    const val UPSTREAM = "https://github.com/uxazu/AEmulator"
    const val ORIGINAL = "https://t.me/istratiit_ech"
    /** Added for OneAEmu, 2026-12-17: picture-in-picture, the external display and controller vibration come from AEmulator X */
    const val AEMULATOR_X = "https://github.com/afonsocarolas/AEmulator-X"
    /** Added for OneAEmu, 2026-12-17: the host side of hardware video decoding comes from RedMagicEMU */
    const val REDMAGIC_EMU = "https://github.com/poohpiggy/RedMagicEMU"
    /** Added for OneAEmu, 2026-12-17: the data guards come from AEmulator CE */
    const val AEMULATOR_CE = "https://github.com/ylh440104/AEmulator-CE"
}

/**
 * The app's settings: a SESL ToolbarLayout around a SESL preference list. The few pieces that are rich Compose
 * screens of their own (VM screen theme, navigation defaults) open as Compose dialogs in a layer above the list
 * ([dialog]). Version, updates, author, credits and licenses are on the About page ([AboutActivity]).
 */
class AppSettingsActivity : AppCompatActivity() {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppPrefs.wrap(base))

    internal var dialog by mutableStateOf<(@Composable () -> Unit)?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        findViewById<ToolbarLayout>(R.id.toolbar_layout).apply {
            setTitle(getString(R.string.settings))
            showNavigationButtonAsBack = true
            applyAdaptiveExpansion(this@AppSettingsActivity)
        }
        findViewById<ComposeView>(R.id.compose_layer).setContent {
            androidx.compose.runtime.CompositionLocalProvider(LocalSeslHost provides true) { AemuTheme {
                dialog?.invoke()
            } }
        }
        if (savedInstanceState == null) supportFragmentManager.beginTransaction()
            .replace(R.id.settings_container, AppSettingsFragment()).commitNow()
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
        "pip" -> host().pictureInPicture
        "external_display" -> host().externalDisplay
        "pad_rumble" -> host().padRumble
        "cap_logs" -> app.aemu.core.LogCap.enabled(ctx)
        "perf_gpu_frames" -> app.aemu.core.Perf32.gpuFrames(ctx)
        "perf_fast_jit" -> app.aemu.core.Perf32.fastJit(ctx)
        "import_space_check" -> AppPrefs.importSpaceCheck(ctx)
        "import_auto_config" -> AppPrefs.importAutoConfig(ctx)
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
            "pip" -> AppPrefs.setHostUiOptions(ctx, host().copy(pictureInPicture = value))
            "external_display" -> AppPrefs.setHostUiOptions(ctx, host().copy(externalDisplay = value))
            "pad_rumble" -> AppPrefs.setHostUiOptions(ctx, host().copy(padRumble = value))
            "cap_logs" -> app.aemu.core.LogCap.setEnabled(ctx, value)
            "perf_gpu_frames" -> app.aemu.core.Perf32.setGpuFrames(ctx, value)
            "perf_fast_jit" -> app.aemu.core.Perf32.setFastJit(ctx, value)
            "import_space_check" -> AppPrefs.setImportSpaceCheck(ctx, value)
            "import_auto_config" -> AppPrefs.setImportAutoConfig(ctx, value)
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

    /** AEmulator Plus 0.0.0.3.22 (DefaultSplashSetting) as a One UI row: the picked picture is stored as the app's default splash */
    private val splashPicker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val ctx = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            if (storeSplash(ctx, uri, app.aemu.core.SplashScreens.appDefault(ctx))) updateSplashSummary()
            else android.widget.Toast.makeText(ctx, R.string.splash_bad_image, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** Added for OneAEmu, 2026-12-18: the folder a backup goes to, or is restored from (see [VmBackupUi]). */
    private var treeFor: ((Uri) -> Unit)? = null
    private val treePicker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { uri ->
        val next = treeFor
        treeFor = null
        if (uri == null || next == null) return@registerForActivityResult
        runCatching { requireContext().contentResolver.takePersistableUriPermission(uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        next(uri)
    }
    /** Opens at Documents/OneAEmu (made here when the app may write the phone's storage), so a tap on "Use this folder" is enough. */
    internal fun pickFolder(then: (Uri) -> Unit) {
        treeFor = then
        val start = runCatching {
            val dir = java.io.File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOCUMENTS), "OneAEmu")
            if (!dir.isDirectory) dir.mkdirs()
            if (dir.isDirectory) android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Documents/OneAEmu")
            else null
        }.getOrNull()
        treePicker.launch(start)
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        preferenceManager.preferenceDataStore = AppPrefsStore(ctx) { key -> onChanged(key) }
        setPreferencesFromResource(R.xml.app_settings, rootKey)

        click("catalog") { startActivity(Intent(ctx, RomCatalogActivity::class.java)) }
        pref("about").summary = getString(R.string.as_version, BuildConfig.VERSION_NAME)
        click("about") { startActivity(Intent(ctx, AboutActivity::class.java)) }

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

        VmBackupUi(this, pref("backup"), pref("restore")).bind()

        updateDefaults()
        click("def_navigation") { host.dialog = { NavigationDefaultsDialog(onDismiss = { host.dialog = null }) } }
        updateSplashSummary()
        click("def_splash") {
            androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle(R.string.splash_default_title)
                .setItems(arrayOf(getString(R.string.splash_none), getString(R.string.splash_choose))) { _, which ->
                    if (which == 0) { app.aemu.core.SplashScreens.appDefault(ctx).delete(); updateSplashSummary() }
                    else splashPicker.launch(arrayOf("image/*"))
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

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

    private fun updateSplashSummary() {
        pref("def_splash").summary = getString(
            if (app.aemu.core.SplashScreens.appDefault(requireContext()).isFile) R.string.splash_custom else R.string.splash_none)
    }

    private fun updateDefaults() {
        pref("def_vulkan").isVisible = AppPrefs.defaults(requireContext()).gpu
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
