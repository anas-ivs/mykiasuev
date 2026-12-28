package my.kiasuev;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * A small read-only web page for phones on the same Wi-Fi. A phone joins by scanning a one-time code on the
 * car's screen and being allowed there. Never sends the position, the locks or the upload address.
 */
final class PhoneServer {
    static final int PORT = 8765;
    static final int MAX_PHONES = 6;
    private static final long CODE_MS = 120_000, ASK_MS = 60_000;

    static final class Phone {
        String id, name, hash;
        volatile long seenMs; // since start only
    }

    static final class Pending {
        String id, name, token;
        boolean denied;
        long until;
    }

    private static PhoneServer instance;

    private final Context context;
    private final SharedPreferences prefs;
    private final SecureRandom random = new SecureRandom();
    private final List<Phone> phones = new ArrayList<>();
    private ServerSocket socket;
    private ThreadPoolExecutor pool;
    private String code;
    private long codeUntil;
    private int wrong;
    private Pending pending;
    volatile String error = "";

    static synchronized PhoneServer get(Context c) {
        if (instance == null) instance = new PhoneServer(c.getApplicationContext());
        return instance;
    }

    private PhoneServer(Context c) {
        context = c;
        prefs = c.getSharedPreferences("phones", Context.MODE_PRIVATE);
        for (String id : prefs.getAll().keySet()) {
            String[] v = prefs.getString(id, "").split("\\|", 2);
            if (v.length != 2) continue;
            Phone p = new Phone();
            p.id = id; p.hash = v[0]; p.name = v[1];
            phones.add(p);
        }
    }

    // ---- on and off ----

