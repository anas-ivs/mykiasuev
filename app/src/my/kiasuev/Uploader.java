package my.kiasuev;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;

/**
 * Sends readings to Node-RED in the same shape as Torque's web upload, so the existing
 * "Remapping registers" function and the Home Assistant entities behind it work unchanged.
 * That function reads repeated keys by position: the order of the lists below matters.
 */
final class Uploader implements LocationListener, SensorEventListener {
    private static final long INTERVAL_MS = 20_000;

    private static final String[] K220101 = {
            "000_Auxillary Battery Voltage", "000_Battery Current", "000_Battery DC Voltage",
            "000_Battery Fan Status", "000_Battery Fan Feedback",
            "000_Battery Max Temperature", "000_Battery Min Temperature",
            "000_Battery Pack B01", "000_Battery Pack B02", "000_Battery Pack B03", "000_Battery Pack B04",
            "000_Battery Pack B05", "000_Battery Power",
            "000_Cumulative Charge Current", "000_Cumulative Discharge Current",
            "000_Cumulative Energy Charged", "000_Cumulative Energy Discharged",
            "000_Drive Motor Speed 1", "000_Drive Motor Speed 2", "000_HV_Charging",
            "000_Inverter Capacitor Voltage",
            "000_Maximum Cell Voltage", "000_Maximum Cell Voltage No",
            "000_Minimum Cell Voltage", "000_Minimum Cell Voltage No",
            "000_Operating Time", "000_Rapid Charge Port", "004_CALC Average Cell Voltage"};
    private static final String[] K220105 = {
            "000_Battery Pack B06", "000_Battery Pack B07", "000_Battery Pack B08", "000_Battery Pack B09",
            "000_Battery Pack B10", "000_Battery Pack B11", "000_Battery Pack B12", "000_Battery Pack B13",
            "000_Battery Pack B14", "000_Battery Pack B15", "000_Battery Pack B16", "000_State of Health"};
    private static final String[] K220100 = {
            "001_Indoor Temperature", "001_Outdoor Temperature", "001_Real Vehicle Speed"};
    // The flow labels positions 2 and 3 back-right then back-left for pressure, but left then right for temperature.
    private static final String[] K22C00B = {
            "001_Tire Pressure Front Left", "001_Tire Pressure Front Right",
            "001_Tire Pressure Back Right", "001_Tire Pressure Back Left",
            "001_Tire Temperature Front Left", "001_Tire Temperature Front Right",
            "001_Tire Temperature Back Left", "001_Tire Temperature Back Right"};

    /** Extra named fields. Each is left out while unknown or old, so it can never hold back the rest. */
    private static final String[][] BODY = {
            {"ev6_ignition", "002_Ignition"}, {"ev6_gear", "002_Gear"},
            {"ev6_lock_driver", "002_Lock Driver"}, {"ev6_lock_passenger", "002_Lock Passenger"},
            {"ev6_lock_rear_driver", "002_Lock Rear Driver Side"},
            {"ev6_lock_rear_passenger", "002_Lock Rear Passenger Side"}};

    static volatile String state = "Waiting for data";
    static volatile long lastOkMs;
    static volatile int okCount, failCount;
    static volatile String lastQuery = "";
    /** Metres, from good satellite fixes only; NaN until there is one. */
    static volatile double altitude = Double.NaN;

    /** Speed from the last good satellite fix, and when that was (elapsedRealtime). */
    static volatile double gpsKmh;
    static volatile long gpsKmhMs;

    private final Context context;
    private final SharedPreferences prefs;
    private final long sessionMs = System.currentTimeMillis();
    private volatile Location fix;
    private volatile float[] accel;
    private volatile boolean running = true;
    private Thread thread;

    Uploader(Context c) {
        context = c;
        prefs = c.getSharedPreferences("obd", Context.MODE_PRIVATE);
    }

