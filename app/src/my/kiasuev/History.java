package my.kiasuev;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** Remembers energy use, trips, charging sessions, parked losses and tyre readings, across restarts. */
final class History {
    private static final double BIN_KM = 0.2;
    private static final int KEEP_BINS = 1000;             // 200 km
    private static final int KEEP_ROWS = 60_000;           // a ceiling only; the Menu sets how many days are kept
    private static final long NEW_TRIP_MS = 30 * 60_000;   // off for this long means a new trip

    /** Usable energy between 0 and 100 % on the display: from the car chosen in Settings, not a reading. */
    static volatile double usableKwh = 74;
    /** Used for predictions until there is half a kilometre of real driving to go on. */
    static final double TYPICAL_USE = 18.0;
    static volatile double massKg = 2200; // car with two people
    private static final long SAME_CHARGE_MS = 10 * 60_000;
    private static final long PARKED_MS = 60 * 60_000;

    static final class Trip {
        double km, kwh, climate, regen, alt0 = Double.NaN, alt = Double.NaN;

        /** kWh/100 km, or NaN until there is enough road to mean anything. */
        double average() { return km < 0.5 ? Double.NaN : kwh / km * 100; }

        /** Metres gained since the trip began, or NaN without GPS. */
        double climb() { return alt - alt0; }

        /** Energy put into height; negative when the trip went downhill overall. */
        double elevation() { return Double.isNaN(climb()) ? 0 : massKg * 9.81 * climb() / 3.6e6; }

        double driving() { return kwh - climate - elevation(); }

        void reset() { km = kwh = climate = regen = 0; alt0 = alt = Double.NaN; }

        Trip copy() {
            Trip t = new Trip();
            t.km = km; t.kwh = kwh; t.climate = climate; t.regen = regen; t.alt0 = alt0; t.alt = alt;
            return t;
        }
    }

    /** One charging session. Points are: start, time, charge %, kW, the car's own limit in kW, kWh added,
     *  pack voltage (0 in records from before it was kept). */
    static final class Session {
        final long start;
        final List<double[]> points = new ArrayList<>();
        Session(long start) { this.start = start; }
        double[] first() { return points.get(0); }
        double[] last() { return points.get(points.size() - 1); }
        double peak() {
            double m = 0;
            for (double[] q : points) m = Math.max(m, q[3]);
            return m;
        }
        /** The car takes at most 11 kW from an AC charger. */
        boolean fast() { return peak() > 12; }
        double hours() { return (last()[1] - first()[1]) / 3.6e6; }
        double added() { return last()[5] - first()[5]; }
    }

    /** A drive to a destination a known distance away. */
    static final class Route {
        double total, startSoc, use, km, kwh, odo;
        final List<double[]> points = new ArrayList<>(); // km, charge %

        double soc() { return points.get(points.size() - 1)[1]; }
        double left() { return Math.max(0, total - km); }
        double predicted() { return startSoc - total * use / usableKwh; }
        /** Starts from the usual figure and leans on this drive's own as it gets longer. */
        double useNow() { return (kwh * 100 + use * 10) / (km + 10); }
        double expected() { return soc() - left() * useNow() / usableKwh; }
    }

    private static History instance;

    private final SharedPreferences prefs;
    private final File energyFile, tyreFile;
    private final List<double[]> bins = new ArrayList<>();  // km, kWh
    private final List<double[]> tyres = new ArrayList<>(); // time, 4 x psi, 4 x deg C
    private double binKm, binKwh;
    private final Trip sinceStart = new Trip(), sinceCharge = new Trip();
    private long savedMs;
    /** For the status light: whether the latest try to store something failed. */
    static volatile boolean saveFailed;

    private static void saved(boolean ok) { saveFailed = !ok; }

