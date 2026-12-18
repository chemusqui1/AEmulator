package app.aemu.core

import app.aemu.importer.CscPackage
import org.junit.Assert.*
import org.junit.Test

class ImportAutoConfigTest {
    @Test fun screenFollowsTheDensityUpTo1080p() {
        ImportAutoConfig.nativeScreen(240, "phone")!!.let { assertEquals(listOf(480, 800, 240), listOf(it.width, it.height, it.density)) }
        ImportAutoConfig.nativeScreen(320, null)!!.let { assertEquals(listOf(720, 1280, 320), listOf(it.width, it.height, it.density)) }
        ImportAutoConfig.nativeScreen(480, null)!!.let { assertEquals(listOf(1080, 1920, 480), listOf(it.width, it.height, it.density)) }
        // Galaxy S6: 1440x2560 at 640 dpi is capped at 1080p
        ImportAutoConfig.nativeScreen(640, null)!!.let { assertEquals(listOf(1080, 1920, 480), listOf(it.width, it.height, it.density)) }
        assertNull(ImportAutoConfig.nativeScreen(213, null))
        assertNull(ImportAutoConfig.nativeScreen(240, "tablet"))
        assertNull(ImportAutoConfig.nativeScreen(null, null))
    }

    @Test fun featuresIgnoreComments() {
        val xml = "<permissions>\n<!-- <feature name=\"android.hardware.nfc\" /> -->\n<feature name=\"android.hardware.wifi\" />\n" +
            "<feature name=\"android.hardware.location.gps\"/>\n</permissions>"
        assertEquals(setOf("android.hardware.wifi", "android.hardware.location.gps"), ImportAutoConfig.featuresIn(xml))
    }

    @Test fun carriersComeFromCustomerXmlOncePerCode() {
        val xml = """<CustomerData><GeneralInfo>
            <NetworkInfo><MCCMNC>21407</MCCMNC><NetworkName>movistar</NetworkName></NetworkInfo>
            <NetworkInfo><MCCMNC>21407</MCCMNC><NetworkName>other</NetworkName></NetworkInfo>
            <NetworkInfo><MCCMNC>21401</MCCMNC><NetworkName>vodafone ES</NetworkName></NetworkInfo>
            <NetworkInfo><MCCMNC>310260</MCCMNC><SPName>T-Mobile</SPName></NetworkInfo>
            </GeneralInfo></CustomerData>"""
        val c = ImportAutoConfig.carriers(xml)
        assertEquals(listOf("movistar" to "21407", "vodafone ES" to "21401", "T-Mobile" to "310260"), c.map { it.operator to it.mcc + it.mnc })
        assertEquals("07", c[0].mnc)
    }

    @Test fun salesCodesFromTheFileName() {
        assertEquals(listOf("PHE"), CscImport.salesCodesIn("SAMFW.COM_GT-I8190_PHE_I8190XXANA2_fac.zip"))
        assertEquals(listOf("TUR"), CscImport.salesCodesIn("TUR-S7560XXAMGA-20130723--www.SamSony.net--.zip"))
        assertEquals(emptyList<String>(), CscImport.salesCodesIn("CSC_OXX_I8190OXXANB1_1516115_REV00_user_low_ship.tar.md5"))
    }

    @Test fun multiCscIsCutToOneCode() {
        fun b(s: String) = s.toByteArray()
        val files = linkedMapOf(
            "system/csc/customer.xml" to b("cyo"), "system/csc/sales_code.dat" to b("CYO"),
            "system/csc/CYO/system/csc/customer.xml" to b("cyo"), "system/csc/CYO/system/csc/sales_code.dat" to b("CYO"),
            "system/csc/CYO/system/csc/others.xml" to b("<CountryISO>CY</CountryISO>"),
            "system/csc/PHE/system/csc/customer.xml" to b("phe"), "system/csc/PHE/system/csc/sales_code.dat" to b("PHE"),
            "system/csc/PHE/system/csc/others.xml" to b("<CountryISO>ES</CountryISO>"),
            "system/csc/common/system/csc/language.xml" to b("lang"),
        )
        fun code(r: Map<String, ByteArray>) = String(r["system/csc/sales_code.dat"]!!)
        assertEquals("PHE", code(CscPackage.pick(files, listOf("PHE"), null)))
        assertEquals("PHE", code(CscPackage.pick(files, emptyList(), "ES")))
        assertEquals("CYO", code(CscPackage.pick(files, listOf("XEF"), "FR")))
        val r = CscPackage.pick(files, listOf("PHE"), null)
        assertTrue(r.keys.none { it.contains("/PHE/") || it.contains("/CYO/") || it.contains("/common/") })
        assertEquals("lang", String(r["system/csc/language.xml"]!!))
        // asked: the suggested code comes first, the answer decides
        var seen: List<String> = emptyList()
        val asked = CscPackage.pick(files, listOf("PHE"), null) { labels -> seen = labels; 1 }
        assertEquals(listOf("PHE", "CYO"), seen)
        assertEquals("CYO", code(asked))
    }

    @Test
    fun localeAndZoneArePresetOnlyWhenAbsent() {
        val root = kotlin.io.path.createTempDirectory("acroot").toFile()
        try {
            val prop = java.io.File(root, "data/property").apply { mkdirs() }
            java.io.File(prop, "persist.sys.language").writeText("hy")
            ImportAutoConfig.presetLocale(root, 19, java.util.Locale("es", "ES"), "Europe/Madrid")
            assertEquals("hy", java.io.File(prop, "persist.sys.language").readText())
            assertEquals("ES", java.io.File(prop, "persist.sys.country").readText())
            assertEquals("Europe/Madrid", java.io.File(prop, "persist.sys.timezone").readText())
            assertFalse(java.io.File(prop, "persist.sys.locale").exists())
        } finally { root.deleteRecursively() }
    }

    @Test
    fun newMachineGetsItsOwnIdentity() {
        val s = VmSettings(sim = SimCard(present = true, operator = "Orange", mcc = "214", mnc = "03"),
            sim2 = SimCard(present = true, operator = "Kept", mcc = "214", mnc = "01", number = "600000000"))
        val out = ImportAutoConfig.identity(s, java.util.Random(7))
        assertEquals(15, out.imei.length)
        assertEquals(SimCards.luhn(out.imei.dropLast(1)), out.imei.last() - '0')
        assertTrue(out.serial.matches(Regex("[0-9a-f]{16}")))
        assertTrue(out.sim.number.matches(Regex("6[0-9]{8}")))
        assertEquals("600000000", out.sim2.number)
        // set fields stay
        val again = ImportAutoConfig.identity(out)
        assertEquals(out.imei, again.imei); assertEquals(out.serial, again.serial); assertEquals(out.sim.number, again.sim.number)
        assertNull(ImportAutoConfig.mobileNumber("999"))
        assertTrue(ImportAutoConfig.mobileNumber("310")!!.matches(Regex("[2-9][0-8][0-9][2-9][0-9]{6}")))
    }
}
