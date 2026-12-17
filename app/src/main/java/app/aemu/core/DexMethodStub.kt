/* OneAEmu addition, 2026-12-17. GPL-3.0. */
package app.aemu.core

/**
 * Makes one method of a Dalvik dex/odex return at once, by writing a short instruction sequence over the start of its
 * code. Same size, the rest of the code is left where it was (unreachable), the dex adler32 is kept valid when it was
 * valid, the SHA-1 is left alone (other odex files record it). Odex or plain dex; Dalvik (API 20 and below) only.
 *
 * Used for Samsung 4.4 system_server (Galaxy S5 G900F, KK), whose Wi-Fi code reads the framework's own WifiService:
 * system_server keeps the IWifiManager it got before the Wi-Fi stand-in took the "wifi" name back, and that service has
 * no supplicant behind it, so its WifiInfo has no BSSID. Two Samsung additions then call equals() on that null and kill
 * system_server (and zygote with it) on every boot once Wi-Fi is up:
 *  - Download booster: SmartBondingService.SmartBondingReceiver.onReceive (SmartBondingService.java:3397). It bonds
 *    Wi-Fi with mobile data, which the emulator does not have: its receiver returns at once ([SMART_BONDING]).
 *  - WifiWatchdogStateMachine.WatchdogEnabledState.processMessage (WifiWatchdogStateMachine.java:1150), on the supplicant
 *    COMPLETED state. The poor-link watchdog has nothing to watch on the emulated network: isWatchdogEnabled() answers
 *    false ([WIFI_WATCHDOG]), as with Settings.Global.WIFI_WATCHDOG_ON = 0.
 */
internal object DexMethodStub {
    const val PATCHED = 1
    const val ALREADY = 0
    const val ABSENT = -1

    class Stub(val cls: String, val name: String, val returns: String, val code: IntArray)

    val SMART_BONDING = Stub("Lcom/samsung/smartbonding/SmartBondingService\$SmartBondingReceiver;", "onReceive", "V", intArrayOf(0x000e))
    /** const/4 v0, 0; return v0 */
    val WIFI_WATCHDOG = Stub("Landroid/net/wifi/WifiWatchdogStateMachine;", "isWatchdogEnabled", "Z", intArrayOf(0x0012, 0x000f))

    fun apply(d: ByteArray, s: Stub): Int {
        val r = DexStringPatch.region(d) ?: return ABSENT
        val slice = d.copyOfRange(r.first, r.second)
        val code = DexTools.methodCode(DexTools.Dex(slice), s.name, s.cls, returns = s.returns)?.singleOrNull() ?: return ABSENT
        if (code + 16 + 2 * s.code.size > slice.size) return ABSENT
        if (DexTools.u4(slice, code + 12) < s.code.size || DexTools.u2(slice, code) < 1) return ABSENT // insns_size, registers_size
        val at = r.first + code + 16
        if (s.code.indices.all { DexTools.u2(d, at + 2 * it) == s.code[it] }) return ALREADY
        val valid = DexStringPatch.adler(d, r) == DexTools.u4(d, r.first + 8)
        for ((i, v) in s.code.withIndex()) { d[at + 2 * i] = v.toByte(); d[at + 2 * i + 1] = (v ushr 8).toByte() }
        if (valid) {
            val ck = DexStringPatch.adler(d, r)
            for (k in 0..3) d[r.first + 8 + k] = (ck ushr (8 * k)).toByte()
        }
        return PATCHED
    }
}
