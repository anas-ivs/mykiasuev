package my.kiasuev;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

import java.io.IOException;
import java.io.FileDescriptor;
import java.io.PrintWriter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Keeps the adapter connected and polls every request in the PID template in a loop. */
public final class ObdService extends Service {
    private static final String CHANNEL = "obd";

    // ---- state shared with the screen (same process) ----
    static volatile PidTemplate template;
    static final ConcurrentHashMap<String, double[]> values = new ConcurrentHashMap<>(); // name -> {value, time}
    static volatile String status = "Stopped";
    static volatile boolean connected;
    static volatile boolean running;
    static volatile String adapterInfo = "";
    static volatile String adapterVolts = "";
    static volatile long cycleMs;
    static volatile int cycles;
    static volatile int reconnects;
    static volatile long connectedSinceMs;

    /** True while the car itself is replying, not only the adapter. */
    static volatile boolean carAnswering;
    static volatile boolean charging, fastCharging;
    static volatile double energyAdded;              // kWh into the pack this charging session
    static volatile double chargeKw = Double.NaN;    // smoothed, to tell AC from DC
    static volatile double consumption = Double.NaN; // kWh/100 km, smoothed; NaN when not moving

    static final class LogLine {
        final long time = System.currentTimeMillis();
        final String dir, msg;
        LogLine(String d, String m) { dir = d; msg = m; }
    }

    private static final ArrayDeque<LogLine> logLines = new ArrayDeque<>();

    static void log(String msg) { log("INF", msg); }

    static void log(String dir, String msg) {
        synchronized (logLines) {
            logLines.addLast(new LogLine(dir, msg));
            while (logLines.size() > 400) logLines.removeFirst();
        }
    }

    static List<LogLine> lastLog(int n) {
        synchronized (logLines) {
            List<LogLine> all = new ArrayList<>(logLines);
            return new ArrayList<>(all.subList(Math.max(0, all.size() - n), all.size()));
        }
    }

    static void clearLog() {
        synchronized (logLines) { logLines.clear(); }
    }

    static long age(String name) {
        double[] v = values.get(name);
        return v == null ? Long.MAX_VALUE : System.currentTimeMillis() - (long) v[1];
    }

    static PidTemplate template(Context c) {
        PidTemplate t = template;
        if (t == null) {
            try {
                t = PidTemplate.load(c.getAssets().open("pids.csv"));
            } catch (IOException e) {
                t = new PidTemplate();
                log("could not read pids.csv: " + e.getMessage());
            }
            template = t;
        }
        return t;
    }

    static final Safeguard guard = new Safeguard();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable guardTick = this::checkGuard;

    /** Once a second, apart from the worker: that one can be stuck waiting for the adapter. */
    private void checkGuard() {
        if (!running) return;
        Settings set = Settings.load(this);
        if (set.phone()) {
            boolean chosen = Adapters.get(this).address() != null;
            // With its screen off a phone sleeps between readings, unless asked not to. The guard ends it with the drive.
            hold(connected || chosen && set.guard.on);
            if (!chosen) { // nothing is plugged in that could keep a car awake
                guard.reset();
                main.postDelayed(guardTick, 1000);
                return;
            }
        }
        Safeguard.Input in = new Safeguard.Input();
        in.connected = connected;
        in.charging = charging;
        in.ageMs = age("000_Battery Current");
        in.capacitor = latest("000_Inverter Capacitor Voltage");
        in.amps = latest("000_Battery Current");
        in.ignitionOff = age("002_Ignition") < 60_000 && latest("002_Ignition") == 0;
        in.rpm = Math.max(Math.abs(latest("000_Drive Motor Speed 1")), Math.abs(latest("000_Drive Motor Speed 2")));
        in.kmh = age("001_Real Vehicle Speed") < 15_000 ? latest("001_Real Vehicle Speed") : 0;
        in.aux = latest("000_Auxillary Battery Voltage");
        long now = SystemClock.elapsedRealtime();
        if (now - Uploader.gpsKmhMs < 15_000) in.gpsKmh = Uploader.gpsKmh;
        if (guard.step(now, in, set.guard)) shutDown();
        else main.postDelayed(guardTick, 1000);
    }

    /** Lets go of everything: adapter, GPS, uploads and the screen. Opening the app or a power-on starts it again. */
    private void shutDown() {
        log("safeguard: " + Safeguard.WHY[guard.reason] + ", shutting down");
        History.get(this).shutdown(System.currentTimeMillis(), guard.reason, latest("000_Auxillary Battery Voltage"));
        MainActivity.close();
        stopSelf();
    }

