package app.aemu.update

/** Sunset modification, 2026-10-02: never cross-install distribution variants.
 * Modified for AEmulator Plus, 2026-10-04: single package, app.aemu.plus; no clone.
 * Modified for OneAEmu, 2026-12-13: package app.aemu.one. GPL-3.0; see NOTICE.md. */
object UpdateAssetPolicy {
    const val PACKAGE = "app.aemu.one"

    fun matches(name: String, applicationId: String): Boolean =
        applicationId == PACKAGE && name.endsWith("-$PACKAGE.apk", ignoreCase = true)

    fun matchesForAbi(name: String, applicationId: String, primaryAbi: String?): Boolean {
        if (!matches(name, applicationId)) return false
        val isX86Asset = name.contains("-x86_64-", ignoreCase = true)
        return if (primaryAbi == "x86_64") isX86Asset else !isX86Asset
    }
}
