package my.kiasuev;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.location.LocationManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Which adapter to use: the owner's choice, the list of proven ones, and how the current one is doing. */
final class Adapters {
    /** One line of assets/adapters.csv. */
    static final class Known {
        String match, link, car, note;
    }

    static final class Found {
        String name, address;
        int type, signal = -999;
        boolean paired;
        Known known;
    }

    private static Adapters instance;
    private final Context ctx;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Known> known = new ArrayList<>();
    private final List<Found> found = new ArrayList<>();
    volatile boolean searching;

    static synchronized Adapters get(Context c) {
        if (instance == null) instance = new Adapters(c.getApplicationContext());
        return instance;
    }

    private Adapters(Context c) {
        ctx = c;
        prefs = c.getSharedPreferences("obd", Context.MODE_PRIVATE);
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getAssets().open("adapters.csv"), StandardCharsets.UTF_8))) {
            String s;
            while ((s = r.readLine()) != null) {
                if (s.trim().isEmpty() || s.startsWith("#")) continue;
                String[] q = s.split(",", 4);
                if (q.length < 4) continue;
                Known k = new Known();
                k.match = q[0].trim();
                k.link = q[1].trim();
                k.car = q[2].trim();
                k.note = q[3].trim();
                known.add(k);
            }
        } catch (IOException e) {
            ObdService.log("could not read adapters.csv: " + e.getMessage());
        }
    }

    Known known(String name) {
        for (Known k : known) if (name != null && name.toLowerCase(Locale.ROOT).startsWith(k.match.toLowerCase(Locale.ROOT))) return k;
        return null;
    }

    // ---- the choice ----

    String address() { return prefs.getString("mac", null); }

    String name() { return prefs.getString("adapterName", address() == null ? "" : "OBD adapter"); }

    int type() { return prefs.getInt("adapterType", BluetoothDevice.DEVICE_TYPE_UNKNOWN); }

    /** "Auto", "Bluetooth LE" or "Classic". */
    String linkMode() { return prefs.getString("adapterLink", "Auto"); }

    void linkMode(String m) {
        prefs.edit().putString("adapterLink", m).putInt("adapterWay", 0).apply();
        ObdService.reconnect();
    }

    void remember(String address, String name, int type) {
        SharedPreferences.Editor e = prefs.edit().putString("mac", address).putString("adapterName", name);
        if (type != BluetoothDevice.DEVICE_TYPE_UNKNOWN) e.putInt("adapterType", type);
        e.apply();
    }

    void choose(Found f) {
        if (!f.address.equals(address()))
            prefs.edit().putString("adapterLink", "Auto").putInt("adapterWay", 0).putInt("adapterType", f.type).remove("adapterResult").apply();
        remember(f.address, f.name, f.type);
        stop();
        ObdService.log("adapter chosen: " + f.name);
        ObdService.reconnect();
        ctx.startForegroundService(new Intent(ctx, ObdService.class));
    }

    /** The ways to try in turn: L Bluetooth LE, C classic, I classic without pairing. */
    private String ways() {
        String m = linkMode();
        if (m.equals("Bluetooth LE")) return "L";
        if (m.equals("Classic")) return "CI";
        int t = type();
        return t == BluetoothDevice.DEVICE_TYPE_LE ? "L" : t == BluetoothDevice.DEVICE_TYPE_CLASSIC ? "CI"
                : t == BluetoothDevice.DEVICE_TYPE_DUAL ? "CLI" : "LCI";
    }

    char way() {
        String w = ways();
        return w.charAt(Math.floorMod(prefs.getInt("adapterWay", 0), w.length()));
    }

    /** That way did not work, so the next attempt uses another. The one that works stays. */
    void nextWay() { prefs.edit().putInt("adapterWay", (prefs.getInt("adapterWay", 0) + 1) % ways().length()).apply(); }

    Link open() {
        char w = way();
        return w == 'L' ? new BleLink(ctx) : new ClassicLink(w == 'C');
    }

    // ---- searching ----

    /** Why a search cannot work, or null. */
    String blocked() {
        BluetoothAdapter bt = BluetoothAdapter.getDefaultAdapter();
        if (bt == null) return "This device has no Bluetooth";
        if (!bt.isEnabled()) return "Turn on Bluetooth to search";
        if (!Allow.nearby(ctx)) return "Allow Nearby devices for this app to search";
        if (!Allow.location(ctx)) return Build.VERSION.SDK_INT >= 31 ? "Allow precise Location for this app to search" : "Allow Location for this app to search";
        LocationManager l = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 28 && l != null && !l.isLocationEnabled()) return "Turn on Location to search";
        return null;
    }

    private final ScanCallback le = new ScanCallback() {
        @Override
        public void onScanResult(int type, ScanResult r) {
            String n = r.getScanRecord() == null ? null : r.getScanRecord().getDeviceName();
            add(r.getDevice(), n, r.getRssi(), BluetoothDevice.DEVICE_TYPE_LE);
        }

        @Override
        public void onScanFailed(int code) { ObdService.log("adapter search failed, code " + code); }
    };

    private final BroadcastReceiver classic = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (d != null) add(d, i.getStringExtra(BluetoothDevice.EXTRA_NAME), i.getShortExtra(BluetoothDevice.EXTRA_RSSI, (short) -999), 0);
        }
    };

    private final Runnable end = this::stop;

    /** Lists the paired devices, then looks around for 15 seconds. Main thread. */
    void search() {
        if (searching) return;
        synchronized (found) { found.clear(); }
        BluetoothAdapter bt = BluetoothAdapter.getDefaultAdapter();
        try {
            if (bt != null) for (BluetoothDevice d : bt.getBondedDevices()) add(d, null, -999, 0);
            if (blocked() != null) return;
            searching = true;
            IntentFilter f = new IntentFilter(BluetoothDevice.ACTION_FOUND);
            f.addAction(BluetoothDevice.ACTION_NAME_CHANGED);
            if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(classic, f, 2); // 2: may hear from other apps, here Android's Bluetooth
            else ctx.registerReceiver(classic, f);
            BluetoothLeScanner s = bt.getBluetoothLeScanner();
            if (s != null) s.startScan(null, new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), le);
            bt.startDiscovery();
        } catch (RuntimeException e) {
            ObdService.log("adapter search: " + e);
        }
        main.postDelayed(end, 15_000);
    }

    void stop() {
        if (!searching) return;
        searching = false;
        main.removeCallbacks(end);
        BluetoothAdapter bt = BluetoothAdapter.getDefaultAdapter();
        try { ctx.unregisterReceiver(classic); } catch (RuntimeException ignored) { }
        try { bt.getBluetoothLeScanner().stopScan(le); } catch (RuntimeException ignored) { }
        try { bt.cancelDiscovery(); } catch (RuntimeException ignored) { }
    }

    private void add(BluetoothDevice d, String name, int signal, int seenAs) {
        int type = BluetoothDevice.DEVICE_TYPE_UNKNOWN;
        boolean paired = false;
        try {
            if (name == null) name = d.getName();
            type = d.getType();
            paired = d.getBondState() == BluetoothDevice.BOND_BONDED;
        } catch (RuntimeException ignored) { }
        if (name == null || name.trim().isEmpty()) return; // a neighbour's nameless gadget is no use in a list
        if (type == BluetoothDevice.DEVICE_TYPE_UNKNOWN) type = seenAs;
        synchronized (found) {
            Found f = null;
            for (Found q : found) if (q.address.equals(d.getAddress())) f = q;
            if (f == null) found.add(f = new Found());
            f.address = d.getAddress();
            f.name = name.trim();
            f.type |= type; // LE and classic together make "both"
            f.signal = Math.max(f.signal, signal);
            f.paired = paired;
            f.known = known(f.name);
        }
    }

    private static final String[] HINT = {"obd", "elm", "vlink", "v-link", "vgate", "icar", "carista", "veepeak", "scan"};

    /** 0 proven, 1 sounds like a car adapter, 2 anything else. */
    static int rank(Found f) {
        if (f.known != null) return 0;
        String n = f.name.toLowerCase(Locale.ROOT);
        for (String h : HINT) if (n.contains(h)) return 1;
        return 2;
    }

    /** Most likely first. The order does not follow the signal, so rows stay put under a finger. */
    List<Found> list() {
        List<Found> out;
        synchronized (found) { out = new ArrayList<>(found); }
        out.sort((a, b) -> rank(a) != rank(b) ? rank(a) - rank(b) : a.paired != b.paired ? a.paired ? -1 : 1
                : a.name.compareToIgnoreCase(b.name) != 0 ? a.name.compareToIgnoreCase(b.name) : a.address.compareTo(b.address));
        return out;
    }

    static String kind(int type) {
        return type == BluetoothDevice.DEVICE_TYPE_LE ? "LE" : type == BluetoothDevice.DEVICE_TYPE_CLASSIC ? "Classic"
                : type == BluetoothDevice.DEVICE_TYPE_DUAL ? "LE and Classic" : "Bluetooth";
    }

    // ---- how it is doing ----

    static volatile String how = "", missing = "";

    /** {answered, asked} since this adapter was chosen. */
    static int[] score(PidTemplate t) {
        int ok = 0;
        for (PidTemplate.Request q : t.requests) if (q.okCount > 0) ok++;
        return new int[]{ok, t.requests.size()};
    }

    /** Kept so that the result can be shared later, away from the car. */
    void result(PidTemplate t) {
        int[] s = score(t);
        StringBuilder no = new StringBuilder();
        for (PidTemplate.Request q : t.requests)
            if (q.okCount == 0) no.append("\n  ").append(q.key()).append(' ').append(q.lastError);
        int fails = 0, all = 0;
        for (PidTemplate.Request q : t.requests) { fails += q.failCount; all += q.failCount + q.okCount; }
        prefs.edit().putString("adapterResult", s[0] + " of " + s[1] + " requests answered")
                .putString("adapterReport", "Adapter: " + name().replaceFirst("[ _-]*\\d{4,}$", "")
                        + "\nConnection: " + how
                        + "\nChip: " + ObdService.adapterInfo
                        + "\nAnswered: " + s[0] + " of " + s[1]
                        + "\nFailed replies: " + fails + " of " + all
                        + "\nOne round: " + String.format(Locale.ROOT, "%.1f", ObdService.cycleMs / 1000.0) + " s"
                        + (missing.isEmpty() ? "" : "\nNot supported by the adapter: " + missing)
                        + (no.length() == 0 ? "" : "\nNo answer:" + no)).apply();
    }

    String result() { return prefs.getString("adapterResult", ""); }

    /** Holds no address, location, VIN or odometer. */
    String report() {
        return "myKiasuEV adapter result\nCar: " + Settings.load(ctx).car + "\n" + prefs.getString("adapterReport", "")
                + "\nApp: " + Updater.installed(ctx) + ", Android " + Build.VERSION.RELEASE + ", " + Build.MANUFACTURER + " " + Build.MODEL;
    }
}
