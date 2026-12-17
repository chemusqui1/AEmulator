package app.aemu.stub;

import android.os.Parcel;

import java.util.HashSet;
import java.util.Set;

/**
 * A vendor's framework may add methods to the Bluetooth interfaces (Samsung 4.4.2, Galaxy S5:
 * IBluetoothManager.registerRadioMgrCallback). The services here extend the guest's own Stub classes, so such a call
 * reaches a method this code does not have and throws AbstractMethodError, which ended the whole Bluetooth service.
 * The call is answered "done, nothing to return" instead: the caller reads 0, false or null.
 */
final class BtMissing {
    private static final Set<String> told = new HashSet<String>();

    private BtMissing() { }

    static boolean answer(Object service, int code, Parcel reply, int flags, AbstractMethodError e) {
        String key = service.getClass().getSimpleName() + "#" + code;
        synchronized (told) { if (told.add(key)) BtLog.i("not implemented, answering empty: " + key + " (" + e.getMessage() + ")"); }
        if (reply != null && (flags & 1 /* FLAG_ONEWAY */) == 0) reply.writeNoException();
        return true;
    }
}