    private final List<double[]> charges = new ArrayList<>(); // see Session
    private final List<double[]> parks = new ArrayList<>();   // from, to, % before, % after, kWh lost
    private final List<double[]> pack = new ArrayList<>();    // see packSince
    private final List<double[]> volts = new ArrayList<>();   // time, 12 V battery
    final List<double[]> shutdowns = new ArrayList<>();      // time, Safeguard reason, 12 V reading
    private final File chargeFile, parkFile, routeFile, guardFile, voltFile, packFile;
    private Route route;
    private double loadKw = Double.NaN, stillS;
    private double sumKw, sumLimit, sumVolts;
    private int samples;
    private long chargeStart, sessionSeenMs;
    private boolean parkChecked;
    private long parkCheckMs;

    static synchronized History get(Context c) {
        if (instance == null) instance = new History(c.getApplicationContext());
        return instance;
    }

    private History(Context c) {
        prefs = c.getSharedPreferences("history", Context.MODE_PRIVATE);
        File dir = c.getFilesDir();
        energyFile = new File(dir, "energy.csv");
        tyreFile = new File(dir, "tyres.csv");
        chargeFile = new File(dir, "charges.csv");
        parkFile = new File(dir, "parked.csv");
        routeFile = new File(dir, "route.csv");
        read(energyFile, 2, bins);
        read(tyreFile, 9, tyres);
        read(chargeFile, 7, charges);
        read(parkFile, 5, parks);
        guardFile = new File(dir, "safeguard.csv");
        read(guardFile, 3, shutdowns);
        voltFile = new File(dir, "volts.csv");
        read(voltFile, 2, volts);
        packFile = new File(dir, "battery.csv");
        read(packFile, 8, pack);
        trim(energyFile, bins, KEEP_BINS, false);
        keep(Settings.load(c).keepDays);
        load("charge", sinceCharge);
        if (System.currentTimeMillis() - prefs.getLong("seen", 0) < NEW_TRIP_MS) load("start", sinceStart);
        loadKw = prefs.getFloat("loadKw", Float.NaN);
        if (prefs.contains("routeTotal")) {
            route = new Route();
            route.total = prefs.getFloat("routeTotal", 0);
            route.startSoc = prefs.getFloat("routeSoc", 0);
            route.use = prefs.getFloat("routeUse", (float) TYPICAL_USE);
            route.km = prefs.getFloat("routeKm", 0);
            route.kwh = prefs.getFloat("routeKwh", 0);
            route.odo = prefs.getFloat("routeOdo", Float.NaN);
            read(routeFile, 2, route.points);
            if (route.points.isEmpty()) route.points.add(new double[]{0, route.startSoc});
        }
    }

    /** Made-up history for checking the layout. Touches no files. */
    private History() {
        prefs = null;
        energyFile = tyreFile = chargeFile = parkFile = routeFile = guardFile = voltFile = packFile = null;
    }