    private android.os.PowerManager.WakeLock lock;

    private void hold(boolean on) {
        if (lock == null) {
            if (!on) return;
            lock = ((android.os.PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "mykiasuev:obd");
            lock.setReferenceCounted(false);
        }
        if (on && !lock.isHeld()) lock.acquire();
        else if (!on && lock.isHeld()) lock.release();
    }

    private static volatile Link current;
    private static volatile boolean again;
    private static final Object nudge = new Object();

    /** Drops the present link and starts over, after another adapter or another way was chosen. */
    static void reconnect() {
        again = true;
        PidTemplate t = template;
        if (t != null) for (PidTemplate.Request q : t.requests) { q.okCount = q.failCount = 0; q.lastError = ""; }
        Link l = current;
        if (l != null) new Thread(l::close).start();
        synchronized (nudge) { nudge.notifyAll(); }
    }

    private Thread worker;
    /** This instance only; "running" may already belong to the next one while an old worker winds down. */
    private volatile boolean alive;
    private Uploader uploader;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "OBD connection", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setContentTitle("myKiasuEV")
                .setContentText("Reading the car")
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentIntent(open)
                .setOngoing(true)
                .build();
        if (!show(n) || !Welcome.agreed(Settings.load(this))) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (worker == null || !worker.isAlive()) {
            running = alive = true;
            guard.reset();
            main.removeCallbacks(guardTick);
            main.postDelayed(guardTick, 1000);
            worker = new Thread(this::run, "obd-worker");
            worker.start();
            uploader = new Uploader(this);
            uploader.start();
            if (Settings.load(this).phones) PhoneServer.get(this).start();
        }
        return START_STICKY;
    }

