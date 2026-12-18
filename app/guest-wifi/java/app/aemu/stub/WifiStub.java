/* Modified for AEmulator Plus, 2026-11-01: Android 8 - 17.
 * Modified for AEmulator Plus, 2026-12-17: the watcher no longer crashes on Dalvik. GPL-3.0; see LICENSE and NOTICE.md. */
package app.aemu.stub;

import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/**
 * Guest process of the emulated Wi-Fi (started by the host before zygote, like the Bluetooth service):
 *  - serves "wifi" (IWifiManager, see {@link WifiService}),
 *  - Android 5.0+: registers the connection as a Wi-Fi network with ConnectivityService ({@link WifiNet}, {@link WifiNet2}).
 *
 * Android 8+ (the engine with the Treble guests): the network is registered once the system has booted (as aemu-net of aemu-stubs.jar
 * does, vendors' additions to ConnectivityService are not ready earlier), and when it cannot be registered as a Wi-Fi network it is
 * registered as the Ethernet placeholder, so the guest never ends up without internet because of this service.
 *
 * Usage: app_process -Djava.class.path=/system/framework/aemu-wifi.jar /system/bin app.aemu.stub.WifiStub
 */
public final class WifiStub {
    private static WifiLink net;

    private WifiStub() { }

    public static void main(String[] args) {
        try {
            run();
        } catch (Throwable t) {
            t.printStackTrace(System.out);
            System.out.flush();
        }
    }


    private static IBinder getService(String name) {
        try {
            return (IBinder) Refl.callStatic(Refl.cls("android.os.ServiceManager"), "getService", name);
        } catch (Throwable t) {
            return null;
        }
    }