    static History demo() {
        History h = new History();
        long now = System.currentTimeMillis();
        for (int s = 0; s < 4; s++) {
            boolean dc = s != 2;
            long start = now - (4 - s) * 60L * 3_600_000;
            double ms = start, kwh = 0;
            for (double soc = dc ? 14 + s * 4 : 38; soc <= (dc ? 82 : 80); soc += 0.5) {
                double limit = soc < 52 ? 228 : soc < 60 ? 190 : soc < 74 ? 150 : 60;
                double kw = dc ? Math.min(limit - 6, s == 3 ? 172 : 138) + 3 * Math.sin(soc) : 6.1;
                h.charges.add(new double[]{start, ms, soc, kw, limit, kwh, 640 + (soc - 20) * 1.5 + kw * 0.12});
                ms += 0.37 / kw * 3.6e6;
                kwh += 0.37;
            }
        }
        double[] lost = {0.3, 0.2, 0.9, 0.1, 0.4, 0.3, 1.6, 0.2, 0.5};
        double[] hours = {11, 9, 38, 5, 13, 10, 62, 8, 12};
        for (int i = 0; i < lost.length; i++) {
            double from = now - (lost.length - i) * 70L * 3_600_000;
            h.parks.add(new double[]{from, from + hours[i] * 3.6e6, 70, 70 - lost[i] / usableKwh * 100, lost[i]});
        }
        for (int i = 0; i < 700; i++) { // a week, driven an hour or so each morning and evening
            double hour = i * 0.24 % 24;
            boolean on = hour > 7 && hour < 8.6 || hour > 18 && hour < 19.5;
            if (on || i % 100 == 0) h.volts.add(new double[]{now - (700 - i) * 864_000.0, on ? 14.1 + 0.1 * Math.sin(i) : i == 400 ? 12.1 : 12.6 - i * 0.0003});
        }
        for (int i = 0; i < 700; i++) {
            double hour = i * 0.24 % 24, warm = Math.max(0, Math.sin(i / 16.0)), cell = 3.95 + 0.16 * Math.sin(i / 70.0);
            if (hour > 7 && hour < 9 || hour > 17 && hour < 21)
                h.pack.add(new double[]{now - (700 - i) * 864_000.0, 27 + 6 * warm, 29 + 9 * warm, cell, cell + 0.02, i < 350 ? 95.6 : 95.4, 277 - 30 * warm, 249 - 70 * warm});
        }
        Trip a = h.sinceStart, b = h.sinceCharge;
        a.km = 38.4; a.kwh = 6.7; a.climate = 0.9; a.regen = 1.3; a.alt0 = 40; a.alt = 160;
        b.km = 96.2; b.kwh = 17.1; b.climate = 2.4; b.regen = 3.6; b.alt0 = 210; b.alt = 160;
        h.loadKw = 1.1;
        Route r = h.route = new Route();
        r.total = 120; r.startSoc = 72; r.use = 17.4; r.km = 46; r.kwh = 9.1;
        for (int k = 0; k <= 46; k++)
            r.points.add(new double[]{k, Math.round((72 - k * 0.267 + 0.6 * Math.sin(k / 6.0)) * 2) / 2.0});
        return h;
    }

    private void load(String key, Trip t) {
        t.km = prefs.getFloat(key + "Km", 0);
        t.kwh = prefs.getFloat(key + "Kwh", 0);
        t.climate = prefs.getFloat(key + "Climate", 0);
        t.regen = prefs.getFloat(key + "Regen", 0);
        t.alt0 = prefs.getFloat(key + "Alt0", Float.NaN);
        t.alt = prefs.getFloat(key + "Alt", Float.NaN);
    }

    private static void store(SharedPreferences.Editor e, String key, Trip t) {
        e.putFloat(key + "Km", (float) t.km).putFloat(key + "Kwh", (float) t.kwh)
                .putFloat(key + "Climate", (float) t.climate).putFloat(key + "Regen", (float) t.regen)
                .putFloat(key + "Alt0", (float) t.alt0).putFloat(key + "Alt", (float) t.alt);
    }

    // ---- recording, from the OBD thread ----

    /** Everything one polling round knows. NaN where the car or GPS has not answered. */
    static final class Sample {
        double kw, kmh, rpm, soc, odo, charged, discharged, altitude;
    }