    /** Android 14 and up refuse a service that names a use it may not have at that moment. */
    private boolean show(Notification n) {
        if (Build.VERSION.SDK_INT < 31) {
            startForeground(1, n);
            return true;
        }
        int device = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
        if (Allow.location(this)) try {
            startForeground(1, n, device | ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            return true;
        } catch (RuntimeException e) {
            log("started without location: " + e.getMessage());
        }
        try {
            startForeground(1, n, device);
            return true;
        } catch (RuntimeException e) { // not allowed from the background; opening the app starts it
            log("could not start: " + e.getMessage());
            return false;
        }
    }

    @Override
    public void onDestroy() {
        running = alive = false;
        main.removeCallbacks(guardTick);
        guard.reset();
        hold(false);
        if (worker != null) worker.interrupt();
        Link l = current;
        if (l != null) new Thread(l::close).start(); // a classic link does not notice the interrupt
        if (uploader != null) uploader.stop();
        PhoneServer.get(this).stop();
        connected = false;
        carAnswering = false;
        status = "Stopped";
        super.onDestroy();
    }

    private void run() {
        PidTemplate t = template(this);
        log("template: " + t.pids.size() + " values, " + t.requests.size() + " requests");
        int backoff = 2000;
        final Adapters adapters = Adapters.get(this);
        while (alive) {
            again = false;
            Link link = null;
            try {
                if (!Allow.nearby(this)) {
                    status = "Allow Nearby devices";
                    pause(3000);
                    continue;
                }
                BluetoothAdapter bt = BluetoothAdapter.getDefaultAdapter();
                if (bt == null || !bt.isEnabled()) {
                    status = "Bluetooth is off";
                    if (bt != null && !Settings.load(this).phone()) bt.enable(); // Torque switches it off when it closes
                    pause(3000);
                    continue;
                }
                status = "Looking for the adapter";
                BluetoothDevice device = findDevice(bt);
                if (device == null) {
                    status = "Choose your adapter";
                    pause(4000);
                    continue;
                }
                status = "Connecting to " + adapters.name();
                link = current = adapters.open();
                log("connecting to " + adapters.name() + ", way " + adapters.way());
                try {
                    link.connect(device);
                } catch (IOException | RuntimeException e) {
                    if (alive && !again) adapters.nextWay();
                    throw e;
                }
                Adapters.how = link.how;

                status = "Setting up the adapter";
                Elm elm = new Elm(link);
                elm.init();
                adapterInfo = elm.adapterInfo;
                adapterVolts = elm.adapterVolts;
                connected = true;
                connectedSinceMs = System.currentTimeMillis();
                backoff = 2000;
                log("adapter ready: " + adapterInfo + ", " + adapterVolts);
                poll(t, elm);
            } catch (IOException e) {
                log("link error: " + e.getMessage());
                status = "Reconnecting (" + e.getMessage() + ")";
            } catch (RuntimeException e) {
                log("unexpected: " + e);
                status = "Reconnecting (" + e + ")";
            } finally {
                if (alive) connected = carAnswering = false;
                current = null;
                if (link != null) link.close();
            }
            if (!alive) break;
            if (again) { backoff = 2000; continue; }
            reconnects++;
            pause(backoff);
            backoff = Math.min(backoff * 2, 15_000);
        }
        if (!running) status = "Stopped";
    }

    /** Runs until the Bluetooth link fails. Car-side errors are recorded per request and polling continues. */
    private void poll(PidTemplate t, Elm elm) throws IOException {
        int silent = 0;
        for (PidTemplate.Request q : t.requests) q.lastRunMs = 0; // a dropped link may have cut one off
        while (alive) {
            long start = System.currentTimeMillis();
            int answered = 0, asked = 0;
            for (PidTemplate.Request q : t.requests) {
                if (!alive) return;
                long now = System.currentTimeMillis();
                if (q.intervalMs > 0 && now - q.lastRunMs < q.intervalMs) continue;
                // They may keep answering, or keep the car awake, after the battery side has gone to sleep.
                if (q.extra() && silent >= 3) continue;
                q.lastRunMs = now;
                if (!q.extra()) asked++;
                try {
                    final byte[] payload = elm.query(q.header, q.request);
                    final int offset = q.offset();
                    Expr.Ctx ctx = new Expr.Ctx() {
                        public double var(int index) {
                            return payload[offset + index] & 0xFF; // throws if the reply is too short
                        }
                        public double val(String name) {
                            return latest(name);
                        }
                    };
                    long stamp = System.currentTimeMillis();
                    for (PidTemplate.Pid p : q.pids) {
                        double v = p.equation.eval(ctx);
                        if (q.extra() && !Double.isNaN(v) && v != latest(p.name)) recordChange(p, v, payload);
                        put(p.name, v, stamp);
                    }
                    q.lastOkMs = stamp;
                    q.lastError = "";
                    q.okCount++;
                    if (!q.extra()) answered++;
                } catch (Elm.CarException e) {
                    q.failCount++;
                    if (!e.getMessage().equals(q.lastError)) log("WRN", q.key() + ": " + e.getMessage());
                    q.lastError = e.getMessage();
                }
            }
            // Values calculated from other values.
            Expr.Ctx calc = new Expr.Ctx() {
                public double var(int index) { throw new IllegalStateException("no bytes"); }
                public double val(String name) { return latest(name); }
            };
            long stamp = System.currentTimeMillis();
            for (PidTemplate.Pid p : t.calculated) {
                double v = p.equation.eval(calc);
                if (!Double.isNaN(v)) put(p.name, v, stamp);
            }
            cycles++;
            cycleMs = System.currentTimeMillis() - start;
            if (cycles % 20 == 0) {
                elm.readVoltage();
                adapterVolts = elm.adapterVolts;
                if (carAnswering) Adapters.get(this).result(t);
            }
            if (asked > 0 && answered == 0) {
                silent++;
                if (silent >= 3) {
                    carAnswering = false;
                    status = "Car asleep";
                }
                pause(silent >= 3 ? 10_000 : 1000);
            } else {
                silent = 0;
                carAnswering = true;
                derive();
                status = "Connected";
                pause(150);
            }
        }
    }

    /** Keeps a dated record of every ignition, gear and lock change with the raw reply, to check the decoding. */
    private void recordChange(PidTemplate.Pid p, double v, byte[] raw) {
        StringBuilder hex = new StringBuilder();
        for (byte b : raw) hex.append(String.format(Locale.ROOT, "%02X", b));
        log(p.label + ": " + p.text(latest(p.name)) + " -> " + p.text(v));
        java.io.File f = new java.io.File(getFilesDir(), "body.csv");
        try (java.io.FileWriter w = new java.io.FileWriter(f, f.length() < 300_000)) {
            w.write(System.currentTimeMillis() + "," + p.label + "," + p.text(v) + "," + hex + "\n");
        } catch (IOException e) {
            log("could not save body.csv: " + e.getMessage());
        }
    }

    private static void put(String name, double v, long stamp) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return;
        values.put(name, new double[]{v, stamp});
    }

    static double latest(String name) {
        double[] v = values.get(name);
        return v == null ? Double.NaN : v[0];
    }

    // ---- values worked out over time ----

