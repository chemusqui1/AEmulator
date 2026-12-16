package app.aemu

import android.app.Application
import app.aemu.core.Keeper

class AemuApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppPrefs.applyNightMode(this)
        Keeper.ensureChannel(this)
    }
}