    synchronized void drive(long now, double dt, Sample s, boolean charging) {
        checkParked(now, s);
        if (now - prefs.getLong("seen", now) > NEW_TRIP_MS) sinceStart.reset();

        // Standing still with the motors stopped, all the battery feeds is climate and electronics.
        boolean still = s.kmh < 1 && Math.abs(s.rpm) < 1;
        stillS = still && !charging ? stillS + dt : 0;
        if (stillS > 3 && s.kw >= 0)
            loadKw = Double.isNaN(loadKw) ? s.kw : loadKw + (s.kw - loadKw) * (1 - Math.exp(-dt / 20));

        if (charging) {
            sinceCharge.reset();
        } else if (s.kmh >= 1 || s.kw > 0) { // power coming in at a standstill is a charger, not driving
            double km = s.kmh * dt / 3600, kwh = s.kw * dt / 3600;
            double climate = still ? kwh : Double.isNaN(loadKw) ? 0 : loadKw * dt / 3600;
            for (Trip t : new Trip[]{sinceStart, sinceCharge}) {
                t.km += km;
                t.kwh += kwh;
                t.climate += climate;
                if (kwh < 0) t.regen -= kwh;
                if (Double.isNaN(s.altitude)) continue;
                if (Double.isNaN(t.alt0)) t.alt0 = t.alt = s.altitude;
                else t.alt += (s.altitude - t.alt) * (1 - Math.exp(-dt / 10));
            }
            binKm += km;
            binKwh += kwh;
            if (binKm >= BIN_KM) {
                double[] b = {binKm, binKwh};
                bins.add(b);
                if (bins.size() > KEEP_BINS) bins.remove(0);
                append(energyFile, b);
                binKm = binKwh = 0;
            }
            if (route != null && route.left() > 0 && !Double.isNaN(s.soc)) {
                route.km += km;
                route.kwh += kwh;
                // The odometer catches road missed while the app was not reading the car.
                if (Double.isNaN(route.odo)) route.odo = s.odo;
                else if (s.odo - route.odo - 1 > route.km) route.km = s.odo - route.odo - 1;
                double[] last = route.points.get(route.points.size() - 1);
                if (route.km - last[0] >= 0.5 || s.soc != last[1] || route.left() == 0) {
                    double[] q = {Math.min(route.km, route.total), s.soc};
                    route.points.add(q);
                    append(routeFile, q);
                }
            }
        }
        if (now - savedMs > 15_000 && parkChecked) {
            savedMs = now;
            SharedPreferences.Editor e = prefs.edit().putLong("seen", now).putFloat("loadKw", (float) loadKw);
            store(e, "start", sinceStart);
            store(e, "charge", sinceCharge);
            if (route != null) e.putFloat("routeKm", (float) route.km).putFloat("routeKwh", (float) route.kwh)
                    .putFloat("routeOdo", (float) route.odo);
            if (!Double.isNaN(s.soc + s.odo + s.charged + s.discharged))
                e.putLong("parkTime", now).putFloat("parkSoc", (float) s.soc).putFloat("parkOdo", (float) s.odo)
                        .putString("parkIn", "" + s.charged).putString("parkOut", "" + s.discharged);
            saved(e.commit()); // unlike apply(), this says whether it worked
        }
    }

    /** Once per start: compares the car's own energy counters with where they stood when it was last awake. */
    private void checkParked(long now, Sample s) {
        if (parkChecked) return;
        if (parkCheckMs == 0) parkCheckMs = now;
        long from = prefs.getLong("parkTime", 0);
        // Give slow readings, and the box's clock, a minute to arrive.
        if ((Double.isNaN(s.soc + s.odo + s.charged + s.discharged) || now < from) && now - parkCheckMs < 60_000) return;
        parkChecked = true;
        if (from == 0 || now - from < PARKED_MS || Double.isNaN(s.soc + s.odo + s.charged + s.discharged)) return;
        double in = s.charged - Double.parseDouble(prefs.getString("parkIn", "0"));
        double out = s.discharged - Double.parseDouble(prefs.getString("parkOut", "0"));
        if (s.odo - prefs.getFloat("parkOdo", 0) >= 1 || in > 0.25 || out < 0) return; // driven or charged meanwhile
        double[] row = {from, now, prefs.getFloat("parkSoc", 0), s.soc, out};
        parks.add(row);
        append(parkFile, row);
    }

    /** One point for every half percent, averaged over it, and at least one every five minutes. */
    synchronized void charge(long now, double kw, double soc, double limit, double added, double volts) {
        if (Double.isNaN(soc)) return;
        double[] last = charges.isEmpty() ? null : charges.get(charges.size() - 1);
        long lastMs = Math.max(sessionSeenMs, last == null ? 0 : (long) last[1]);
        if (chargeStart == 0 || now - sessionSeenMs > SAME_CHARGE_MS) {
            boolean resume = last != null && now - lastMs < SAME_CHARGE_MS;
            chargeStart = resume ? (long) last[0] : now;
            sumKw = sumLimit = sumVolts = samples = 0;
        }
        sessionSeenMs = now;
        sumKw += kw;
        sumLimit += Double.isNaN(limit) ? 0 : limit;
        sumVolts += Double.isNaN(volts) ? 0 : volts;
        samples++;
        boolean first = last == null || last[0] != chargeStart;
        if (first ? now - chargeStart < 20_000 : soc == last[2] && now - last[1] < 300_000) return;
        double[] row = {chargeStart, now, soc, sumKw / samples, sumLimit / samples, added, sumVolts / samples};
        charges.add(row);
        append(chargeFile, row);
        sumKw = sumLimit = sumVolts = samples = 0;
    }