    void start() {
        // GPS only: network positions are what make the location jump.
        LocationManager lm = context.getSystemService(LocationManager.class);
        if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            try {
                fix = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER);
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, this, Looper.getMainLooper());
            } catch (RuntimeException e) {
                ObdService.log("GPS unavailable: " + e.getMessage());
            }
        }
        SensorManager sm = context.getSystemService(SensorManager.class);
        Sensor a = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if (a != null) sm.registerListener(this, a, 500_000);
        thread = new Thread(this::run, "uploader");
        thread.start();
    }

    void stop() {
        running = false;
        thread.interrupt();
        context.getSystemService(LocationManager.class).removeUpdates(this);
        context.getSystemService(SensorManager.class).unregisterListener(this);
        state = "Stopped";
    }

    private void run() {
        long next = 0;
        while (running) {
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                return;
            }
            long now = System.currentTimeMillis();
            if (!Settings.load(context).upload) {
                state = "Off";
                if (prefs.contains("lat")) prefs.edit().remove("lat").remove("lon").remove("alt").remove("acc").remove("brg").apply();
                continue;
            }
            if (Settings.load(context).uploadUrl.isEmpty()) {
                state = "No server address set";
                continue;
            }
            if (now < next) continue;
            if (!ObdService.connected || ObdService.age("000_Battery Current") > 10_000) {
                state = "Waiting for the car";
                continue;
            }
            String query = buildQuery(now);
            if (query == null) continue;
            next = now + INTERVAL_MS;
            lastQuery = query;
            try {
                int code = send(Settings.load(context).uploadUrl, query);
                if (code == 200 || code == NO_REPLY) {
                    okCount++;
                    lastOkMs = System.currentTimeMillis();
                    state = code == 200 ? "OK" : "Sent (server gives no reply)";
                } else {
                    failCount++;
                    state = "Server answered " + code;
                    ObdService.log("WRN", "upload: server answered " + code);
                }
            } catch (IOException e) {
                failCount++;
                state = "Failed: " + e.getClass().getSimpleName();
                ObdService.log("WRN", "upload failed: " + e);
            }
        }
    }

    private static final int NO_REPLY = 0;

    /**
     * Returns the server's status, or NO_REPLY when the request went out but nothing came back in time.
     * The Node-RED flow handles the data on arrival and currently has nothing wired to its response node.
     */
    private static int send(String base, String query) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(base + (base.contains("?") ? "&" : "?") + query).openConnection();
        try {
            c.setConnectTimeout(10_000);
            c.setReadTimeout(5_000);
            c.setUseCaches(false);
            c.connect(); // a timeout here is a real failure, unlike one while waiting for the reply
            int code;
            try {
                code = c.getResponseCode();
            } catch (java.net.SocketTimeoutException e) {
                return NO_REPLY;
            }
            try (InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream()) {
                byte[] b = new byte[1024];
                while (in != null && in.read(b) > 0) { /* drain the reply */ }
            }
            return code;
        } finally {
            c.disconnect();
        }
    }

    /** Null while a needed value is missing: a gap would shift every later position in the flow. */
    private String buildQuery(long now) {
        StringBuilder q = new StringBuilder("eml=&v=9&session=").append(sessionMs)
                .append("&id=ev6-cluster-app&time=").append(now);

        Location l = fix;
        boolean lock = l != null && SystemClock.elapsedRealtimeNanos() - l.getElapsedRealtimeNanos() < 10_000_000_000L;
        if (Settings.load(context).needGps && !lock) {
            state = "Waiting for GPS lock";
            return null;
        }
        double lat, lon, alt, acc, bearing;
        if (l != null) {
            lat = l.getLatitude(); lon = l.getLongitude();
            alt = l.getAltitude(); acc = l.getAccuracy(); bearing = l.getBearing();
            prefs.edit().putString("lat", "" + lat).putString("lon", "" + lon).putString("alt", "" + alt)
                    .putString("acc", "" + acc).putString("brg", "" + bearing).apply();
        } else if (prefs.contains("lat")) { // parked where we last had a fix
            lat = saved("lat"); lon = saved("lon"); alt = saved("alt"); acc = saved("acc"); bearing = saved("brg");
        } else {
            state = "Waiting for a first GPS fix";
            return null;
        }
        boolean fresh = lock && l.hasSpeed();
        double speed = fresh ? l.getSpeed() * 3.6 : ObdService.latest("001_Real Vehicle Speed");
        if (Double.isNaN(speed)) speed = 0;

        add(q, "kff1005", lon);
        add(q, "kff1006", lat);
        add(q, "kff1001", speed);
        add(q, "kff1007", bearing);
        if (!addAll(q, "keeba76", "000_Battery Current")
                || !addAll(q, "ke6f992", "000_Battery DC Voltage")
                || !addAll(q, "ke0484f", "000_Battery Power")
                || !addAll(q, "ke46385", "000_State of Charge BMS")
                || !addAll(q, "ke50c2b", "000_State of Charge Display")
                || !addAll(q, "k220101", K220101)
                || !addAll(q, "k220105", K220105)
                || !addAll(q, "k220100", K220100)
                || !addAll(q, "k22b002", "001_Odometer")
                || !addAll(q, "k22c00b", K22C00B)
                || !addAll(q, "ke77368", "004_CALC Average Battery Pack Temperature")) return null;
        float[] a = accel;
        if (a != null) {
            double g = 9.80665, x = a[0] / g, y = a[1] / g, z = a[2] / g;
            add(q, "kff1223", Math.sqrt(x * x + y * y + z * z) - 1);
            add(q, "kff1220", x);
            add(q, "kff1221", y);
            add(q, "kff1222", z);
        }
        add(q, "kff1272", ObdService.averageSpeed());
        add(q, "kff1239", acc);
        add(q, "kff1010", alt);
        for (String[] b : BODY) if (ObdService.age(b[1]) < 30_000) add(q, b[0], ObdService.latest(b[1]));
        return q.toString();
    }

    private double saved(String k) { return Double.parseDouble(prefs.getString(k, "0")); }

    private static void add(StringBuilder q, String key, double v) {
        q.append('&').append(key).append('=');
        // Keep full precision for coordinates, and never use exponent notation.
        String s = String.format(Locale.ROOT, "%.7f", v);
        s = s.replaceFirst("0+$", "");
        q.append(s.endsWith(".") ? s + "0" : s);
    }

    private static boolean addAll(StringBuilder q, String key, String... names) {
        for (String n : names) {
            double v = ObdService.latest(n);
            if (Double.isNaN(v)) {
                state = "Waiting for " + n.replaceFirst("^\\d{3}_", "");
                return false;
            }
            // The car's "no reading" code. The flow reads these by position, so none can be left out: send the 0 V of a car that is off.
            if (n.equals("000_Inverter Capacitor Voltage") && v > Safeguard.NO_READING) v = 0;
            add(q, key, v);
        }
        return true;
    }

    @Override public void onLocationChanged(Location l) {
        fix = l;
        if (l.hasSpeed() && l.getAccuracy() <= 30) {
            gpsKmh = l.getSpeed() * 3.6;
            gpsKmhMs = SystemClock.elapsedRealtime();
        }
        altitude = l.hasAltitude() && l.getAccuracy() <= 20 ? l.getAltitude() : Double.NaN;
    }
    @Override public void onStatusChanged(String p, int s, Bundle b) { }
    @Override public void onProviderEnabled(String p) { }
    @Override public void onProviderDisabled(String p) { }
    @Override public void onSensorChanged(SensorEvent e) { accel = e.values.clone(); }
    @Override public void onAccuracyChanged(Sensor s, int a) { }
}