    private static IBinder checkService(String name) {
        try {
            return (IBinder) Refl.callStatic(Refl.cls("android.os.ServiceManager"), "checkService", name);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean isOurs(IBinder b, WifiService svc) {
        if (b == svc) return true;
        if (b == null) return false;
        android.os.Parcel data = android.os.Parcel.obtain();
        android.os.Parcel reply = android.os.Parcel.obtain();
        try {
            return b.transact(WifiService.PROBE, data, reply, 0) && reply.readInt() == WifiService.PROBE_ANSWER;
        } catch (Throwable t) {
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static void addService(String name, IBinder b) {
        Refl.callStatic(Refl.cls("android.os.ServiceManager"), "addService", name, b);
    }

    private static void run() throws Exception {
        Looper.prepare();
        final Looper looper = Looper.myLooper();
        final WifiConfig cfg = WifiConfig.load();
        if (cfg == null) {
            Refl.log("no settings file, nothing to do");
            return;
        }
        WifiService made = null;
        try {
            made = new WifiService(cfg, looper);
        } catch (Throwable e) {
            // (8+: IWifiManager of the guest could not be read; the network below is still registered, as Wi-Fi without the manager)
            Refl.log("no IWifiManager service: " + e);
            e.printStackTrace(System.out);
            System.out.flush();
        }
        final WifiService svc = made;
        final Handler main = new Handler(looper);
        final boolean agent = Refl.SDK >= 21;
        final LegacyWifi legacy = svc != null && Refl.SDK < 21 ? new LegacyWifi(cfg, svc) : null;
        if (svc != null) svc.setLegacy(legacy);

        if (agent && svc != null) {
            svc.setListener(new WifiService.Listener() {
                @Override public void onConnectionChanged(final boolean connected) {
                    main.post(new Runnable() { @Override public void run() { applyConnection(looper, svc, cfg, connected); } });
                }

                @Override public void onSwitched() {
                    main.post(new Runnable() { @Override public void run() { applyConnection(looper, svc, cfg, false); } });
                    main.postDelayed(new Runnable() { @Override public void run() { applyConnection(looper, svc, cfg, true); } }, 400);
                }
            });
        }

        Thread t = new Thread("aemu-wifi-register") {
            @Override public void run() {
                try {
                    watch(svc, main, looper, cfg, agent, legacy);
                } catch (Throwable e) {
                    e.printStackTrace(System.out);
                    System.out.flush();
                }
            }
        };
        t.setDaemon(true);
        t.start();
        Looper.loop();
    }

    // IBinder of ConnectivityService, once system_server has published it
    private static volatile IBinder connectivity;

    /**
     * Added for OneAEmu (2026-12-16): System UI has a process, so system_server is past PHASE_SYSTEM_SERVICES_READY (500).
     * Asked from ActivityManager: under the translator /proc/<pid>/cmdline keeps the translator's arguments, not the
     * process name the guest set.
     */
    private static boolean systemUiStarted() {
        return systemUiPid() > 0;
    }

    /** System UI's process id, 0 while it has none (asked from ActivityManager, see [systemUiStarted]) */
    private static int systemUiPid() {
        try {
            Object am = Refl.activityManager();
            Object list = am == null ? null : am.getClass().getMethod("getRunningAppProcesses").invoke(am);
            if (!(list instanceof java.util.List)) return 0;
            for (Object info : (java.util.List<?>) list) {
                Object name = info == null ? null : info.getClass().getField("processName").get(info);
                if ("com.android.systemui".equals(name)) return info.getClass().getField("pid").getInt(info);
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private static boolean bootCompleted() {
        try {
            Object v = Refl.callStatic(Refl.cls("android.os.SystemProperties"), "get", "sys.boot_completed");
            return "1".equals(v);
        } catch (Throwable t) {
            return true;
        }
    }

    /** Registers "wifi" and keeps it ours: system_server may add its own WifiService later, which would replace ours. */
    private static void watch(final WifiService svc, Handler main, final Looper looper, final WifiConfig cfg, boolean agent, LegacyWifi legacy) throws Exception {
        // 8+ boots slower under the translator: ConnectivityService can take minutes to show up
        final boolean modern = Refl.SDK >= 26;
        long agentDeadline = System.currentTimeMillis() + (modern ? 900000L : 180000L);
        boolean agentDone = !agent;
        int takeovers = 0;
        int refused = 0;
        long loaded = cfg.modified;
        final long started = System.currentTimeMillis();
        int forced = 0;
        int loops = 0;
        int ticks = 0;
        int sentKbps = svc != null ? svc.bandwidthKbps() : 0;
        // Gingerbread (API 9-10): ConnectivityService creates the framework's WifiService itself and does
        // ServiceManager.addService("wifi") in its constructor. That servicemanager refuses a second registration
        // ("ALREADY REGISTERED", EPERM -> SecurityException in system_server), so if we own "wifi" first, system_server dies in
        // ConnectivityService.<init>. Here the name is left to the framework; the state still reaches Settings and the status
        // bar through the broadcasts of LegacyWifi.
        final boolean leaveName = Refl.SDK < 14;
        if (leaveName) Refl.log("Gingerbread: \"wifi\" is left to the framework's own service (its servicemanager refuses a second one)");
        // Added for OneAEmu (2026-12-16): on 5.0 - 7.1 the name stays with the framework's own service until System UI has a
        // process. Samsung's 6.0.1 system_server (Galaxy S6, G920F) casts ServiceManager.getService("wifi") to WifiServiceImpl in
        // WifiHs20ServiceImpl.systemServiceReady (boot phase 500); with our proxy there it threw ClassCastException and
        // system_server died while booting. Nothing outside system_server asks for "wifi" before System UI.
        final boolean holdOnBoot = Refl.SDK >= 21 && Refl.SDK < 26;
        boolean holdName = holdOnBoot;
        long holdSince = started;
        int amGen = Refl.amGeneration;
        boolean hadName = false;
        if (holdName) Refl.log("\"wifi\" is left to the framework's own service until System UI starts");
        // Added for OneAEmu (2026-12-18): 4.x registers the framework's own WifiService over ours while it boots. System UI,
        // started in that moment (Galaxy J1 SM-J100H, 4.4.4), kept the framework's service for good: its quick-settings
        // tile switched a Wi-Fi that does not exist while Settings worked. Until System UI runs, the name is checked ten times
        // a second; a System UI that started before the name came back is restarted once, and then fetches ours.
        boolean early = Refl.SDK >= 14 && Refl.SDK < 21 && svc != null;
        int uiPid = 0;
        boolean uiRestarted = false;
        for (;;) {
            if (early && uiPid == 0) uiPid = systemUiPid();
            if (holdName && (systemUiStarted() || System.currentTimeMillis() - holdSince > 300000L)) {
                holdName = false;
                Refl.log("System UI started: taking \"wifi\"");
            }
            IBinder seen = svc != null && !leaveName && !holdName ? checkService("wifi") : null;
            boolean ours = isOurs(seen, svc);
            // Added for OneAEmu (2026-12-18): system_server started again (Galaxy A5 2017, 6.0.1, after a crash): its own
            // WifiService took the name back and ours went straight over it, before boot phase 500, so WifiHs20ServiceImpl's cast
            // failed and system_server died again, every time. After a restart the name is held until System UI is back.
            if (holdOnBoot && !holdName && hadName && (Refl.amGeneration != amGen || (seen != null && !ours))) {
                Refl.activityManager();
                amGen = Refl.amGeneration;
                holdName = true;
                hadName = false;
                holdSince = System.currentTimeMillis();
                Refl.log("system_server started again: \"wifi\" is left to the framework's own service until System UI starts");
                Thread.sleep(100L);
                continue;
            }
            boolean again = ours && forced < 100 && ++loops % 10 == 0 && System.currentTimeMillis() - started < 600000L;
            if (ours) hadName = true;
            if (svc != null && !leaveName && !holdName && refused < 5 && (!ours || again)) {
                try {
                    addService("wifi", svc);
                    hadName = true;
                    amGen = Refl.amGeneration;
                    if (!ours) {
                        if (takeovers++ == 0) Refl.log("service \"wifi\" registered");
                        else if (takeovers <= 3) Refl.log("service \"wifi\" taken back from the framework's own");
                        if (takeovers > 1 && early && !uiRestarted && uiPid > 0) {
                            uiRestarted = true;
                            Refl.log("System UI (pid " + uiPid + ") started with the framework's own \"wifi\": restarted");
                            android.os.Process.killProcess(uiPid);
                        }
                    } else if (forced++ < 3) {
                        // no seen.getClass() here: javac emits it as invoke-interface IBinder.getClass, which Dalvik (4.x) cannot
                        // run - a NoSuchMethodError the first time, a segfault in libdvm the next, and "wifi" dies with the process
                        Refl.log("service \"wifi\" registered again; the check said it is ours");
                    }
                } catch (Throwable e) {
                    // Modified for OneAEmu (2026-12-16): the log line above used to call getClass() through the IBinder
                    // interface; javac 9+ emits that as invokeinterface IBinder.getClass, which Dalvik/ART reject
                    // (NoSuchMethodError / IncompatibleClassChangeError). Every forced re-registration then counted as a
                    // refusal, and after five the watcher stopped taking "wifi" back from the framework's own service.
                    // a refused registration must not end the watcher (it also registers the network and publishes the state)
                    if (++refused <= 5) Refl.log("service \"wifi\" refused: " + e);
                }
            }
            if (!agentDone) {
                IBinder cs = connectivity != null ? connectivity : getService("connectivity");
                if (cs != null && (!modern || bootCompleted())) {
                    connectivity = cs;
                    agentDone = true;
                    main.post(new Runnable() { @Override public void run() { applyConnection(looper, svc, cfg, svc == null || svc.isConnected()); } });
                } else if (System.currentTimeMillis() > agentDeadline) {
                    Refl.log("ConnectivityService did not appear, no Wi-Fi network registered");
                    agentDone = true;
                }
            }
            if (svc != null) {
                try {
                    WifiConfig now = WifiConfig.load();
                    if (now != null && now.modified != loaded) { loaded = now.modified; svc.reload(now); }
                } catch (Throwable e) {
                    Refl.log("settings reload: " + e);
                }
                if (++ticks % 20 == 0) svc.republish();
                final int kbps = svc.bandwidthKbps();
                if (kbps != sentKbps) {
                    sentKbps = kbps;
                    main.post(new Runnable() { @Override public void run() { if (net != null) net.setBandwidth(kbps); } });
                }
            }
            if (legacy != null) legacy.tick(checkService("connectivity") != null);
            // Modified for OneAEmu (2026-12-17): while the name is held, look ten times a second. Samsung's 7.0 System UI
            // (Galaxy S6 G920F) fetched "wifi" within the half second it took to notice it, so its quick-settings tile
            // switched the framework's own service, which has no chip: the tile stayed grey and the system crashed.
            Thread.sleep(holdName || (early && uiPid == 0 && System.currentTimeMillis() - started < 300000L) ? 100L : agentDone ? 1000L : 500L);
        }
    }

    /**
     * Added for OneAEmu (2026-12-17): Samsung 7.x (Galaxy S6 G920F) checks a Wi-Fi network through the framework's own
     * WifiWatchdogStateMachine, which system_server reaches through its own WifiManager, not through ours: without a chip it
     * is null (registerNetworkAgent threw NullPointerException) or crashes system_server on its first link statistics.
     * The connection goes in as the Ethernet placeholder there; Settings and the status bar still show Wi-Fi.
     */
    private static boolean samsungWatchdog() {
        if (Refl.SDK < 24 || Refl.SDK >= 26) return false;
        Class<?> m = Refl.cls("android.net.wifi.IWifiManager");
        if (m == null) return false;
        for (java.lang.reflect.Method x : m.getMethods()) if (x.getName().equals("getWifiWatchdogMessenger")) return true;
        return false;
    }

    /** On the main thread: bring the registered network in line with the connection state. */
    private static void applyConnection(Looper looper, WifiService svc, WifiConfig cfg, boolean connected) {
        if (connectivity == null) return; // registered once ConnectivityService is up (see watch)
        try {
            if (connected && net == null) {
                Object info = svc != null ? svc.wifiInfo() : null;
                try {
                    if (samsungWatchdog()) throw new IllegalStateException("Samsung's Wi-Fi watchdog would check it");
                    net = WifiNet.register(looper, connectivity, cfg, WifiNet.Identity.WIFI, info, svc != null ? svc.bandwidthKbps() : WifiService.DEFAULT_KBPS);
                } catch (Throwable t) {
                    // 8+, and Samsung 7.x (see samsungWatchdog): not as a Wi-Fi network; the guest must not lose its
                    // internet over that
                    Refl.log("registering as Wi-Fi failed (" + t + "), registering the Ethernet placeholder instead");
                    if (!(t instanceof IllegalStateException)) t.printStackTrace(System.out);
                    net = WifiNet.register(looper, connectivity, cfg, WifiNet.Identity.ETHERNET, null, WifiService.DEFAULT_KBPS);
                }
                if (svc != null) svc.setNetwork(net.network());
            } else if (!connected && net != null) {
                if (svc != null) svc.setNetwork(null);
                net.disconnect();
                net = null;
            }
        } catch (Throwable t) {
            t.printStackTrace(System.out);
            System.out.flush();
        }
    }
}