    /** One reading a minute on the move, one every ten minutes parked. */
    synchronized void tyres(long now, double[] psiAndTemp, boolean moving) {
        long last = tyres.isEmpty() ? 0 : (long) tyres.get(tyres.size() - 1)[0];
        if (now - last < (moving ? 60_000 : 600_000)) return;
        double[] row = new double[9];
        row[0] = now;
        for (int i = 0; i < 8; i++) {
            if (Double.isNaN(psiAndTemp[i])) return;
            row[i + 1] = psiAndTemp[i];
        }
        tyres.add(row);
        append(tyreFile, row);
    }

    /** One row a minute in use or charging, one every ten minutes standing still. */
    synchronized void pack(long now, boolean busy, double... seven) {
        if (!pack.isEmpty() && now - pack.get(pack.size() - 1)[0] < (busy ? 60_000 : 600_000)) return;
        double[] row = new double[8];
        row[0] = now;
        for (int i = 0; i < 7; i++) {
            if (Double.isNaN(seven[i])) return;
            row[i + 1] = seven[i];
        }
        if (row[5] <= 0 || row[5] > 100 || row[3] < 1 || row[4] > 5) return; // not real readings
        pack.add(row);
        append(packFile, row);
    }

    /** One reading a minute, and at once when it jumps, so a dip is not missed. */
    synchronized void volts(long now, double v) {
        if (!(v > 5 && v < 20)) return; // the car's "no reading" codes lie outside this
        double[] last = volts.isEmpty() ? null : volts.get(volts.size() - 1);
        if (last != null && now - last[0] < 60_000 && Math.abs(v - last[1]) < 0.3) return;
        double[] row = {now, v};
        volts.add(row);
        append(voltFile, row);
    }

    // ---- destination, from the screen ----

    synchronized void startRoute(double km, double soc, double odo) {
        Route r = new Route();
        r.total = km;
        r.startSoc = soc;
        r.odo = odo;
        double usual = past(50).average();
        r.use = usual > 1 ? usual : TYPICAL_USE;
        r.points.add(new double[]{0, soc});
        route = r;
        prefs.edit().putFloat("routeTotal", (float) km).putFloat("routeSoc", (float) soc).putFloat("routeUse", (float) r.use)
                .putFloat("routeKm", 0).putFloat("routeKwh", 0).putFloat("routeOdo", (float) odo).apply();
        routeFile.delete();
        append(routeFile, r.points.get(0));
    }

    synchronized void endRoute() {
        route = null;
        prefs.edit().remove("routeTotal").apply();
        routeFile.delete();
    }

    // ---- reading, from the screen ----

    synchronized Trip trip(boolean charge) {
        return (charge ? sinceCharge : sinceStart).copy();
    }

    /** A copy safe to draw from, or null when no destination is set. */
    synchronized Route route() {
        if (route == null) return null;
        Route r = new Route();
        r.total = route.total; r.startSoc = route.startSoc; r.use = route.use;
        r.km = route.km; r.kwh = route.kwh; r.odo = route.odo;
        r.points.addAll(route.points);
        return r;
    }

    /** Newest first. */
    synchronized List<Session> sessions(int max) {
        List<Session> out = new ArrayList<>();
        for (int i = charges.size() - 1; i >= 0; i--) {
            double[] q = charges.get(i);
            Session s = out.isEmpty() ? null : out.get(out.size() - 1);
            if (s == null || s.start != (long) q[0]) {
                if (out.size() == max) break;
                out.add(s = new Session((long) q[0]));
            }
            s.points.add(0, q);
        }
        return out;
    }

