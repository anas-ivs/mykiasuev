package my.kiasuev;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Loads a Torque-style extended PID file: Name,ShortName,ModeAndPID,Equation,Min,Max,Units,Header */
final class PidTemplate {

    static final class Pid {
        String name;       // full name, used by val{...}
        String label;      // name without the leading sort prefix
        String shortName;
        String request;    // e.g. 220101, empty for calculated values
        String header;     // e.g. 7E4, empty for calculated values
        String unit;
        Expr equation;
        boolean cell;

        boolean coded() { return unit.equals("onoff") || unit.equals("lock") || unit.equals("gear"); }

        /** Words for values that are codes rather than amounts. */
        String text(double v) {
            if (Double.isNaN(v)) return "?";
            int i = (int) v;
            switch (unit) {
                case "onoff": return i == 1 ? "ON" : "OFF";
                case "lock": return i == 1 ? "LOCKED" : "UNLOCKED";
                case "gear": return i == 0 ? "P" : i == 5 ? "D" : i == 6 ? "N" : i == 7 ? "R" : "code " + i;
                default: return "" + v;
            }
        }
    }

    /** One request to the car and every value decoded from its reply. */
    static final class Request {
        String header;
        String request;
        final List<Pid> pids = new ArrayList<>();
        long intervalMs;
        long lastRunMs;
        long lastOkMs;
        String lastError = "";
        int okCount;
        int failCount;
        /** Bytes of the reply that come before variable A (the echoed mode and PID). */
        int offset() { return request.length() / 2; }
        /** Body and gear readings: nice to have, never proof that the high-voltage side is awake. */
        boolean extra() { return header.equals("770") || header.equals("7E2"); }
        String key() { return header + ":" + request; }
    }

    final List<Pid> pids = new ArrayList<>();
    final List<Request> requests = new ArrayList<>();
    final List<Pid> calculated = new ArrayList<>();

    static PidTemplate load(InputStream in) throws IOException {
        PidTemplate t = new PidTemplate();
        Map<String, Request> byKey = new LinkedHashMap<>();
        BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        String line;
        while ((line = r.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("~") || line.startsWith("#")) continue;
            String[] f = line.split(",", -1);
            if (f.length < 4) continue;
            for (int i = 0; i < f.length; i++) f[i] = unquote(f[i]);
            if (f[0].equalsIgnoreCase("Name")) continue;

            Pid p = new Pid();
            p.name = f[0];
            p.label = f[0].replaceFirst("^(\\d{3}_|!_)", "");
            p.shortName = f[1];
            p.request = f[2].toUpperCase(Locale.ROOT).replace("0X", "");
            p.equation = new Expr(f[3]);
            p.unit = f.length > 6 ? f[6] : "";
            p.header = f.length > 7 ? f[7].toUpperCase(Locale.ROOT) : "";
            p.cell = p.name.matches(".*Cell Voltage \\d+$");
            t.pids.add(p);

            boolean usesBytes = !p.request.isEmpty() && !p.header.isEmpty();
            if (!usesBytes) {
                t.calculated.add(p);
                continue;
            }
            String key = p.header + ":" + p.request;
            Request q = byKey.get(key);
            if (q == null) {
                q = new Request();
                q.header = p.header;
                q.request = p.request;
                byKey.put(key, q);
                t.requests.add(q);
            }
            q.pids.add(p);
        }
        for (Request q : t.requests) {
            boolean allCells = true;
            for (Pid p : q.pids) allCells &= p.cell;
            if (allCells) q.intervalMs = 10_000;            // cell voltages change slowly
            else if (q.header.equals("7A0")) q.intervalMs = 20_000;  // tyres
            else if (q.header.equals("7C6")) q.intervalMs = 60_000;  // odometer
            else if (q.header.equals("770")) q.intervalMs = 10_000;  // ignition and locks
            else if (q.header.equals("7E2")) q.intervalMs = 3_000;   // gear
            else q.intervalMs = 0;                           // every cycle
        }
        return t;
    }

    private static String unquote(String s) {
        s = s.trim();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) s = s.substring(1, s.length() - 1);
        return s.trim();
    }
}
