package my.kiasuev;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import java.util.ArrayList;
import java.util.List;

/** What the owner has to allow. Android 12 and up ask for Bluetooth ("Nearby devices"), Android 13 and up for notifications. */
final class Allow {
    static final String SCAN = "android.permission.BLUETOOTH_SCAN", CONNECT = "android.permission.BLUETOOTH_CONNECT",
            NOTIFY = "android.permission.POST_NOTIFICATIONS";

    private static boolean has(Context c, String p) { return c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }

    static boolean location(Context c) { return has(c, Manifest.permission.ACCESS_FINE_LOCATION); }

    static boolean nearby(Context c) { return Build.VERSION.SDK_INT < 31 || has(c, SCAN) && has(c, CONNECT); }

    /** The app cannot find an adapter without these. */
    static String[] needed(Context c) {
        List<String> l = new ArrayList<>();
        if (!location(c)) {
            l.add(Manifest.permission.ACCESS_FINE_LOCATION);
            if (Build.VERSION.SDK_INT >= 31) l.add(Manifest.permission.ACCESS_COARSE_LOCATION); // the two must be asked for together
        }
        if (!nearby(c)) { l.add(SCAN); l.add(CONNECT); }
        return l.toArray(new String[0]);
    }

    /** Asked for when the app opens. */
    static String[] atStart(Context c) {
        List<String> l = new ArrayList<>(java.util.Arrays.asList(needed(c)));
        if (Build.VERSION.SDK_INT >= 33 && !has(c, NOTIFY)) l.add(NOTIFY);
        return l.toArray(new String[0]);
    }
}
