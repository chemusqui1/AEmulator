package app.aemu.core

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.InputDevice
import java.io.DataInputStream
import java.io.File

/**
 * Guest patterns stay in VibratorService; each on/off reaches the host motor.
 * Modified for AEmulator X, 2026-10-19: and the rumble motors of connected game controllers, so a tablet without a
 * motor still feels the game.
 * Modified for OneAEmu, 2026-12-17: the controllers' motors follow the app setting "Controller vibration" ([padRumble]).
 */
class VibrationBridge(
    ctx: Context, paths: VmPaths, enabled: () -> Boolean, private val log: (String) -> Unit,
    private val padRumble: () -> Boolean = { true },
) {
    private val vibrator = ctx.getSystemService(Vibrator::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()

    /** The controllers' motors, looked up again every few seconds (controllers come and go, and every buzz asks for them). */
    private var pads: List<Vibrator> = emptyList()
    private var padsAt = Long.MIN_VALUE

    @Synchronized private fun padMotors(): List<Vibrator> {
        val now = SystemClock.uptimeMillis()
        if (padsAt != Long.MIN_VALUE && now - padsAt < PAD_LOOKUP_MS) return pads
        padsAt = now
        pads = if (!runCatching(padRumble).getOrDefault(true)) emptyList() else runCatching {
            InputDevice.getDeviceIds().toList().mapNotNull { InputDevice.getDevice(it) }
                .filter { d -> HostGamepad.isController(d.sources) }
                .mapNotNull { d -> if (Build.VERSION.SDK_INT >= 31) d.vibratorManager.defaultVibrator else @Suppress("DEPRECATION") d.vibrator }
                .filter { it.hasVibrator() }
        }.getOrDefault(emptyList())
        return pads
    }

    /** The phone's own motor and every connected controller's. */
    private fun motors(): List<Vibrator> = listOfNotNull(vibrator?.takeIf { it.hasVibrator() }) + padMotors()

    private val controller = VibrationController(enabled,
        { motors().isNotEmpty() },
        { duration -> motors().forEach { m -> runCatching { m.vibrate(VibrationEffect.createOneShot(duration, VibrationEffect.DEFAULT_AMPLITUDE), attributes) } } },
        { motors().forEach { m -> runCatching { m.cancel() } } })
    private val server = UnixServer(File(paths.root, "dev/aemu_vibrator"), "vibration") { client ->
        client.soTimeout = 500
        val frame = ByteArray(VibrationProtocol.FRAME_SIZE)
        DataInputStream(client.inputStream).readFully(frame)
        client.outputStream.write(VibrationProtocol.reply(controller.request(frame)))
        client.outputStream.flush()
    }
    fun serve(): Boolean {
        controller.start()
        val ok = server.start(log)
        if (!ok) controller.stop()
        val padCount = runCatching { padMotors().size }.getOrDefault(0)
        log("vibration: bridge ${if (ok) "ready" else "unavailable"}; host motor ${runCatching { vibrator?.hasVibrator() == true }.getOrDefault(false)}" +
            if (padCount > 0) ", controller motors $padCount" else "")
        return ok
    }
    fun stop() { controller.stop(); server.stop() }

    private companion object { const val PAD_LOOKUP_MS = 3000L }
}
