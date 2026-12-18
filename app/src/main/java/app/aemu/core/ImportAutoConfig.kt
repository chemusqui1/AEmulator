package app.aemu.core

import java.io.File

/**
 * Added for OneAEmu (2026-12-18): the settings a newly imported firmware starts with, taken from the firmware itself so that
 * it boots set up like the phone it was made for (App settings > Import > "Set up from the firmware", on by default):
 *
 *  - screen: the model's own size, from ro.sf.lcd_density (the phones of the 4.x - 7.x era came in a handful of size and
 *    density pairs), at most 1080x1920: a 1440x2560 panel (640 dpi) gets 1080x1920 at 480 dpi.
 *  - Wi-Fi, Bluetooth, GPS and NFC: switched on when the firmware declares the hardware (a <feature> in
 *    system/etc/permissions); the engine still leaves off what it cannot emulate for that release.
 *  - SIM: the first carrier of the CSC's customer.xml (<NetworkInfo>: MCCMNC + NetworkName), the second one for slot 2,
 *    when the CSC is of the phone's own country; else the phone's own carrier (the guest takes its time zone from the SIM).
 *  - mobile network: 4G (LTE) when the firmware's default network mode includes LTE (ro.telephony.default_network 8 and
 *    up) or its product name says LTE, else 3G (HSPA+); baseband version: the firmware's own build (ro.build.PDA on Samsung), as Settings > About shows it.
 *
 *  - language and time zone: the phone's own (persist.sys.language / country / timezone, and persist.sys.locale from 7.0),
 *    see [presetLocale].
 *
 * Only new imports get this; an image already in the library keeps its settings.
 */
object ImportAutoConfig {
    /** Highest screen given by default: 1080p. */
    const val MAX_WIDTH = 1080
    const val MAX_HEIGHT = 1920

    class Screen(val width: Int, val height: Int, val density: Int)

    /** Portrait panel of a phone by its density, as the makers shipped them (16:9, the 240 dpi ones 5:3). */
    private val BY_DENSITY = mapOf(
        120 to (240 to 320),
        160 to (320 to 480),
        240 to (480 to 800),
        320 to (720 to 1280),
        400 to (1080 to 1920),
        420 to (1080 to 1920),
        480 to (1080 to 1920),
        560 to (1440 to 2560),
        640 to (1440 to 2560),
    )

    /**
     * The model's own screen for [density] (ro.sf.lcd_density), capped at [MAX_WIDTH] x [MAX_HEIGHT] with the density scaled
     * along; null for a density not in the table or a tablet ([characteristics] = ro.build.characteristics), whose size the
     * density does not tell.
     */
    fun nativeScreen(density: Int?, characteristics: String?): Screen? {
        if (density == null || characteristics?.contains("tablet", true) == true) return null
        val (w, h) = BY_DENSITY[density] ?: return null
        if (w <= MAX_WIDTH && h <= MAX_HEIGHT) return Screen(w, h, density)
        val f = minOf(MAX_WIDTH.toDouble() / w, MAX_HEIGHT.toDouble() / h)
        return Screen((w * f).toInt() and -2, (h * f).toInt() and -2, (density * f).toInt())
    }

    const val WIFI = "android.hardware.wifi"
    const val BLUETOOTH = "android.hardware.bluetooth"
    const val BLUETOOTH_LE = "android.hardware.bluetooth_le"
    const val GPS = "android.hardware.location.gps"
    const val NFC = "android.hardware.nfc"

    private val COMMENT = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
    private val FEATURE = Regex("<feature\\s+name\\s*=\\s*\"([^\"]+)\"")

    /** The hardware features [xml] (a permissions file) declares; commented-out ones do not count. */
    fun featuresIn(xml: String): Set<String> = FEATURE.findAll(COMMENT.replace(xml, "")).map { it.groupValues[1] }.toSet()

    /** Every feature the firmware under [root] declares (system/etc/permissions, vendor/etc/permissions); the app's own aemu-* files are left out. */
    fun features(root: File): Set<String> {
        val out = HashSet<String>()
        for (dir in listOf("system/etc/permissions", "vendor/etc/permissions", "system/vendor/etc/permissions")) {
            File(root, dir).listFiles()?.filter { it.isFile && it.name.endsWith(".xml") && !it.name.startsWith("aemu-") }?.forEach { f ->
                runCatching { out += featuresIn(f.readText()) }
            }
        }
        return out
    }

    private val NETWORK = Regex("<NetworkInfo>(.*?)</NetworkInfo>", RegexOption.DOT_MATCHES_ALL)
    private fun tag(block: String, name: String) = Regex("<$name>\\s*([^<]*?)\\s*</$name>").find(block)?.groupValues?.get(1)

    /** The carriers a customer.xml lists, in its order, one per MCC-MNC (the first name given to it wins). */
    fun carriers(customerXml: String): List<SimCard> {
        val seen = HashSet<String>()
        val out = ArrayList<SimCard>()
        for (m in NETWORK.findAll(customerXml)) {
            val block = m.groupValues[1]
            val code = tag(block, "MCCMNC")?.filter { it.isDigit() } ?: continue
            if (code.length !in 5..6 || !seen.add(code)) continue
            val name = (tag(block, "NetworkName") ?: tag(block, "SPName")).orEmpty()
            out += SimCard(present = true, operator = SimCard.cleanOperator(name), mcc = code.take(3), mnc = code.drop(3))
        }
        return out
    }