    synchronized List<double[]> parks(int max) {
        return new ArrayList<>(parks.subList(Math.max(0, parks.size() - max), parks.size()));
    }

    synchronized double loadKw() { return loadKw; }

    /** Totals over the last stretch of road. */
    synchronized Trip past(double km) {
        Trip t = new Trip();
        t.km = binKm;
        t.kwh = binKwh;
        for (int i = bins.size() - 1; i >= 0 && t.km < km; i--) {
            t.km += bins.get(i)[0];
            t.kwh += bins.get(i)[1];
        }
        return t;
    }

    /** kWh/100 km in n equal stretches, oldest first; NaN where nothing is recorded yet. */
    synchronized double[] series(double km, int n) {
        double[] d = new double[n], e = new double[n], out = new double[n];
        double pos = 0;
        for (int i = bins.size() - 1; i >= 0 && pos < km; i--) {
            double[] b = bins.get(i);
            int k = n - 1 - (int) Math.min(n - 1, (pos + b[0] / 2) / km * n);
            d[k] += b[0];
            e[k] += b[1];
            pos += b[0];
        }
        for (int k = 0; k < n; k++) out[k] = d[k] > 0 ? e[k] / d[k] * 100 : Double.NaN;
        return out;
    }

    /** Tyre rows since a time, averaged into at most n steps. */
    synchronized List<double[]> tyresSince(long from, long now, int n) { return steps(tyres, from, now, n); }

    /** Battery rows since a time: time, pack lowest and highest deg C, lowest and highest cell V, health %, kW allowed out and in. */
    synchronized List<double[]> packSince(long from, long now, int n) { return steps(pack, from, now, n); }

    private static List<double[]> steps(List<double[]> rows, long from, long now, int n) {
        List<double[]> out = new ArrayList<>();
        int count = 0;
        long slot = -1;
        for (double[] t : rows) {
            if (t[0] < from) continue;
            long s = (long) ((t[0] - from) * n / Math.max(1, now - from));
            if (s != slot) {
                out.add(t.clone());
                slot = s;
                count = 1;
                continue;
            }
            double[] r = out.get(out.size() - 1);
            count++;
            for (int i = 0; i < r.length; i++) r[i] += (t[i] - r[i]) / count;
        }
        return out;
    }

    static final double VOLTS_GOOD = 12.8, VOLTS_LOW = 12.2;

    static final class VoltStats {
        /** Recorded time at each level: good, fair, low. */
        final double[] ms = new double[3];
        double lowest = Double.NaN, highest = Double.NaN, running = Double.NaN;
        /** The first reading after the latest stop of an hour or more. */
        double afterParking = Double.NaN;
        double share(int i) { return ms[i] / Math.max(1, ms[0] + ms[1] + ms[2]) * 100; }
    }

    static int voltLevel(double v) { return v >= VOLTS_GOOD - 0.001 ? 0 : v >= VOLTS_LOW - 0.001 ? 1 : 2; }

    synchronized VoltStats voltStats(long from) {
        VoltStats s = new VoltStats();
        double sum = 0;
        for (int i = 0; i < volts.size(); i++) {
            double[] q = volts.get(i);
            if (q[0] < from) continue;
            if (!(q[1] >= s.lowest)) s.lowest = q[1];
            if (!(q[1] <= s.highest)) s.highest = q[1];
            double next = i + 1 < volts.size() ? volts.get(i + 1)[0] - q[0] : 60_000;
            double ms = next > 180_000 ? 60_000 : next; // a longer gap was not recorded, so it does not count
            int level = voltLevel(q[1]);
            s.ms[level] += ms;
            if (level == 0) sum += q[1] * ms;
            if (i > 0 && q[0] - volts.get(i - 1)[0] >= PARKED_MS) s.afterParking = q[1];
        }
        if (s.ms[0] > 0) s.running = sum / s.ms[0];
        return s;
    }