    synchronized void start() {
        if (socket != null) return;
        try {
            final ServerSocket s = new ServerSocket();
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(PORT), 16);
            socket = s;
            pool = new ThreadPoolExecutor(3, 3, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(12));
            pool.allowCoreThreadTimeOut(true);
            new Thread(() -> accept(s, pool), "phone-server").start();
            error = "";
            ObdService.log("phone view on, port " + PORT);
        } catch (IOException e) {
            error = "Could not start: " + e.getMessage();
            ObdService.log("WRN", "phone view: " + e.getMessage());
        }
    }

    synchronized void stop() {
        if (socket == null) return;
        try { socket.close(); } catch (IOException ignored) { }
        pool.shutdownNow();
        socket = null;
        code = null;
        pending = null;
        ObdService.log("phone view off");
    }

    synchronized boolean running() { return socket != null; }

    private void accept(ServerSocket s, ThreadPoolExecutor workers) {
        while (!s.isClosed()) {
            try {
                Socket c = s.accept();
                try {
                    workers.execute(() -> serve(c));
                } catch (RejectedExecutionException e) {
                    c.close();
                }
            } catch (IOException e) {
                if (!s.isClosed()) SystemClock.sleep(200);
            }
        }
    }

    /** This box's address on Wi-Fi, its own hotspot or a cable, or null. Never the mobile network. */
    static InetAddress address() {
        InetAddress best = null;
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || !n.getName().matches("(wlan|swlan|ap|softap|eth)\\d*")) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses()))
                    if (a instanceof Inet4Address && a.isSiteLocalAddress() && (best == null || n.getName().startsWith("wlan"))) best = a;
            }
        } catch (IOException ignored) { }
        return best;
    }

    // ---- pairing ----

    /** Starts a new one-time code. Any earlier one stops working. */
    synchronized void newCode() {
        code = secret(16);
        codeUntil = SystemClock.elapsedRealtime() + CODE_MS;
        wrong = 0;
    }

    /** The address to show as a QR code, or null. The code follows a # so it never appears in a request line. */
    synchronized String link() {
        InetAddress a = address();
        if (code == null || a == null || codeLeft() <= 0) return null;
        return "http://" + a.getHostAddress() + ":" + PORT + "/#" + code;
    }

    synchronized long codeLeft() { return code == null ? 0 : Math.max(0, codeUntil - SystemClock.elapsedRealtime()); }

    /** The phone waiting for an answer on the car's screen, or null. */
    synchronized Pending asking() {
        if (pending != null && SystemClock.elapsedRealtime() > pending.until) pending = null;
        return pending == null || pending.denied || pending.token != null ? null : pending;
    }

    synchronized void answer(Pending asked, boolean allow) {
        if (asked != asking()) return;
        if (!allow || phones.size() >= MAX_PHONES) {
            asked.denied = true;
            return;
        }
        Phone p = new Phone();
        p.id = asked.id;
        p.name = asked.name;
        asked.token = secret(32);
        p.hash = hash(asked.token);
        phones.add(p);
        prefs.edit().putString(p.id, p.hash + "|" + p.name).apply();
        asked.until = SystemClock.elapsedRealtime() + ASK_MS; // time to collect it
        ObdService.log("phone allowed: " + p.name);
    }

    synchronized List<Phone> phones() { return new ArrayList<>(phones); }

    synchronized void remove(Phone p) {
        phones.remove(p);
        prefs.edit().remove(p.id).apply();
        ObdService.log("phone removed: " + p.name);
    }

    private synchronized String ask(String given, String name) {
        if (codeLeft() <= 0 || pending != null && asking() != null) return null;
        if (!same(code, given)) {
            if (++wrong >= 5) code = null;
            return null;
        }
        code = null;
        pending = new Pending();
        pending.id = secret(16);
        name = name.replaceAll("[^A-Za-z0-9 .'-]", "").trim();
        pending.name = name.isEmpty() ? "Phone" : name.substring(0, Math.min(24, name.length()));
        pending.until = SystemClock.elapsedRealtime() + ASK_MS;
        return pending.id;
    }

    private synchronized String waiting(String id) {
        asking(); // drops one that has run out
        if (pending == null || !same(pending.id, id)) return "{\"state\":\"expired\"}";
        if (pending.denied) {
            pending = null;
            return "{\"state\":\"denied\"}";
        }
        if (pending.token == null) return "{\"state\":\"waiting\"}";
        String t = pending.token;
        pending = null;
        return "{\"state\":\"ok\",\"token\":\"" + t + "\"}";
    }

    private synchronized boolean known(String token) {
        if (token == null) return false;
        String h = hash(token);
        Phone hit = null;
        for (Phone p : phones) if (same(p.hash, h)) hit = p;
        if (hit != null) hit.seenMs = SystemClock.elapsedRealtime();
        return hit != null;
    }

    private String secret(int bytes) {
        byte[] b = new byte[bytes];
        random.nextBytes(b);
        return Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    private static boolean same(String a, String b) {
        return a != null && b != null && MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private static String hash(String s) {
        try {
            return Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)),
                    Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- web ----

    private void serve(Socket c) {
        try (Socket s = c) {
            s.setSoTimeout(4000);
            // Local callers only, and only through the box's own local address, not the mobile network.
            InetAddress mine = address();
            if (!(s.getInetAddress().isSiteLocalAddress()) || mine == null || !mine.equals(s.getLocalAddress())) return;
            InputStream in = s.getInputStream();
            String head = head(in);
            if (head == null) return;
            String[] lines = head.split("\r\n"), first = lines[0].split(" ");
            if (first.length != 3) return;
            String token = null;
            int length = 0;
            for (String l : lines) {
                String low = l.toLowerCase(Locale.ROOT);
                if (low.startsWith("authorization: bearer ")) token = l.substring(22).trim();
                if (low.startsWith("content-length:")) {
                    try { length = Integer.parseInt(l.substring(15).trim()); } catch (NumberFormatException e) { return; }
                }
            }
            if (length < 0 || length > 1024) return;
            byte[] body = new byte[length];
            for (int n = 0; n < length; ) {
                int r = in.read(body, n, length - n);
                if (r < 0) return;
                n += r;
            }
            OutputStream out = s.getOutputStream();
            String form = new String(body, StandardCharsets.UTF_8), route = first[0] + " " + first[1];
            switch (route) {
                case "GET /": reply(out, "200 OK", "text/html; charset=utf-8", asset("phone.html")); break;
                case "GET /sans-Regular.ttf":
                case "GET /sans-SemiBold.ttf": reply(out, "200 OK", "font/ttf", asset(first[1].substring(1))); break;
                case "POST /pair": {
                    String id = ask(field(form, "code"), field(form, "name"));
                    json(out, id == null ? "403 Forbidden" : "200 OK", id == null ? "{}" : "{\"id\":\"" + id + "\"}");
                    break;
                }
                case "POST /wait": json(out, "200 OK", waiting(field(form, "id"))); break;
                case "GET /live":
                case "GET /curve":
                    if (!known(token)) json(out, "401 Unauthorized", "{}");
                    else json(out, "200 OK", first[1].equals("/live") ? live() : curve());
                    break;
                default: json(out, "404 Not Found", "{}");
            }
        } catch (IOException | RuntimeException ignored) {
            // A phone that went away, or something that is not a browser.
        }
    }

    private static String head(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int end = 0;
        while (end < 4) {
            int x = in.read();
            if (x < 0 || b.size() > 8192) return null;
            b.write(x);
            end = x == (end % 2 == 0 ? '\r' : '\n') ? end + 1 : x == '\r' ? 1 : 0;
        }
        return b.toString("UTF-8");
    }

    private static String field(String form, String name) throws IOException {
        for (String p : form.split("&"))
            if (p.startsWith(name + "=")) return URLDecoder.decode(p.substring(name.length() + 1), "UTF-8");
        return "";
    }

    private byte[] asset(String name) throws IOException {
        try (InputStream in = context.getAssets().open(name)) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
            return b.toByteArray();
        }
    }

    private static void json(OutputStream out, String status, String s) throws IOException {
        reply(out, status, "application/json", s.getBytes(StandardCharsets.UTF_8));
    }

    private static void reply(OutputStream out, String status, String type, byte[] body) throws IOException {
        out.write(("HTTP/1.1 " + status + "\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length
                + "\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\nReferrer-Policy: no-referrer"
                + "\r\nContent-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'; font-src 'self'; base-uri 'none'; form-action 'none'"
                + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(body);
        out.flush();
    }

    // ---- what a phone may see ----

    private static final class Json {
        final StringBuilder b = new StringBuilder("{");
        Json raw(String k, String v) {
            if (b.length() > 1) b.append(',');
            b.append('"').append(k).append("\":").append(v);
            return this;
        }
        Json put(String k, double v) { return raw(k, num(v)); }
        Json put(String k, String v) { return raw(k, "\"" + v.replace("\\", "").replace("\"", "") + "\""); }
        Json put(String k, boolean v) { return raw(k, "" + v); }
        static String num(double v) {
            return Double.isNaN(v) || Double.isInfinite(v) ? "null" : String.format(Locale.ROOT, "%.3f", v);
        }
        @Override public String toString() { return b + "}"; }
    }

    private String live() {
        Settings set = Settings.load(context);
        double soc = ObdService.latest("000_State of Charge Display"), kw = ObdService.latest("000_Battery Power");
        long age = ObdService.age("000_Battery Current");
        boolean fresh = ObdService.connected && ObdService.carAnswering && age < 15_000;
        Json j = new Json().put("state", fresh ? "live" : ObdService.status.equals("Car asleep") ? "asleep" : "connecting");
        j.raw("age", age == Long.MAX_VALUE ? "null" : "" + age);
        j.put("soc", soc).put("kw", kw).put("charging", ObdService.charging).put("fast", ObdService.fastCharging);
        j.put("added", ObdService.energyAdded);
        j.put("volts", ObdService.latest("000_Battery DC Voltage")).put("amps", ObdService.latest("000_Battery Current"));
        j.put("aux", ObdService.latest("000_Auxillary Battery Voltage")).put("soh", ObdService.latest("000_State of Health"));
        j.put("tmin", ObdService.latest("000_Battery Min Temperature")).put("tmax", ObdService.latest("000_Battery Max Temperature"));
        j.put("outside", ObdService.latest("001_Outdoor Temperature")).put("cabin", ObdService.latest("001_Indoor Temperature"));
        StringBuilder psi = new StringBuilder("["), deg = new StringBuilder("[");
        for (int i = 0; i < 4; i++) {
            psi.append(i > 0 ? "," : "").append(Json.num(ObdService.latest("001_Tire Pressure " + ClusterView.TYRE[i])));
            deg.append(i > 0 ? "," : "").append(Json.num(ObdService.latest("001_Tire Temperature " + ClusterView.TYRE[i])));
        }
        j.raw("psi", psi + "]").raw("tyreTemp", deg + "]");
        StringBuilder locks = new StringBuilder("[");
        for (String door : new String[]{"Driver", "Passenger", "Rear Driver Side", "Rear Passenger Side"})
            locks.append(locks.length() > 1 ? "," : "").append(Json.num(ObdService.latest("002_Lock " + door)));
        j.put("gear", ObdService.latest("002_Gear")).raw("locks", locks + "]");
        return j.put("uTyre", set.tyre).put("uTemp", set.temp).put("uPower", set.power).toString();
    }

    /** The latest charge: battery %, kW and time of each point. */
    private String curve() {
        List<History.Session> s = History.get(context).sessions(1);
        StringBuilder b = new StringBuilder("{\"points\":[");
        if (!s.isEmpty()) {
            boolean first = true;
            for (double[] q : s.get(0).points) {
                b.append(first ? "" : ",").append(String.format(Locale.ROOT, "[%.1f,%.2f,%.0f]", q[2], q[3], q[1]));
                first = false;
            }
        }
        return b.append("]}").toString();
    }
}
