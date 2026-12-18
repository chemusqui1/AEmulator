package app.aemu.core

import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Замена property_service из init: принимает setprop от гостя и пишет в общую область,
 * которую все гостевые процессы отображают через fd 30 (ANDROID_PROPERTY_WORKSPACE).
 * persist.* сохраняются в /data/property, как у настоящего init.
 */
class PropService(private val paths: VmPaths, private val log: (String) -> Unit) {
    @Volatile var area: PropArea? = null
        private set
    @Volatile var writes = 0L
        private set
    @Volatile var rejects = 0L
        private set
    /**
     * ctl.start / ctl.stop / ctl.restart от гостя. start is true for ctl.start and ctl.restart; restart tells the two apart
     * (AEmulator Plus 2026-11-23: init ignores a ctl.start of a running service, a ctl.restart stops it and starts it again).
     */
    var onCtl: ((start: Boolean, service: String, restart: Boolean) -> Unit)? = null
    /** наблюдатель за изменением свойств (например sys.boot_completed) */
    var onSet: ((String, String) -> Unit)? = null

    private val server = UnixServer(paths.socket("property_service"), "props") { c ->
        val din = DataInputStream(c.inputStream)
        // Added for AEmulator Plus (2026-11-20): the legacy setprop message is { u32 cmd; char name[N]; char value[92] }. N is 32 in classic
        // bionic and 128 in the Android-x86 5.1 libc (224 bytes in all); it is the name field of the property area (LibcPropLayout).
        val nameMax = (area as? PropAreaV1)?.nameMax ?: LibcPropLayout.CLASSIC_NAME_MAX
        val msgSize = 4 + nameMax + 92
        val body = ByteArray(maxOf(128, msgSize))
        din.readFully(body, 0, 4)
        val b = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = b.getInt()
        // Added for AEmulator Plus (2026-11-15): the libcutils of pre-1.0 builds has no shared property area; it asks this
        // socket (cmd 2 = get, 3 = set, 6 = list) and waits for the answer. Without it the runtime could not read
        // runtime.vm (jam / dalvik), and the 12-byte request below was waited on for 128 bytes that never came.
        if (LegacyPropProtocol.isLegacyCmd(cmd)) {
            LegacyPropProtocol.serve(c.inputStream, c.outputStream, cmd, { name -> get(name) }, { name, value -> apply(name, value) }, log)
            return@UnixServer
        }
        if (cmd == 0x00020001) {
            // protocol 2 (8.0+, taken when ro.property_service.version is 2): lengths before the name and the value,
            // so a name may be longer than 31 characters, and the client waits for a result
            fun str(): String {
                val l = ByteArray(4); din.readFully(l)
                val n = ByteBuffer.wrap(l).order(ByteOrder.LITTLE_ENDIAN).getInt()
                if (n < 0 || n > 0xffff) throw java.io.IOException("props: length $n")
                return String(ByteArray(n).also { din.readFully(it) }, Charsets.UTF_8).substringBefore('\u0000')
            }
            val name = str()
            apply(name, str())
            c.outputStream.write(ByteArray(4))   // PROP_SUCCESS
            return@UnixServer
        }
        din.readFully(body, 4, msgSize - 4)
        val name = cstr(body, 4, nameMax)
        val value = cstr(body, 4 + nameMax, 92)
        if (cmd == 1) apply(name, value) else log("props: unknown command $cmd")
    }

    /** Разворачивает область из шаблона образа и подмешивает сохранённые persist.*. */
    @Synchronized
    fun prepare(overrides: Map<String, String>, defaults: Map<String, String> = emptyMap(), size: Int = PropArea.SIZE): Boolean {
        close()
        val tpl = paths.propsTemplate
        val f = paths.props
        if (!tpl.isFile) {
            log("props: no template ${tpl.name}")
            return false
        }
        f.parentFile?.mkdirs()
        tpl.copyTo(f, overwrite = true)
        // (a larger area for a kernel that asks for one: the C library maps the file whole, whatever its length)
        if (f.length() < size) runCatching { java.io.RandomAccessFile(f, "rw").use { it.setLength(size.toLong()) } }
        rootOwned(f)
        var a = PropArea.open(f)
        if (a == null) {
            log("props: area not recognized")
            return false
        }
        if (trie && a is PropAreaV1 && a.nameMax == LibcPropLayout.CLASSIC_NAME_MAX) a = toTrie(a, f, size) ?: return false
        area = a
        val pd = File(paths.root, "data/property").apply { mkdirs() }
        var n = 0
        pd.listFiles()?.forEach { p ->
            if (p.isFile && p.name.startsWith("persist.")) {
                if (a.put(p.name, runCatching { p.readText().trim() }.getOrDefault(""))) n++
            }
        }
        for ((k, v) in defaults) if (a.get(k) == null) a.put(k, v)
        // наши значения важнее сохранённых гостем
        for ((k, v) in overrides) a.put(k, v)
        writes = 0; rejects = 0
        log("props: ${a.count} entries, ${a.room()} free" + if (n > 0) ", saved persist.* $n" else "")
        return true
    }

