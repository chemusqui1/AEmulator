package app.aemu.update
// Modified for OneAEmu, 2026-12-13: package app.aemu.one; Plus APKs no longer match.

import org.junit.Assert.*
import org.junit.Test

class UpdateAssetPolicyTest {
    private val plus = "OneAEmu-0.0.0.3.21-app.aemu.one.apk"

    @Test fun choosesPlusApkRegardlessOfAssetOrder() {
        assertEquals(plus, listOf(plus, "notes.txt").firstOrNull { UpdateAssetPolicy.matches(it, "app.aemu.one") })
        assertEquals(plus, listOf("notes.txt", plus).firstOrNull { UpdateAssetPolicy.matches(it, "app.aemu.one") })
    }
    @Test fun neverMatchesOldSunsetOrCloneApks() {
        assertFalse(UpdateAssetPolicy.matches("AEmulator-Sunset-0.0.0.3-sunset.30-app.aemu.apk", "app.aemu.one"))
        assertFalse(UpdateAssetPolicy.matches("AEmulator-Sunset-0.0.0.3-sunset.30-app.aemu.clone.apk", "app.aemu.one"))
    }
    @Test fun otherPackagesNeverMatch() {
        assertFalse(UpdateAssetPolicy.matches("AEmulator-Plus-0.0.0.3.21-app.aemu.plus.apk", "app.aemu.one"))
        assertFalse(UpdateAssetPolicy.matches(plus, "app.aemu.plus"))
        assertFalse(UpdateAssetPolicy.matches(plus, "app.aemu"))
        assertFalse(UpdateAssetPolicy.matches(plus, "app.aemu.clone"))
        assertFalse(UpdateAssetPolicy.matches(plus, "other.app"))
    }
    @Test fun matchingIsCaseInsensitiveButRequiresExactPackageSuffix() {
        assertTrue(UpdateAssetPolicy.matches(plus.uppercase(), "app.aemu.one"))
        assertFalse(UpdateAssetPolicy.matches("$plus.zip", "app.aemu.one"))
        assertFalse(UpdateAssetPolicy.matches("$plus.asc", "app.aemu.one"))
        assertFalse(UpdateAssetPolicy.matches("prefix-app.aemu.one.fake.apk", "app.aemu.one"))
    }
    @Test fun matchesCorrectAbiAsset() {
        val x86 = "OneAEmu-x86_64-app.aemu.one.apk"
        assertTrue(UpdateAssetPolicy.matchesForAbi(plus, "app.aemu.one", "arm64-v8a"))
        assertFalse(UpdateAssetPolicy.matchesForAbi(x86, "app.aemu.one", "arm64-v8a"))
        assertTrue(UpdateAssetPolicy.matchesForAbi(x86, "app.aemu.one", "x86_64"))
        assertFalse(UpdateAssetPolicy.matchesForAbi(plus, "app.aemu.one", "x86_64"))
    }
}