    private static final String CEC = "000_Cumulative Energy Charged";
    private static double tripKm, tripHours, emaKw, emaKmh;
    private long lastDeriveMs, chargeSavedMs;
    private int chargeVotes;
    private double chargeStart = Double.NaN;

    static double averageSpeed() {
        return tripHours > 0 ? tripKm / tripHours : 0;
    }

    private void derive() {
        long now = System.currentTimeMillis();
        double kw = latest("000_Battery Power"), kmh = latest("001_Real Vehicle Speed");
        double rpm = latest("000_Drive Motor Speed 1");
        if (Double.isNaN(kw) || Double.isNaN(rpm)) return;
        if (Double.isNaN(kmh)) kmh = 0;
        double dt = lastDeriveMs == 0 ? 0 : Math.min(5000, now - lastDeriveMs) / 1000.0;
        lastDeriveMs = now;
        tripKm += kmh * dt / 3600;
        tripHours += dt / 3600;

        double k = 1 - Math.exp(-dt / 5);
        emaKw += (kw - emaKw) * k;
        emaKmh += (kmh - emaKmh) * k;
        consumption = kmh >= 5 && emaKmh >= 5 ? emaKw / emaKmh * 100 : Double.NaN;
        Recent.add(now, kw, Recent.torque(kw, rpm), consumption, latest("000_Drive Motor Speed 2"), latest("000_Drive Motor Speed 1"));

        // Power flowing in while the car stands still can only be a charger. Vote so one odd sample cannot flip it.
        boolean looks = Math.abs(rpm) < 1 && kmh < 1 && kw <= -0.5;
        chargeVotes = Math.max(0, Math.min(6, chargeVotes + (looks ? 1 : -1)));
        if (!charging && chargeVotes == 6) {
            charging = true;
            chargeKw = -kw;
        } else if (charging && (chargeVotes == 0 || kmh > 3)) {
            charging = false;
            chargeVotes = 0;
        }
        History h = History.get(this);
        History.Sample s = new History.Sample();
        s.kw = kw;
        s.kmh = kmh;
        s.rpm = rpm;
        s.soc = latest("000_State of Charge Display");
        s.odo = latest("001_Odometer");
        s.charged = latest(CEC);
        s.discharged = latest("000_Cumulative Energy Discharged");
        s.altitude = Uploader.altitude;
        h.drive(now, dt, s, charging);
        double[] tyre = new double[8];
        for (int i = 0; i < 8; i++) {
            String n = (i < 4 ? "001_Tire Pressure " : "001_Tire Temperature ") + ClusterView.TYRE[i % 4];
            tyre[i] = age(n) < 90_000 ? latest(n) : Double.NaN;
        }
        h.tyres(now, tyre, kmh > 3);
        String aux = "000_Auxillary Battery Voltage";
        if (age(aux) < 15_000) h.volts(now, latest(aux));
        String[] want = {"Battery Min Temperature", "Battery Max Temperature", "Minimum Cell Voltage", "Maximum Cell Voltage",
                "State of Health", "Available Discharge Power", "Available Charge Power"};
        double[] got = new double[7];
        for (int i = 0; i < 7; i++) got[i] = age("000_" + want[i]) < 90_000 ? latest("000_" + want[i]) : Double.NaN;
        h.pack(now, kmh > 3 || charging, got);
        if (!charging) return;

        chargeKw += (-kw - chargeKw) * (1 - Math.exp(-dt / 20));
        // The port flags stay at 0 on this car; anything over the 11 kW AC limit has to be DC.
        fastCharging = latest("000_Rapid Charge Port") == 1 || chargeKw > 12;
        double cec = latest(CEC);
        if (Double.isNaN(cec)) return;
        if (Double.isNaN(chargeStart) || now - chargeSavedMs > 600_000) {
            // Carry on with the same session if the app was only restarted.
            boolean resume = now - getPrefs().getLong("chgSeen", 0) < 600_000;
            chargeStart = resume ? getPrefs().getFloat("chgStart", (float) cec) : cec;
            chargeSavedMs = 0;
        }
        energyAdded = Math.max(0, cec - chargeStart);
        h.charge(now, -kw, s.soc, latest("000_Available Charge Power"), energyAdded, latest("000_Battery DC Voltage"));
        if (now - chargeSavedMs > 30_000) {
            chargeSavedMs = now;
            getPrefs().edit().putLong("chgSeen", now).putFloat("chgStart", (float) chargeStart).apply();
        }
    }

