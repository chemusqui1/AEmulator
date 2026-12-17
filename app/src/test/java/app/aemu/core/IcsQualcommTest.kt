package app.aemu.core

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Galaxy Trend GT-S7560 (4.0.4, msm7627a): CAF telephony classes and Samsung's self-exiting samsungani. */
class IcsQualcommTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun tree(framework: String?, samsungani: String?): File {
        val root = tmp.newFolder()
        File(root, "system/framework").mkdirs(); File(root, "system/bin").mkdirs()
        framework?.let { File(root, "system/framework/framework.odex").writeBytes(("dey\n036\u0000" + it).toByteArray(Charsets.ISO_8859_1)) }
        samsungani?.let { File(root, "system/bin/samsungani").writeBytes(("\u007fELF" + it).toByteArray(Charsets.ISO_8859_1)) }
        return root
    }

    @Test fun cafTelephonyIsFoundByItsUiccManager() {
        assertTrue(RilFramework.hasCafUicc(tree("x\u0000Lcom/android/internal/telephony/UiccManager;\u0000y", null)))
        assertFalse(RilFramework.hasCafUicc(tree("x\u0000Lcom/android/internal/telephony/IccCard;\u0000y", null)))
        assertFalse(RilFramework.hasCafUicc(tree(null, null)))
    }

    @Test fun samsunganiThatWatchesSfBootCompleteQuitsOnItsOwn() {
        assertTrue(BootMediaServices.quitsOnItsOwn(tree(null, "\u0000dev.sfbootcomplete\u0000boot.sfbootcomplete\u0000"), "samsungani"))
        assertFalse(BootMediaServices.quitsOnItsOwn(tree(null, "\u0000debug.sf.nobootanimation\u0000"), "samsungani"))
        assertFalse(BootMediaServices.quitsOnItsOwn(tree(null, "\u0000dev.sfbootcomplete\u0000"), "bootanim"))
        assertFalse(BootMediaServices.quitsOnItsOwn(tree(null, null), "samsungani"))
    }
}