    /** The country (ISO code) of the CSC installed under [root], from others.xml or customer.xml; null without one. */
    fun cscCountry(root: File): String? = listOf("others.xml", "customer.xml").firstNotNullOfOrNull { f ->
        runCatching { Regex("<CountryISO>\\s*([A-Za-z]{2})\\s*<").find(File(root, "system/csc/$f").readText())?.groupValues?.get(1) }.getOrNull()
    }

    /** The carriers of the CSC installed under [root] (system/csc/customer.xml); empty without one. */
    fun carriers(root: File): List<SimCard> =
        runCatching { carriers(File(root, "system/csc/customer.xml").readText()) }.getOrDefault(emptyList())

    /**
     * [s] set up from the firmware under [root]: screen ([density] = ro.sf.lcd_density, [characteristics]; only when the
     * size fits under the phone's own [hostHeight] with [DefaultResolution.MARGIN] to spare), radios, and SIMs.
     */
    fun apply(s: VmSettings, root: File, density: Int?, characteristics: String?, hostHeight: Int,
              props: Map<String, String> = emptyMap(), api: Int = 0, hostCountry: String? = null,
              hostSim: SimCard? = null): VmSettings {
        var out = s
        if (out.radio && api >= 14 && out.cdma != true) {
            // (Samsung's LTE models of 4.x set no default network mode, but say LTE in their product name: jfltexx, kltexx)
            val lte = (props["ro.telephony.default_network"]?.trim()?.toIntOrNull() ?: -1) >= 8 ||
                listOf("ro.product.name", "ro.product.device").any { props[it]?.contains("lte", true) == true }
            out = out.copy(networkType = if (lte) NetworkType.LTE else NetworkType.HSPAP)
        }
        props["ro.build.PDA"]?.trim()?.takeIf { it.isNotEmpty() && out.baseband.isBlank() }?.let {
            out = out.copy(baseband = VmSettings.cleanBaseband(it))
        }
        nativeScreen(density, characteristics)?.takeIf { it.height <= hostHeight - DefaultResolution.MARGIN }?.let {
            out = out.copy(width = it.width, height = it.height, density = it.density)
        }
        val f = features(root)
        out = out.copy(
            wifi = out.wifi || WIFI in f,
            bluetoothEmulated = out.bluetoothEmulated || BLUETOOTH in f || BLUETOOTH_LE in f,
            gps = out.gps || GPS in f,
            nfc = out.nfc || NFC in f,
        )
        // the CSC's carriers only when the CSC is of the phone's own country: a SIM of another country (MCC) makes the guest
        // set that country's time zone (Galaxy S4 KSA with STC: Saudi time). Else the phone's own carrier [hostSim], as a phone
        // bought abroad with a local SIM (a blank SIM is no help: it takes the first operator of the APN list, a Greek one, and
        // the guest went to Athens time).
        val csc = carriers(root)
        val sameCountry = hostCountry == null || cscCountry(root)?.equals(hostCountry, true) == true
        val sims = when {
            sameCountry || hostSim == null -> csc
            else -> listOf(hostSim) + csc.filter { it.mcc == hostSim.mcc && it.mnc != hostSim.mnc }
        }
        if (sims.isNotEmpty()) {
            out = out.copy(sim = sims[0], sim2 = if (out.dualSim) (sims.getOrNull(1) ?: sims[0]) else out.sim2)
        }
        return out
    }

    /**
     * The guest starts in the phone's language: persist.sys.language / persist.sys.country (and persist.sys.locale, which 7.0+
     * reads) are written where [PropService] loads the saved persistent properties from, unless the guest already has them.
     * Without them a Samsung firmware with a CSC language list picks its own: the Galaxy Trend's OJV package (TUR) came up
     * in Armenian, the first language of the setup wizard's list.
     */
    fun presetLocale(root: File, api: Int, locale: java.util.Locale, timeZone: String? = java.util.TimeZone.getDefault().id) {
        val lang = locale.language.takeIf { it.length in 2..3 } ?: return
        val dir = File(root, "data/property")
        dir.mkdirs()
        fun put(name: String, value: String) {
            val f = File(dir, name)
            if (!f.exists()) f.writeText(value)
        }
        put("persist.sys.language", lang)
        if (locale.country.length == 2) put("persist.sys.country", locale.country)
        if (api >= 24) put("persist.sys.locale", locale.toLanguageTag())
        // The phone's zone: with no zone yet the guest takes the first operator of its APN list (Greek on many CSCs).
        if (timeZone != null && '/' in timeZone) put("persist.sys.timezone", timeZone)
    }

    /** The phone's own carrier as a guest SIM (MCC-MNC and name of its SIM, else of its network); null without one. */
    fun hostSim(ctx: android.content.Context): SimCard? = runCatching {
        val tm = ctx.getSystemService(android.telephony.TelephonyManager::class.java) ?: return null
        val (code, name) = listOf(tm.simOperator to tm.simOperatorName, tm.networkOperator to tm.networkOperatorName)
            .firstOrNull { it.first?.length in 5..6 && it.first.all { c -> c.isDigit() } } ?: return null
        SimCard(present = true, operator = SimCard.cleanOperator(name.orEmpty()), mcc = code.take(3), mnc = code.drop(3))
    }.getOrNull()
}