    /** For checking from a PC: adb shell dumpsys activity service my.kiasuev/.ObdService */
    @Override
    protected void dump(FileDescriptor fd, PrintWriter w, String[] args) {
        w.println("status=" + status + " cycles=" + cycles + " cycleMs=" + cycleMs + " reconnects=" + reconnects);
        w.println("charging=" + charging + " fast=" + fastCharging + " added=" + energyAdded + " chargeKw=" + chargeKw);
        w.println("upload=" + Uploader.state + " ok=" + Uploader.okCount + " failed=" + Uploader.failCount);
        w.println("safeguard: moving=" + guard.moving + " charging=" + guard.charging + " hvOff=" + guard.hvOff
                + " silent=" + guard.silent + " lost=" + guard.lost + " low=" + guard.low
                + " counting=" + Safeguard.WHY[guard.reason] + " left=" + guard.leftMs + " keep=" + guard.keepLeftMs);
        w.println("query=" + Uploader.lastQuery.replaceAll("(kff100[56]=)[^&]*", "$1hidden"));
        if (args != null && args.length > 0 && args[0].equals("log")) {
            for (LogLine l : lastLog(400)) w.println(l.time % 1_000_000 + " " + l.dir + " " + l.msg);
            return;
        }
        PidTemplate t = template(this);
        for (PidTemplate.Request q : t.requests)
            w.println(q.key() + " ok=" + q.okCount + " failed=" + q.failCount + " " + q.lastError);
        for (PidTemplate.Pid p : t.pids)
            if (!p.cell) w.println(p.name + " = " + latest(p.name) + " " + (p.coded() ? p.text(latest(p.name)) : p.unit) + "  age " + age(p.name) + " ms");
    }

    // ---- finding the adapter ----

    private BluetoothDevice findDevice(BluetoothAdapter bt) {
        Adapters a = Adapters.get(this);
        String mac = a.address();
        boolean chosen = mac != null && BluetoothAdapter.checkBluetoothAddress(mac);
        // Classic adapters do not show up in this scan.
        BluetoothDevice found = chosen && a.way() != 'L' ? null : scan(bt, 6);
        if (found != null) return found;
        if (chosen) return bt.getRemoteDevice(mac);
        for (BluetoothDevice d : bt.getBondedDevices()) {
            if (a.known(nameOf(d)) == null) continue;
            log("not seen in scan, trying paired " + nameOf(d));
            a.remember(d.getAddress(), nameOf(d), d.getType());
            return d;
        }
        return null;
    }

    private BluetoothDevice scan(BluetoothAdapter bt, int seconds) {
        if (!Allow.location(this)) {
            log("scan skipped: location permission not granted");
            return null;
        }
        BluetoothLeScanner scanner = bt.getBluetoothLeScanner();
        if (scanner == null) return null;
        final Adapters a = Adapters.get(this);
        final String saved = a.address();
        final AtomicReference<BluetoothDevice> hit = new AtomicReference<>();
        final CountDownLatch done = new CountDownLatch(1);
        ScanCallback cb = new ScanCallback() {
            @Override
            public void onScanResult(int type, ScanResult r) {
                BluetoothDevice d = r.getDevice();
                String n = r.getScanRecord() != null && r.getScanRecord().getDeviceName() != null
                        ? r.getScanRecord().getDeviceName() : nameOf(d);
                // The chosen one only. Before a choice is made, take a proven one if it is there.
                if (saved == null ? a.known(n) != null : d.getAddress().equalsIgnoreCase(saved)) {
                    if (hit.get() == null) a.remember(d.getAddress(), saved != null && n.equals("adapter") ? a.name() : n, d.getType());
                    if (hit.compareAndSet(null, d)) log("found " + n + ", signal " + r.getRssi() + " dBm");
                    done.countDown();
                }
            }

            @Override
            public void onScanFailed(int errorCode) {
                log("scan failed, code " + errorCode);
                done.countDown();
            }
        };
        try {
            scanner.startScan(null, new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb);
            done.await(seconds, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            log("scan error: " + e);
        } finally {
            try { scanner.stopScan(cb); } catch (RuntimeException ignored) { }
        }
        return hit.get();
    }

    private static String nameOf(BluetoothDevice d) {
        String n = null;
        try { n = d.getName(); } catch (RuntimeException ignored) { }
        return n != null ? n : "adapter";
    }

    private SharedPreferences getPrefs() {
        return getSharedPreferences("obd", Context.MODE_PRIVATE);
    }

    private void pause(long ms) {
        try {
            synchronized (nudge) { if (!again) nudge.wait(ms); }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            alive = false;
        }
    }
}