    /** 12 V readings since a time in at most n steps: time, average, lowest, highest. */
    synchronized List<double[]> voltsSince(long from, long now, int n) {
        List<double[]> out = new ArrayList<>();
        long slot = -1;
        int count = 0;
        for (double[] q : volts) {
            if (q[0] < from) continue;
            long s = (long) ((q[0] - from) * n / Math.max(1, now - from));
            if (s != slot) {
                out.add(new double[]{q[0], q[1], q[1], q[1]});
                slot = s;
                count = 1;
                continue;
            }
            double[] r = out.get(out.size() - 1);
            count++;
            r[0] += (q[0] - r[0]) / count;
            r[1] += (q[1] - r[1]) / count;
            r[2] = Math.min(r[2], q[1]);
            r[3] = Math.max(r[3], q[1]);
        }
        return out;
    }

    // ---- how long to keep, backup and restore ----

    /** Drops dated records older than this. Energy use is kept by distance instead: the last 200 km. */
    synchronized void keep(int days) {
        long oldest = System.currentTimeMillis() - days * 86_400_000L;
        trim(tyreFile, tyres, KEEP_ROWS, tyres.removeIf(r -> r[0] < oldest));
        trim(chargeFile, charges, KEEP_ROWS, charges.removeIf(r -> r[0] < oldest));
        trim(parkFile, parks, KEEP_ROWS, parks.removeIf(r -> r[1] < oldest));
        trim(packFile, pack, KEEP_ROWS, pack.removeIf(r -> r[0] < oldest));
        trim(voltFile, volts, KEEP_ROWS, volts.removeIf(r -> r[0] < oldest));
        trim(guardFile, shutdowns, 200, shutdowns.removeIf(r -> r[0] < oldest));
    }

    /** How many dated records are older than this. */
    synchronized int olderThan(int days) {
        long oldest = System.currentTimeMillis() - days * 86_400_000L;
        int n = 0;
        for (double[] r : tyres) if (r[0] < oldest) n++;
        for (double[] r : charges) if (r[0] < oldest) n++;
        for (double[] r : volts) if (r[0] < oldest) n++;
        for (double[] r : pack) if (r[0] < oldest) n++;
        for (double[] r : parks) if (r[1] < oldest) n++;
        return n;
    }

    /** What is stored: charging sessions, tyre readings, parked records, days since the oldest, bytes. */
    synchronized long[] stored() {
        int sessions = 0;
        double start = 0;
        for (double[] r : charges) if (r[0] != start) { start = r[0]; sessions++; }
        double first = System.currentTimeMillis();
        for (List<double[]> l : new List[]{tyres, charges, parks, volts, pack}) if (!l.isEmpty()) first = Math.min(first, l.get(0)[0]);
        return new long[]{sessions, tyres.size(), parks.size(), (long) ((System.currentTimeMillis() - first) / 86_400_000L),
                energyFile.length() + tyreFile.length() + chargeFile.length() + parkFile.length() + guardFile.length() + voltFile.length() + packFile.length()};
    }

    private static final String[] NAMES = {"energy.csv", "tyres.csv", "charges.csv", "parked.csv", "safeguard.csv", "volts.csv", "battery.csv"};
    private static final int[] WIDTHS = {2, 9, 7, 5, 3, 2, 8};
    /** The column holding the time of each row; energy has none. */
    private static final int[] TIMES = {-1, 0, 1, 0, 0, 0, 0};

    private List<double[]> rows(int i) { return i == 0 ? bins : i == 1 ? tyres : i == 2 ? charges : i == 3 ? parks : i == 4 ? shutdowns : i == 5 ? volts : pack; }

    private File file(int i) { return i == 0 ? energyFile : i == 1 ? tyreFile : i == 2 ? chargeFile : i == 3 ? parkFile : i == 4 ? guardFile : i == 5 ? voltFile : packFile; }

    /** Graph data only: no position, upload address or paired phones. */
    synchronized void backup(OutputStream to) throws IOException {
        try (ZipOutputStream z = new ZipOutputStream(to)) {
            for (int i = 0; i < NAMES.length; i++) {
                z.putNextEntry(new ZipEntry(NAMES[i]));
                for (double[] r : rows(i)) z.write(line(r).getBytes(StandardCharsets.UTF_8));
                z.closeEntry();
            }
        }
    }