    /**
     * Added for OneAEmu, 2026-12-17: the area is built in the 4.4 trie layout (the one 8.0+ also uses) instead of the 1.0-4.3 flat one.
     * A 4.4 C library reads a flat area in its compatibility mode, but __system_property_serial() has no such mode: it takes the
     * first four bytes of the record, which there are the start of the name ("init" for every init.svc.*), so a serial never
     * changed. libhardware_legacy's wifi_start_supplicant() waits for a new serial on init.svc.p2p_supplicant before it believes
     * "stopped" and so waited its whole 20 s; on the Galaxy J1 (SM-J100H) that held system_server's main thread (Knox WifiPolicy)
     * and the boot animation stayed 30 s too long. Set by GuestVm for ARM guests of Android 4.4.
     * Modified for OneAEmu, 2026-12-18: also for 5.0 to 7.1. Their __system_property_serial() waits on a futex for as long as
     * the serial is odd ("being written"), and "init" read as a number is odd: the first Wi-Fi start (the setup wizard's
     * network check on the Galaxy A5 2016 5.1.1 and the Galaxy S6 6.0.1) hung WifiStateMachine for good, and system_server's
     * watchdog then killed the system over and over.
     */
    @Volatile var trie = false

    /** rewrites the flat area [a] of file [f] as a trie area with the same properties */
    private fun toTrie(a: PropAreaV1, f: File, size: Int): PropArea? {
        val entries = a.all()
        a.close()
        return runCatching {
            val t = PropArea.create(f, api = 26)
            if (f.length() < size) java.io.RandomAccessFile(f, "rw").use { it.setLength(size.toLong()) }
            rootOwned(f)
            val dropped = entries.count { (k, v) -> !t.put(k, v) }
            if (dropped > 0) log("props: $dropped entries did not fit the 4.4 layout")
            t
        }.getOrElse { log("props: 4.4 layout failed: $it"); null }
    }

    fun serve(): Boolean {
        // Added for AEmulator Plus (2026-11-19): the handlers below run on this thread, one at a time and in order, never under
        // the property lock: a slow ctl.* / boot observer used to hold every guest setprop (system_server's PowerManagerService
        // included) until the watchdog killed system_server.
        synchronized(eventsLock) {
            if (events?.isShutdown != false) events = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "props-events").apply { isDaemon = true } }
        }
        return server.start(log)
    }

    private val eventsLock = Any()
    @Volatile private var events: java.util.concurrent.ExecutorService? = null

    private fun post(what: String, block: () -> Unit) {
        val run = Runnable { try { block() } catch (e: Throwable) { log("props: $what failed: $e") } }
        val ex = events
        if (ex == null || ex.isShutdown) run.run() else try { ex.execute(run) } catch (_: java.util.concurrent.RejectedExecutionException) { run.run() }
    }

    fun get(name: String): String? = area?.get(name)

    fun put(name: String, value: String): Boolean = area?.put(name, value) ?: false

    /**
     * Properties the guest may not change: a set of them is refused whatever the value. x86 firmware has only the AOSP
     * software renderer (OpenGL ES 1), and 7.0+ libEGL writes qemu.gles=2 itself in "vendor software renderer" mode;
     * ThreadedRenderer.isAvailable() then takes that for ES 2 support and every app's hwui aborts in eglChooseConfig
     * ("Failed to choose config, error = EGL_SUCCESS"). Pinned at 0, apps draw in software.
     */
    @Volatile var pinned: Set<String> = emptySet()

    @Synchronized
    private fun apply(name: String, value: String) {
        if (name.isEmpty()) { rejects++; return }
        if (name in pinned) { rejects++; return }
        if (name.startsWith("ctl.")) {
            val what = name.removePrefix("ctl.")
            // 10+: hwservicemanager asks for the service of an interface by the interface's name until it registers;
            // those services are started at boot here
            // (14+: servicemanager starts a lazy AIDL service the same way, as aidl/<name>; that one is not running yet)
            if (what == "interface_start" && value.startsWith("aidl/")) { post("ctl.$what") { onCtl?.invoke(true, value, false) }; return }
            if (what.startsWith("interface_")) return
            val h = onCtl
            if (h == null) log("props: ctl.$what=$value (no services)")
            else post("ctl.$what") { h(what == "start" || what == "restart", value, what == "restart") }
            return
        }
        if (name.startsWith("ro.") && get(name) != null) { rejects++; return }
        if (!put(name, value)) {
            rejects++
            log("props: failed to write $name=$value (out of space?)")
            return
        }
        writes++
        if (name.startsWith("persist.")) {
            runCatching { File(paths.root, "data/property/$name").writeText(value) }
        }
        onSet?.let { h -> post("set $name") { h(name, value) } }
    }

    @Synchronized
    fun close() {
        area?.close()
        area = null
    }

    fun stop() {
        synchronized(eventsLock) { events?.shutdownNow(); events = null }
        server.stop()
        close()
    }

    /** Отдельная копия области для mediaserver с ro.kernel.qemu=1 (эмуляторный звук). */
    fun privateCopy(name: String, extra: Map<String, String>): File? {
        val src = paths.props
        val dst = File(paths.bin, "props.$name")
        return runCatching {
            src.copyTo(dst, overwrite = true)
            rootOwned(dst)
            PropArea.open(dst)?.use { a -> extra.forEach { (k, v) -> a.put(k, v) } }
            dst
        }.getOrNull()
    }

    /**
     * The area is a fresh file every boot, and its inode may be one the owners table (dev, ino → uid) still
     * maps to an app: 7.0+ libc refuses a property area not owned by root, and every process then sees no
     * properties. A later row wins, so the file is pinned to root here.
     */
    private fun rootOwned(f: File) {
        runCatching {
            val st = android.system.Os.lstat(f.absolutePath)
            paths.owners.appendText(String.format("%016x %016x %08x %08x\n", st.st_dev, st.st_ino, 0, 0))
        }
    }

    private fun cstr(b: ByteArray, at: Int, max: Int): String {
        var n = 0
        while (n < max && b[at + n] != 0.toByte()) n++
        return String(b, at, n, Charsets.UTF_8)
    }
}