    /** Adds what a backup holds to what is here. Nothing is deleted and nothing is added twice. Returns the rows added. */
    int restore(InputStream from) throws IOException {
        List<List<double[]>> got = new ArrayList<>();
        for (String n : NAMES) got.add(new ArrayList<>());
        boolean any = false;
        long size = 0;
        try (ZipInputStream z = new ZipInputStream(from)) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                int i = Arrays.asList(NAMES).indexOf(e.getName());
                if (i < 0) continue;
                any = true;
                BufferedReader r = new BufferedReader(new InputStreamReader(z, StandardCharsets.UTF_8));
                for (String s; (s = r.readLine()) != null; ) {
                    if ((size += s.length()) > 40_000_000) throw new IOException("the file is too large");
                    double[] row = parse(s, WIDTHS[i]);
                    if (row != null) got.get(i).add(row);
                }
            }
        }
        if (!any) throw new IOException("this is not a myKiasuEV backup");
        synchronized (this) {
            int added = 0;
            for (int i = 0; i < NAMES.length; i++) {
                List<double[]> have = rows(i), more = got.get(i);
                Set<String> seen = new HashSet<>();
                for (double[] r : have) seen.add(line(r));
                int before = have.size();
                if (i == 0) {
                    // Undated, so only whole: road driven before what is here, unless it is already part of it.
                    if (more.isEmpty() || seen.contains(line(more.get(more.size() - 1)))) continue;
                    have.addAll(0, more);
                } else {
                    for (double[] r : more) if (seen.add(line(r))) have.add(r);
                    final int t = TIMES[i];
                    have.sort((a, b) -> Double.compare(a[t], b[t]));
                }
                added += have.size() - before;
                trim(file(i), have, i == 0 ? KEEP_BINS : KEEP_ROWS, true);
            }
            return added;
        }
    }

    // ---- files ----

    private static String line(double[] row) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < row.length; i++)
            b.append(i == 0 ? "" : ",").append(row[i] > 1e9 ? String.format(Locale.ROOT, "%.0f", row[i])
                    : String.format(Locale.ROOT, "%.5f", row[i]));
        return b.append('\n').toString();
    }

    synchronized void shutdown(long now, int reason, double volts) {
        double[] row = {now, reason, Double.isNaN(volts) ? 0 : volts};
        shutdowns.add(row);
        append(guardFile, row);
    }

    private static void append(File f, double[] row) {
        try (FileWriter w = new FileWriter(f, true)) {
            w.write(line(row));
            w.flush();
            saved(true);
        } catch (IOException e) {
            saved(false);
            ObdService.log("WRN", "history not saved: " + e.getMessage());
        }
    }

    private static void read(File f, int width, List<double[]> into) {
        if (!f.exists()) return;
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            for (String s; (s = r.readLine()) != null; ) {
                double[] row = parse(s, width);
                if (row != null) into.add(row);
            }
        } catch (IOException e) {
            ObdService.log("WRN", "history not read: " + e.getMessage());
        }
    }

    /** Null for a line cut short by power-off, or not a record at all. */
    private static double[] parse(String s, int width) {
        String[] p = s.split(",");
        boolean old = width == 7 && p.length == 6; // a charge record without the voltage
        if (p.length != width && !old) return null;
        try {
            double[] row = new double[width];
            for (int i = 0; i < p.length; i++) {
                row[i] = Double.parseDouble(p[i]);
                if (Double.isNaN(row[i]) || Double.isInfinite(row[i])) return null;
            }
            return row;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static void trim(File f, List<double[]> rows, int keep, boolean changed) {
        if (rows.size() <= keep && !changed) return;
        if (rows.size() > keep) rows.subList(0, rows.size() - keep).clear();
        File tmp = new File(f.getPath() + ".tmp");
        try (FileWriter w = new FileWriter(tmp)) {
            for (double[] r : rows) w.write(line(r));
            w.close();
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            ObdService.log("WRN", "history not saved: " + e.getMessage());
        }
    }
}
