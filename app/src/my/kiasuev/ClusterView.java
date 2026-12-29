package my.kiasuev;

import android.animation.ValueAnimator;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.text.InputType;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.EditorInfo;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Draws every screen. Readings only: warnings are left to the car's own cluster. */
final class ClusterView extends View {
    static final int DRIVE = 0, CHARGE = 1, ENERGY = 2, TYRES = 3, DEBUG = 4, MENU = 5, TRIPS = 6, CAR = 7, VOLT = 8, TEMP = 9, CELLS = 10, HEALTH = 11, ALLOWS = 12, MOTORS = 13;


    static final String POWER = "000_Battery Power", AMPS = "000_Battery Current", VOLTS = "000_Battery DC Voltage",
            SOC = "000_State of Charge Display", SOC_BMS = "000_State of Charge BMS", SOH = "000_State of Health",
            T_AVG = "004_CALC Average Battery Pack Temperature", T_MIN = "000_Battery Min Temperature",
            T_MAX = "000_Battery Max Temperature", AUX = "000_Auxillary Battery Voltage",
            MAX_OUT = "000_Available Discharge Power", MAX_IN = "000_Available Charge Power",
            RPM_REAR = "000_Drive Motor Speed 1", RPM_FRONT = "000_Drive Motor Speed 2",
            OUTSIDE = "001_Outdoor Temperature", CABIN = "001_Indoor Temperature",
            CELL_MIN = "000_Minimum Cell Voltage", CELL_MAX = "000_Maximum Cell Voltage";

    static final String[] TYRE = {"Front Left", "Front Right", "Back Left", "Back Right"};

    final Draw d;
    final Settings set;
    final PidTemplate template;
    final List<PidTemplate.Pid> tiles = new ArrayList<>();
    final Map<String, Long> slowMs = new HashMap<>();
    final SimpleDateFormat logTime = new SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT);
    final SimpleDateFormat clock = new SimpleDateFormat("H:mm", Locale.ROOT);

    int screen = DRIVE;
    Palette p = Palette.DARK;
    boolean online, asleep, wasCharging, moving;
    float scale = 1;
    /** Beside another app rather than on the whole screen. */
    boolean split;
    /** Cards that flow into one or two columns, for phones. */
    boolean phone;
    final PhonePages pages = new PhonePages(this);
    final Welcome hello = new Welcome(this);
    int metric;
    int windowCol;
    boolean phoneBars;
    boolean choosing;
    int appPage;
    final List<App> apps = new ArrayList<>();
    List<double[]> recent = new ArrayList<>(), charge = new ArrayList<>();
    long recentTo;

    final double[] shown = new double[3];
    final double[] from = new double[3], to = new double[3];
    final ValueAnimator ease = ValueAnimator.ofFloat(0, 1);

    List<ObdService.LogLine> pausedLog;
    float debugScroll;

    static final int[] TREND_DAYS = {1, 7};
    final History history;
    int trendRange = 0;
    List<double[]> trend = new ArrayList<>();
    long trendFrom, trendTo;
    int energyPage;
    List<double[]> volts = new ArrayList<>(), packRows = new ArrayList<>();
    long voltFrom, voltTo;
    int demoLeft = -1;
    long pickedSession;
    History demoHistory;

    /** Made-up readings for checking the layout from a PC. Never uploaded. */
    Map<String, Double> demo;
    boolean demoCharging;

    static final class Hit {
        final float x, y, w, h;
        final Runnable run;
        Hit(float x, float y, float w, float h, Runnable r) { this.x = x; this.y = y; this.w = w; this.h = h; run = r; }
    }

    final List<Hit> hits = new ArrayList<>();

    ClusterView(Context c) {
        super(c);
        d = new Draw(c.getAssets());
        set = Settings.load(c);
        template = ObdService.template(c);
        history = History.get(c);
        ads = Adapters.get(c);
        for (PidTemplate.Pid q : template.pids) if (q.coded()) tiles.add(q);
        for (PidTemplate.Pid q : template.pids) if (!q.cell && !q.coded()) tiles.add(q);
        for (PidTemplate.Pid q : template.pids) if (q.cell) tiles.add(q);
        for (PidTemplate.Request q : template.requests)
            for (PidTemplate.Pid x : q.pids) slowMs.put(x.name, q.intervalMs);
        ease.setDuration(180);
        ease.setInterpolator(new DecelerateInterpolator(1.5f));
        ease.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            for (int i = 0; i < 3; i++) shown[i] = from[i] + (to[i] - from[i]) * f;
            invalidate();
        });
    }

    /** Carries on where the split view left off, without treating a charge under way as a new one. */
    void resumeAt(int s) {
        screen = s;
        wasCharging = ObdService.charging;
    }

    // ---- data ----

    double v(String name) {
        if (demo != null) {
            Double x = demo.get(name);
            return x == null ? Double.NaN : x;
        }
        return ObdService.latest(name);
    }

    boolean charging() { return demo != null ? demoCharging : ObdService.charging; }

    /** Freshness of one reading. "keep" values stay on show, marked old, while the car sleeps. */
    int st(String name, boolean keep) {
        if (Double.isNaN(v(name))) return Draw.NODATA;
        if (demo != null) return Draw.NORMAL;
        if (asleep) return keep ? Draw.STALE : Draw.NODATA;
        if (!online) return Draw.STALE;
        Long slow = slowMs.get(name);
        long limit = 5000 + (slow == null ? 0 : slow * 3);
        return ObdService.age(name) > limit ? Draw.STALE : Draw.NORMAL;
    }

    int st(String name) { return st(name, false); }

    /** Called twice a second. */
    void tick() {
        hello.tick();
        phone = set.phone();
        if (phone) split = false;
        boolean day = false;
        if (set.theme.equals("Auto")) {
            int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
            day = h >= 7 && h < 19;
        }
        p = d.p = set.theme.equals("Light") || day ? Palette.LIGHT : Palette.DARK;
        if (windowCol != p.bg || phoneBars != phone) {
            phoneBars = phone; // shows behind the box's status bar when split
            windowCol = p.bg;
            ((MainActivity) getContext()).bars(phone, p == Palette.LIGHT, windowCol);
            ((MainActivity) getContext()).getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(windowCol));
        }
        online = demo != null || ObdService.connected && ObdService.carAnswering;
        asleep = demo == null && ObdService.connected && "Car asleep".equals(ObdService.status);

        // Open Charge when charging starts and Drive when the car sets off; taps in between are left alone.
        boolean ch = charging();
        double kmh = v("001_Real Vehicle Speed");
        boolean mv = kmh > 3;
        if (set.autoCharge) {
            if (ch && !wasCharging) screen = CHARGE;
            else if (mv && !moving && screen == CHARGE) screen = DRIVE;
        }
        wasCharging = ch;
        moving = mv;

        if (split) { // the detailed pages need the width
            choosing = false;
            if (screen == ENERGY) screen = TRIPS;
            else if (screen == TYRES || screen == DEBUG || screen == MENU || screen > CAR) screen = CAR;
        }
        if (screen == DRIVE || screen == MOTORS) refreshRecent();
        if (screen == CHARGE) refreshCharge();
        if (screen == TYRES) refreshTrend();
        if (screen >= CAR) refreshVolts();

        for (int i = 0; i < 3; i++) {
            from[i] = shown[i];
            to[i] = Double.isNaN(live(i)) ? 0 : live(i);
        }
        ease.cancel();
        if ((split || phone) && (screen == DRIVE || screen == CHARGE)) ease.start();
        else System.arraycopy(to, 0, shown, 0, 3);
        invalidate();
    }

    /** A week on the Car page; the period chosen on the page of its own. */
    void refreshVolts() {
        int days = screen == CAR ? 7 : trendRange == 2 ? set.keepDays : TREND_DAYS[trendRange];
        voltTo = System.currentTimeMillis();
        voltFrom = voltTo - days * 86_400_000L;
        if (screen <= VOLT) volts = hist().voltsSince(voltFrom, voltTo, 300);
        else packRows = hist().packSince(voltFrom, voltTo, 300);
    }

    void refreshTrend() {
        trendTo = System.currentTimeMillis();
        trendFrom = trendTo - (trendRange == 2 ? set.keepDays : TREND_DAYS[trendRange]) * 86_400_000L;
        if (demo == null) {
            trend = history.tyresSince(trendFrom, trendTo, 200);
            return;
        }
        trend = new ArrayList<>();
        for (int i = 0; i <= 120; i++) {
            double w = Math.max(0, Math.sin(i / 9.0)), leak = i * 0.012;
            trend.add(new double[]{trendFrom + (trendTo - trendFrom) * (i / 120.0), 33 + 2 * w, 32.7 + 2.1 * w,
                    35.4 + 2.2 * w, 34.6 + 2.1 * w - leak, 31 + 11 * w, 31 + 10 * w, 30 + 12 * w, 31 + 12.5 * w});
        }
    }

    // ---- units ----

    static String f(double x, int dp) {
        if (Double.isNaN(x)) return "";
        String s = String.format(Locale.ROOT, "%." + dp + "f", x);
        return s.matches("-0(\\.0*)?") ? s.substring(1) : s;
    }

    static String signed(double x, int dp) {
        String s = f(x, dp);
        return x > 0 && !s.matches("0(\\.0*)?") ? "+" + s : s;
    }

    double temp(double c) { return set.temp.equals("°F") ? c * 1.8 + 32 : c; }

    double power(double kw) {
        return set.power.equals("hp") ? kw * 1.34102 : set.power.equals("PS") ? kw * 1.35962 : kw;
    }

    double tyreUnits(double psi) {
        return set.tyre.equals("psi") ? psi : psi * (set.tyre.equals("kPa") ? 6.89476 : 0.0689476);
    }

    String tyre(double psi) { return f(tyreUnits(psi), set.tyre.equals("bar") ? 1 : 0); }

    double dist(double km) { return set.distance.equals("miles") ? km / 1.609344 : km; }

    String distUnit() { return set.distance.equals("miles") ? "mi" : "km"; }

    String[] consumption(double per100km) {
        boolean mi = set.distance.equals("miles");
        double x = mi ? per100km * 1.609344 : per100km;
        String u = mi ? "mi" : "km";
        switch (set.consumption) {
            case "km/kWh": return new String[]{Math.abs(x) < 0.5 ? "" : f(100 / x, 1), u + "/kWh"};
            case "Wh/km": return new String[]{f(x * 10, 0), "Wh/" + u};
            default: return new String[]{f(x, 1), "kWh/100" + u};
        }
    }

    // ---- frame ----

    @Override
    protected void onDraw(Canvas canvas) {
        d.c = canvas;
        d.p = p;
        hits.clear();
        canvas.drawColor(p.bg);
        if (hello.on()) { hello.draw(canvas); return; }
        if (phone) { pages.frame(); return; }
        // Beside another app the box keeps its status bar over the top of this window.
        int[] at = new int[2];
        getLocationInWindow(at);
        float top = split && getRootWindowInsets() != null ? Math.max(0, getRootWindowInsets().getSystemWindowInsetTop() - at[1]) : 0;
        float w = split ? 1005 : 1920, h = split ? 678 : 720;
        scale = Math.min(getWidth() / w, (getHeight() - top) / h);
        float ox = (getWidth() - w * scale) / 2, oy = top + (getHeight() - top - h * scale) / 2;
        canvas.save();
        place(ox, oy, scale);
        if (screen == DRIVE) drive();
        else if (screen == CHARGE) charge();
        else if (screen == TRIPS) trips();
        else if (screen == CAR) car();
        else if (screen == ENERGY) energy();
        else if (screen == TYRES) tyres();
        else if (screen == VOLT) voltPage();
        else if (screen == TEMP) tempPage();
        else if (screen == CELLS) cellPage();
        else if (screen == HEALTH) healthPage();
        else if (screen == ALLOWS) allowPage();
        else if (screen == MOTORS) motorPage();
        else if (screen == DEBUG) debug();
        else menu();
        if (split) bar();
        else rail();
        if (screen == DRIVE || screen == CHARGE || screen == TRIPS || screen == CAR) banner(split ? 502 : 896);
        if (choosing) chooser();
        canvas.restore();
        // Questions sit above everything, centred near the bottom.
        canvas.save();
        float q = scale * (split ? 1.1f : 1.3f);
        place(ox + (split ? 502 : 896) * scale - 860 * q, oy + (h - 14) * scale - 632 * q, q);
        phoneAsk();
        countdown();
        canvas.restore();
    }

    float hitX, hitY, hitS = 1;

    /** Moves the drawing and the touch areas together. Needs a fresh canvas state. */
    void place(float x, float y, float s) {
        d.c.translate(x, y);
        d.c.scale(s, s);
        hitX = x; hitY = y; hitS = s;
    }

    /** While cards scroll, a touch area must not reach under the bars. In window pixels; 0 when not in use. */
    float clipTop, clipBottom;

    Hit area(float x, float y, float w, float h, Runnable r) {
        if (clipBottom > 0) {
            float a = Math.max(clipTop, hitY + y * hitS), b = Math.min(clipBottom, hitY + (y + h) * hitS);
            return new Hit(hitX + x * hitS, a, w * hitS, Math.max(0, b - a), r);
        }
        return new Hit(hitX + x * hitS, hitY + y * hitS, w * hitS, h * hitS, r);
    }

    void hit(float x, float y, float w, float h, Runnable r) { hits.add(area(x, y, w, h, r)); }

    /** Takes the tap before anything drawn earlier. */
    void front(float x, float y, float w, float h, Runnable r) { hits.add(0, area(x, y, w, h, r)); }

    static final String[] TAB = {"Drive", "Charge", "Trips", "Car"};
    static final int[] TAB_SCREEN = {DRIVE, CHARGE, TRIPS, CAR};

    int tab() {
        return screen == DRIVE ? 0 : screen == CHARGE ? 1 : screen == TRIPS || screen == ENERGY ? 2 : 3;
    }

    void tabIcon(int i, float x, float y, int col) {
        if (i == 0) d.iconDrive(x, y, 50, col);
        else if (i == 1) d.iconBolt(x, y, 48, col, false);
        else if (i == 2) d.iconEnergy(x, y, 48, col);
        else if (i == 3) d.iconCar(x, y, 48, col);
        else d.iconWindow(x, y, 48, col, !split);
    }

    void tap(int i) {
        if (i < 4) { screen = TAB_SCREEN[i]; checks = false; }
        else if (split) ((MainActivity) getContext()).openFull();
        else openChooser();
    }

    void rail() {
        d.card(1792, 16, 112, 150, 24, p.card, 0, 0);
        d.label(clock.format(new Date()), 1848, 53, Draw.C, 600, 36, p.text);
        signal(1808, 88);
        small12V(1812, 109);
        lights(1826, 137, 44);
        hit(1780, 0, 140, 170, () -> screen = CAR);
        for (int i = 0; i < 5; i++) {
            final int k = i;
            float y = 176 + i * 106;
            boolean on = i == tab();
            int col = on ? p.bg : p.text;
            d.card(1792, y, 112, 98, 24, on ? p.text : p.card, 0, 0);
            tabIcon(i, 1848, y + 36, col);
            d.label(i == 4 ? "Split" : TAB[i], 1848, y + 85, Draw.C, 600, 26, col);
            hit(1780, y - 4, 140, 106, () -> tap(k));
        }
    }

    void bar() {
        for (int i = 0; i < 5; i++) {
            final int k = i;
            float x = 16 + i * 196.2f;
            boolean on = i == tab();
            int col = on ? p.bg : p.text;
            d.card(x, 578, 188, 88, 24, on ? p.text : p.card, 0, 0);
            tabIcon(i, x + 44, 622, col);
            d.label(i == 4 ? "Full" : TAB[i], x + 78, 632, Draw.L, 600, 27, col);
            hit(x - 4, 570, 196, 108, () -> tap(k));
        }
    }

    /** A small battery mark and its voltage, sized like the status marks. The place it is drawn in opens the Car page. */
    void small12V(float x, float y) {
        int s = st(AUX, true), col = s == Draw.NORMAL ? p.text2 : p.text3;
        d.icon12V(x + 11, y, 22, s == Draw.NORMAL ? voltColor(v(AUX)) : col);
        d.label(s == Draw.NODATA ? "–" : f(v(AUX), 1), x + 29, y + 7.5f, Draw.L, 500, 21, col);
    }

    static final int L_OFF = 0, L_OK = 1, L_WAIT = 2, L_BAD = 3;
    boolean demoLights;

    /** The car link, then the upload. */
    int[] lightStates() {
        if (demoLights) return new int[]{L_WAIT, L_BAD};
        String s = ObdService.status, u = Uploader.state;
        boolean live = ObdService.connected && ObdService.carAnswering;
        // One reading the car never answers is normal, so this watches the battery reading asked for in every round.
        int car = !ObdService.running || "Car asleep".equals(s) ? L_OFF
                : History.saveFailed || s.startsWith("Choose") || s.startsWith("Bluetooth is off") ? L_BAD
                : live && ObdService.age("000_Battery Current") < 10_000 ? L_OK : L_WAIT;
        // Green only when the server itself answered that it has the readings.
        int up = car == L_OFF || !set.upload || set.uploadUrl.isEmpty() ? L_OFF
                : u.startsWith("Failed") || u.startsWith("Server answered") ? L_BAD
                : u.equals("OK") && System.currentTimeMillis() - Uploader.lastOkMs < 60_000 ? L_OK : L_WAIT;
        return new int[]{car, up};
    }

    /** Two small marks with a light under each: green works, amber waits, red failed, hollow is off. */
    void lights(float x, float y, float pitch) {
        int[] s = lightStates();
        for (int i = 0; i < 2; i++) {
            float cx = x + i * pitch;
            int col = s[i] == L_OK ? p.charge : s[i] == L_WAIT ? p.warning : p.critical;
            d.iconStatus(i, cx, y, 21, s[i] == L_BAD ? p.critical : s[i] == L_OFF ? p.text3 : p.text2);
            d.dot(cx, y + 19, 4.5f, s[i] == L_OFF ? p.text3 : col);
            if (s[i] == L_OFF) d.dot(cx, y + 19, 2.5f, p.card);
        }
    }

    /** Mobile signal, without needing any phone permission. */
    void signal(float x, float y) {
        String net = "";
        int level = 0;
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            android.telephony.TelephonyManager t = (android.telephony.TelephonyManager) getContext().getSystemService(Context.TELEPHONY_SERVICE);
            android.telephony.SignalStrength s = t == null ? null : t.getSignalStrength();
            if (s != null) {
                level = s.getLevel();
                for (android.telephony.CellSignalStrength c : s.getCellSignalStrengths()) {
                    String n = c instanceof android.telephony.CellSignalStrengthNr ? "5G" : c instanceof android.telephony.CellSignalStrengthLte ? "4G"
                            : c instanceof android.telephony.CellSignalStrengthGsm ? "2G" : "3G";
                    if (c.getLevel() > 0 && n.compareTo(net) > 0) net = n;
                }
            }
        }
        for (int i = 0; i < 4; i++) d.card(x + i * 11, y - 7 - i * 5, 8, 7 + i * 5, 1.5f, i < level ? p.text : p.track, 0, 0);
        d.label(net.isEmpty() ? "–" : net, 1892, y, Draw.R, 500, 25, net.isEmpty() ? p.text3 : p.text);
    }

    void spinner(float x, float y, float r, float w, int col) {
        float a = System.currentTimeMillis() / 250 % 8 * 45;
        d.arc(x, y, r, a, a + 260, col, w);
    }

    /** Only while there is nothing live to show. */
    void banner(float cx) {
        if (online) return;
        boolean recon = ObdService.running && !asleep;
        String msg = asleep ? "Car asleep" : !recon ? "Stopped. Start it from Car, Debug"
                : ObdService.status.startsWith("Bluetooth") ? phone ? "Turn on Bluetooth" : "Switching Bluetooth on"
                : ObdService.status.startsWith("Choose") ? phone ? "No adapter chosen" : "Choose it in Car, Settings, Adapter"
                : phone ? "Connecting" : "Connecting. Showing last readings";
        d.font(600, 28, false);
        float w = d.width(msg) + 96, x = cx - w / 2;
        d.card(x, 10, w, 58, 29, p.text, 0, 0);
        if (recon) spinner(x + 36, 39, 11, 4, p.bg);
        else d.iconMoon(x + 36, 39, 28, p.bg);
        d.label(msg, x + 62, 49, Draw.L, 600, 28, p.bg);
    }

    // ---- the new screens, drawn at 1920 x 720, or 1005 x 678 beside another app ----

    double shaftTorque() { return demo != null ? v("demo torque") : Recent.torque(v(POWER), v(RPM_REAR)); }

    double useNow() { return demo != null ? v("demo consumption") : ObdService.consumption; }

    double live(int what) { return what == 0 ? v(POWER) : what == 1 ? shaftTorque() : useNow(); }

    double conv(int what, double x) {
        return what == 0 ? power(x) : what == 1 ? set.torque.equals("lb-ft") ? x * 0.737562 : x : x;
    }

    String unit(int what) { return what == 0 ? set.power : what == 1 ? set.torque : consumption(10)[1]; }

    /** The figure without its unit; small power readings keep one decimal. */
    String num(int what, double x) {
        if (Double.isNaN(x)) return "";
        if (what == 2) return consumption(x)[0].replace('-', '−');
        double c = conv(what, x);
        return f(c, what == 0 && Math.abs(c) < 10 ? 1 : 0).replace('-', '−');
    }

    /** Scale labels; km/kWh has no zero, so it gets none. */
    String mark(int what, double x) {
        if (what == 2 && set.consumption.equals("km/kWh")) return "";
        return (what == 2 ? consumption(x)[0].replaceFirst("\\.\\d$", "") : f(conv(what, x), 0)).replace('-', '−');
    }

    static final String[] METRIC = {"Power", "Torque", "Efficiency"};

    int stateOf(int what) {
        int s = st(POWER);
        return s == Draw.NODATA || Double.isNaN(live(what)) || num(what, live(what)).isEmpty() ? Draw.NODATA : s;
    }

    void refreshRecent() {
        recentTo = System.currentTimeMillis();
        recent = demo != null ? Recent.demo(recentTo) : Recent.rows();
    }

    static int tint(int col) { return (col & 0xFFFFFF) | 0x47000000; }

    /** The last five minutes of one reading, blue while using energy and green while recovering it. */
    void trace(int what, float x, float y, float w, float h, double lo, double hi) {
        float zero = (float) (y + hi / (hi - lo) * h);
        d.line(x, zero, x + w, zero, p.borderStrong, 2.5f);
        if (recent.isEmpty()) return;
        float[] xy = new float[recent.size() * 2];
        for (int i = 0; i < recent.size(); i++) {
            double[] r = recent.get(i);
            double q = Math.max(lo, Math.min(hi, r[what + 1]));
            xy[i * 2] = (float) (x + w - (recentTo - r[0]) / Recent.SPAN_MS * w);
            // A break in the connection stays a gap.
            boolean gap = i > 0 && r[0] - recent.get(i - 1)[0] > 15_000;
            xy[i * 2 + 1] = Double.isNaN(r[what + 1]) || gap ? Float.NaN : (float) (y + (hi - q) / (hi - lo) * h);
        }
        for (int k = 0; k < 2; k++) {
            int col = k == 0 ? p.drive : p.regen;
            d.c.save();
            if (k == 0) d.c.clipRect(x - 4, y - 6, x + w + 4, zero);
            else d.c.clipRect(x - 4, zero, x + w + 4, y + h + 6);
            int from = 0;
            for (int i = 0; i <= recent.size(); i++) {
                if (i < recent.size() && !Float.isNaN(xy[i * 2 + 1])) continue;
                if (i - from > 1) d.plot(java.util.Arrays.copyOfRange(xy, from * 2, i * 2), col, 4.5f, zero, tint(col));
                from = i + 1;
            }
            d.c.restore();
        }
        float ly = xy[xy.length - 1];
        if (!Float.isNaN(ly)) {
            d.dot(xy[xy.length - 2], ly, 11, p.card);
            d.dot(xy[xy.length - 2], ly, 7.5f, recent.get(recent.size() - 1)[what + 1] < 0 ? p.regen : p.drive);
        }
    }

    /** Graph scale from what is on show, at least ten wide so that noise stays small. */
    double[] window(int what) {
        double lo = 0, hi = 0;
        for (double[] r : recent) {
            if (r[what + 1] < lo) lo = r[what + 1];
            if (r[what + 1] > hi) hi = r[what + 1];
        }
        if (hi - lo < 10) hi = lo + 10;
        double s = step(hi - lo, 5);
        return new double[]{Math.floor(lo / s) * s, Math.max(s, Math.ceil(hi / s) * s)};
    }

    void lane(int what, float y, float h, float size) {
        d.card(16, y, 1760, h, 26, p.card, 0, 0);
        d.label(METRIC[what], 44, y + 46, Draw.L, 500, 32, p.text2);
        int s = stateOf(what);
        boolean eff = what == 2;
        d.value(num(what, live(what)), eff ? "" : unit(what), 42, eff ? y + 138 : y + h / 2 + size * 0.42f + 8, size, Math.max(30, size * 0.36f),
                600, false, Draw.L, p.text, s, false);
        if (eff) d.label(unit(2), 44, y + h - 22, Draw.L, 500, 30, p.text2);
        float gx = 510, gw = 1150, gy = y + 24, gh = h - (eff ? 76 : 48);
        double[] b = window(what);
        d.line(gx, gy, gx + gw, gy, p.border, 1);
        trace(what, gx, gy, gw, gh, b[0], b[1]);
        d.label(mark(what, b[1]), gx + gw + 20, gy + 12, Draw.L, 500, 28, p.text2);
        d.label(mark(what, 0), gx + gw + 20, (float) (gy + b[1] / (b[1] - b[0]) * gh) + 10, Draw.L, 500, 28, p.text2);
        if (eff) {
            d.label("5 min ago", gx, y + h - 16, Draw.L, 500, 28, p.text2);
            d.label("Now", gx + gw, y + h - 16, Draw.R, 500, 28, p.text2);
        }
    }

    void drive() {
        if (split) { driveSplit(); return; }
        lane(0, 16, 248, 136);
        lane(1, 276, 198, 104);
        lane(2, 486, 218, 84);
    }

    interface Inside { void draw(float x, float y, float w, float h); }

    /** A ring dial from lo to hi, filled from zero to the reading, with a graph inside. */
    void ring(float cx, float cy, float r, double lo, double hi, double at, String name, String value, String unit,
                      String loText, String hiText, int col, int state, Inside graph) {
        double k = 270 / (hi - lo);
        float zero = (float) (135 - lo * k), a = (float) (135 + (Math.max(lo, Math.min(hi, at)) - lo) * k);
        d.arc(cx, cy, r, 135, 405, p.track, 28);
        double s = step(hi - lo, 7);
        for (double q = Math.ceil(lo / s) * s; q <= hi; q += s)
            if (Math.abs(q) > s / 100) d.radial(cx, cy, 135 + (q - lo) * k, r - 30, r - 20, p.text2, 3);
        if (state != Draw.NODATA) {
            d.arc(cx, cy, r, Math.min(zero, a), Math.max(zero, a), state == Draw.STALE ? p.stale : col, 28);
            d.radial(cx, cy, a, r - 24, r + 20, p.text, 8);
        }
        if (lo < 0) d.radial(cx, cy, zero, r - 40, r - 18, p.text, 6);
        d.label(loText, cx - r * 0.68f, cy + r * 0.707f + 38, Draw.C, 500, 28, p.text2);
        d.label(hiText, cx + r * 0.68f, cy + r * 0.707f + 38, Draw.C, 500, 28, p.text2);
        d.label(name, cx, cy - r * 0.5f, Draw.C, 500, 34, p.text2);
        d.value(value, "", cx, cy - r * 0.02f, r * 0.46f, 30, 600, false, Draw.C, p.text, state, false);
        d.label(unit, cx, cy + r * 0.16f, Draw.C, 500, 30, p.text2);
        graph.draw(cx - r * 0.64f, cy + r * 0.27f, r * 1.28f, r * 0.36f);
    }

    double[] dialEnds(int w) {
        double[] seen = demo != null ? new double[]{-70, 175} : Recent.seen(w);
        double lo = seen[0], hi = seen[1];
        if (w == 0) {
            // The battery's own limits at this moment.
            if (!Double.isNaN(v(MAX_IN))) lo = Math.min(lo, -v(MAX_IN));
            if (!Double.isNaN(v(MAX_OUT))) hi = Math.max(hi, v(MAX_OUT));
        }
        return new double[]{lo, Math.max(hi, lo + 10)};
    }

    void driveSplit() {
        final int w = metric;
        d.card(16, 6, 973, 560, 26, p.card, 0, 0);
        double[] ends = dialEnds(w);
        double lo = ends[0], hi = ends[1];
        final double[] b = window(w);
        ring(502, 288, 258, lo, hi, shown[w], METRIC[w], num(w, live(w)), unit(w), mark(w, lo), mark(w, hi),
                live(w) < 0 ? p.regen : p.drive, stateOf(w), (x, y, gw, gh) -> trace(w, x, y, gw, gh, b[0], b[1]));
        lights(914, 36, 44);
        small12V(40, 37);
        hit(0, 0, 210, 130, () -> screen = CAR);
        // Neighbours, which a swipe or a tap brings in
        for (int side = 0; side < 2; side++) {
            final int to = (w + (side == 0 ? 2 : 1)) % 3;
            float x = side == 0 ? 44 : 961;
            int al = side == 0 ? Draw.L : Draw.R;
            d.label(side == 0 ? "‹" : "›", x, 296, al, 500, 60, p.text2);
            d.label(METRIC[to], x, 336, al, 500, 28, p.text2);
            hit(side == 0 ? 16 : 789, 180, 200, 230, () -> metric = to);
        }
        for (int i = 0; i < 3; i++) d.dot(462 + i * 40, 538, i == w ? 9 : 6, i == w ? p.text : p.text3);
    }

    // ---- Charge ----

    void refreshCharge() {
        List<History.Session> s = hist().sessions(1);
        charge = s.isEmpty() ? new ArrayList<>() : s.get(0).points;
    }

    /** What to draw: 1 power, 2 pack voltage, 3 pack current. Older records have no voltage. */
    double chargeValue(double[] q, int k) {
        return k == 1 ? power(q[3]) : q[6] <= 0 ? Double.NaN : k == 2 ? q[6] : q[3] * 1000 / q[6];
    }

    /** One charging reading against battery %, scaled to its own readings. Returns that scale. */
    double[] chargeGraph(int k, float x, float y, float w, float h, boolean zero) {
        d.line(x, y + h, x + w, y + h, p.borderStrong, 2.5f);
        double lo = zero ? 0 : Double.NaN, hi = Double.NaN;
        for (double[] q : charge) {
            double c = chargeValue(q, k);
            if (!(c >= lo) && !Double.isNaN(c)) lo = c;
            if (!(c <= hi) && !Double.isNaN(c)) hi = c;
        }
        if (Double.isNaN(hi)) return null;
        if (hi - lo < 1) { hi += 0.5; if (!zero) lo -= 0.5; }
        double from = charge.get(0)[2], span = Math.max(1, 100 - from);
        float[] xy = new float[charge.size() * 2];
        int last = -1, first = -1;
        for (int i = 0; i < charge.size(); i++) {
            double c = chargeValue(charge.get(i), k);
            xy[i * 2] = (float) (x + (charge.get(i)[2] - from) / span * w);
            xy[i * 2 + 1] = Double.isNaN(c) ? Float.NaN : (float) (y + h - (c - lo) / (hi - lo) * h);
            if (!Double.isNaN(c)) { last = i; if (first < 0) first = i; }
        }
        d.plot(xy, p.charge, 5, y + h, zero ? tint(p.charge) : 0);
        d.dot(xy[last * 2], xy[last * 2 + 1], 11, p.card);
        d.dot(xy[last * 2], xy[last * 2 + 1], 7.5f, p.charge);
        return new double[]{lo, hi};
    }

    double chargeTop() {
        double hi = v(MAX_IN); // what the battery says it can take right now
        for (double[] q : charge) if (!(q[3] <= hi)) hi = q[3];
        return hi >= 1 ? hi : 1;
    }

    void charge() {
        boolean ch = charging();
        final int[] state = {0, st(POWER), st(VOLTS), st(AMPS)};
        double kw = ch ? Math.abs(v(POWER)) : 0;
        String[] value = {"", num(0, kw), f(v(VOLTS), 0), f(Math.abs(v(AMPS)), Math.abs(v(AMPS)) < 100 ? 1 : 0)};
        String[] units = {"", set.power, "V", "A"}, name = {"", "Charging power", "Pack voltage", "Pack current"};
        double added = demo != null ? 34 : ObdService.energyAdded;
        if (!ch && added <= 0 && charge.size() > 1) added = charge.get(charge.size() - 1)[5] - charge.get(0)[5];
        int as = added > 0 || ch ? Draw.NORMAL : Draw.NODATA;

        if (split) {
            d.card(16, 6, 612, 560, 26, p.card, 0, 0);
            double hi = chargeTop();
            ring(322, 288, 250, 0, hi, ch ? -shown[0] : 0, ch ? "Charging" : "Not charging", value[1], units[1], "0", mark(0, hi),
                    p.charge, state[1], (x, y, w, h) -> chargeGraph(1, x, y, w, h, true));
            lights(552, 36, 44);
            small12V(40, 37);
            hit(0, 0, 190, 130, () -> screen = CAR);
            for (int k = 2; k < 4; k++) {
                float y = 6 + (k - 2) * 286;
                d.card(640, y, 349, 274, 26, p.card, 0, 0);
                d.label(name[k], 666, y + 54, Draw.L, 500, 32, p.text2);
                d.value(value[k], units[k], 664, y + 168, 88, 40, 600, false, Draw.L, p.text, state[k], false);
            }
            return;
        }
        float y = 16;
        float[] hs = {0, 250, 190, 224}, sizes = {0, 136, 92, 92};
        for (int k = 1; k < 4; k++) {
            float h = hs[k], gh = (k == 3 ? h - 34 : h) - 52;
            d.card(16, y, 1240, h, 26, p.card, 0, 0);
            d.label(name[k], 44, y + 46, Draw.L, 500, 32, p.text2);
            d.value(value[k], units[k], 42, y + (k == 1 ? 186 : 148), sizes[k], k == 1 ? 50 : 36, 600, false, Draw.L, p.text, state[k], false);
            double[] b = chargeGraph(k, 480, y + 26, 660, gh, k != 2);
            if (b != null) {
                d.label(f(b[1], b[1] < 10 ? 1 : 0), 1160, y + 38, Draw.L, 500, 28, p.text2);
                d.label(f(b[0], 0), 1160, y + 34 + gh, Draw.L, 500, 28, p.text2);
            } else {
                d.label(k == 1 ? "Draws itself as the car charges" : "Recorded from the next charge on", 810, y + 26 + gh / 2 + 10, Draw.C, 500, 28, p.text3);
            }
            if (k == 3 && !charge.isEmpty()) {
                double from = charge.get(0)[2];
                d.label(f(from, 0) + "%", 480, y + h - 14, Draw.L, 500, 28, p.text2);
                for (int q = 25; q <= 100; q += 25)
                    if (q > from + Math.max(2, (100 - from) * 0.17))
                        d.label(q + "%", (float) (480 + (q - from) / Math.max(1, 100 - from) * 660), y + h - 14, q == 100 ? Draw.R : Draw.C, 500, 28, p.text2);
            }
            y += h + 12;
        }
        big(1268, 16, 508, 338, ch ? "Added" : "Added last charge", f(added, 1), "kWh", 124, as);
        big(1268, 366, 508, 338, "Battery temperature", f(temp(v(T_AVG)), 0), set.temp, 124, st(T_AVG));
    }

    void big(float x, float y, float w, float h, String name, String s, String unit, float size, int state) {
        d.card(x, y, w, h, 26, p.card, 0, 0);
        d.label(name, x + 28, y + 52, Draw.L, 500, 32, p.text2);
        d.value(s, unit, x + 26, y + 40 + (h - 40) / 2 + size * 0.36f, size, Math.max(28, size * 0.38f), 600, false, Draw.L, p.text, state, false);
    }

    /** A tile with two readings side by side. */
    void pair(float x, float y, float w, float h, String name, String a, String b, String unit, String capA, String capB, float size, int state) {
        d.card(x, y, w, h, 26, p.card, 0, 0);
        d.label(name, x + 28, y + 50, Draw.L, 500, 32, p.text2);
        d.label(unit, x + w - 26, y + 50, Draw.R, 500, 28, p.text2);
        float mid = y + 36 + (h - 36) / 2 + size * 0.28f - (h < 200 ? 9 : 0);
        d.value(a, "", x + 28, mid, size, 28, 600, false, Draw.L, p.text, state, false);
        d.value(b, "", x + w / 2 + 10, mid, size, 28, 600, false, Draw.L, p.text, state, false);
        d.label(capA, x + 28, mid + 38, Draw.L, 500, 28, p.text2);
        d.label(capB, x + w / 2 + 10, mid + 38, Draw.L, 500, 28, p.text2);
    }

    // ---- Trips ----

    void trips() {
        String[] name = {"Since start", "Since last charge"};
        for (int i = 0; i < 2; i++) {
            History.Trip t = hist().trip(i == 1);
            float w = split ? 480 : 874, x = 16 + i * (w + (split ? 13 : 12)), y = split ? 6 : 16, h = split ? 560 : 576;
            String[] c = consumption(t.average());
            boolean none = Double.isNaN(t.average()) || c[0].isEmpty();
            d.card(x, y, w, h, 26, p.card, 0, 0);
            d.label(name[i], x + 28, y + 54, Draw.L, 500, 34, p.text2);
            float size = split ? 112 : 170;
            d.value(c[0], split ? "" : c[1], x + 26, y + (split ? 190 : 250), size, 48, 600, false, Draw.L, p.text, none ? Draw.NODATA : Draw.NORMAL, false);
            if (split) d.label(c[1], x + 28, y + 236, Draw.L, 500, 32, p.text2);
            float by = y + (split ? 380 : 420), bx = x + w / 2 + 10;
            d.line(x + 28, y + (split ? 290 : 312), x + w - 28, y + (split ? 290 : 312), p.border, 2);
            d.value(f(dist(t.km), 1), "", x + 26, by, split ? 64 : 88, 30, 600, false, Draw.L, p.text, Draw.NORMAL, false);
            d.value(f(t.kwh, 1), "", bx, by, split ? 64 : 88, 30, 600, false, Draw.L, p.text, Draw.NORMAL, false);
            d.label(distUnit(), x + 28, by + 48, Draw.L, 500, 32, p.text2);
            d.label("kWh", bx, by + 48, Draw.L, 500, 32, p.text2);
        }
        if (split) return;
        tripTabs();
    }

    void go(float x, float w, String s, Runnable r) {
        d.card(x, 564, w, 140, 26, p.subtle, 0, 0);
        d.label(s, x + w / 2, 646, Draw.C, 600, 34, p.text);
        hit(x, 558, w, 152, r);
    }

    // ---- Car ----

    void car() {
        double lo = v(T_MIN), hi = v(T_MAX);
        String[] tn = {"Front left", "Front right", "Rear left", "Rear right"};
        float tw = split ? 973 : 874, th = split ? 210 : 262, ty = split ? 6 : 16;
        d.card(16, ty, tw, th, 26, p.card, 0, 0);
        d.label("Tyres", 44, ty + 50, Draw.L, 500, 32, p.text2);
        d.label(set.tyre, 16 + tw - 26, ty + 50, Draw.R, 500, 28, p.text2);
        for (int i = 0; i < 4; i++) {
            String pn = "001_Tire Pressure " + TYRE[i];
            float x = 44 + i * (tw - 40) / 4;
            d.value(tyre(v(pn)), "", x, ty + (split ? 122 : 146), 66, 28, 600, false, Draw.L, p.text, st(pn, true), false);
            d.label(tn[i], x, ty + (split ? 158 : 188), Draw.L, 500, 28, p.text2);
            double tc = v("001_Tire Temperature " + TYRE[i]);
            if (!Double.isNaN(tc)) d.label(f(temp(tc), 0) + set.temp, x, ty + (split ? 192 : 226), Draw.L, 500, 28, p.text2);
        }
        String out = f(power(v(MAX_OUT)), 0), in = f(power(v(MAX_IN)), 0);
        String front = Double.isNaN(v(RPM_FRONT)) ? "" : f(Math.abs(v(RPM_FRONT)), 0), rear = Double.isNaN(v(RPM_REAR)) ? "" : f(Math.abs(v(RPM_REAR)), 0);
        if (split) {
            big(16, 228, 973, 163, "12 V battery", f(v(AUX), 1), "V", 72, st(AUX, true));
            voltGraph(330, 256, 560, 82, "7 days ago");
            pair(16, 403, 316, 163, "Battery temp.", f(temp(lo), 0), f(temp(hi), 0), set.temp, "Lowest", "Highest", 50, st(T_MAX));
            pair(344, 403, 317, 163, "Battery allows", out, in, set.power, "Out", "In", 50, st(MAX_OUT));
            pair(673, 403, 316, 163, "Cells", f(v(CELL_MIN), 2), f(v(CELL_MAX), 2), "V", "Lowest", "Highest", 50, st(CELL_MAX));
            return;
        }
        big(902, 16, 874, 262, "12 V battery", f(v(AUX), 1), "V", 104, st(AUX, true));
        voltGraph(1250, 48, 430, 168, "7 days ago");
        hit(896, 10, 886, 274, () -> screen = VOLT);
        big(1433.6f, 290, 342.4f, 262, "Battery health", f(v(SOH), 1), "%", 84, st(SOH, true));
        pair(16, 290, 342.4f, 262, "Battery temp.", f(temp(lo), 0), f(temp(hi), 0), set.temp, "Lowest", "Highest", 72, st(T_MAX));
        pair(370.4f, 290, 342.4f, 262, "Battery allows", out, in, set.power, "Out", "In", 72, st(MAX_OUT));
        pair(724.8f, 290, 342.4f, 262, "Cells", f(v(CELL_MIN), 2), f(v(CELL_MAX), 2), "V", "Lowest", "Highest", 60, st(CELL_MAX));
        pair(1079.2f, 290, 342.4f, 262, "Motors", front, rear, "rpm", "Front", "Rear", 52, st(RPM_REAR));
        hit(10, 10, 886, 274, () -> screen = TYRES);
        final int[] page = {TEMP, ALLOWS, CELLS, MOTORS, HEALTH};
        for (int i = 0; i < 5; i++) {
            final int k = i;
            hit(10 + i * 354.4f, 284, 354.4f, 274, () -> screen = page[k]);
        }
        go(16, 874, "Settings", () -> screen = MENU);
        go(902, 874, "Debug", () -> screen = DEBUG);
    }

    /** The 12 V battery over time. Grey joins the times the app was not reading the car. */
    void voltGraph(float x, float y, float w, float h, String since) {
        if (volts.isEmpty()) {
            d.label("Collecting readings", x + w / 2, y + h / 2 + 10, Draw.C, 500, 28, p.text2);
            return;
        }
        double lo = 99, hi = 0;
        for (double[] q : volts) { lo = Math.min(lo, q[2]); hi = Math.max(hi, q[3]); }
        boolean levels = h > 200;
        if (levels) { lo = Math.min(lo, 12); hi = Math.max(hi, 13); }
        lo = Math.floor(lo * 2) / 2;
        hi = Math.max(lo + 1, Math.ceil(hi * 2) / 2);
        double step = hi - lo <= 2 && h > 200 ? 0.5 : h > 200 ? 1 : hi - lo;
        for (double g = lo; g < hi + 0.01; g += step) {
            float gy = (float) (y + h - (g - lo) / (hi - lo) * h);
            d.line(x, gy, x + w, gy, p.border, 1.5f);
            d.label(f(g, 1), x + w + 14, gy + 10, Draw.L, 500, 28, p.text2);
        }
        d.label(since, x, y + h + 38, Draw.L, 500, 28, p.text2);
        d.label("Now", x + w, y + h + 38, Draw.R, 500, 28, p.text2);
        if (levels) for (double g : new double[]{History.VOLTS_GOOD, History.VOLTS_LOW}) {
            float gy = (float) (y + h - (g - lo) / (hi - lo) * h);
            d.dashed(x, gy, x + w, gy, voltColor(g - (g == History.VOLTS_LOW ? 0.05 : 0)), 2);
        }
        double gap = Math.max(20 * 60_000, (voltTo - voltFrom) / 100.0);
        float px = 0, py = 0;
        for (int i = 0; i < volts.size(); i++) {
            double[] q = volts.get(i);
            float cx = (float) (x + (q[0] - voltFrom) / (voltTo - voltFrom) * w), cy = (float) (y + h - (q[1] - lo) / (hi - lo) * h);
            boolean before = i > 0 && q[0] - volts.get(i - 1)[0] <= gap;
            boolean after = i + 1 < volts.size() && volts.get(i + 1)[0] - q[0] <= gap;
            if (i > 0 && !before) d.line(px, py, cx, cy, p.borderStrong, 2.5f);
            if (before) d.plot(new float[]{px, py, cx, cy}, voltColor((q[1] + volts.get(i - 1)[1]) / 2), 5, 0, 0);
            if (!before && !after) d.dot(cx, cy, 4, voltColor(q[1]));
            px = cx; py = cy;
        }
        end(px, py, voltColor(volts.get(volts.size() - 1)[1]));
    }

    static final String[] VOLT_LEVEL = {"Good", "Fair", "Low"};

    int voltColor(double volts) {
        int i = History.voltLevel(volts);
        return i == 0 ? p.charge : i == 1 ? p.warning : p.critical;
    }

    void voltPage() {
        History.VoltStats q = hist().voltStats(voltFrom);
        double now = v(AUX);
        int s = st(AUX, true);
        panel(16, 560, "12 V battery");
        d.value(f(now, 1), "V", 42, 200, 140, 44, 600, false, Draw.L, p.text, s, false);
        if (s != Draw.NODATA) {
            d.dot(56, 242, 10, s == Draw.NORMAL ? voltColor(now) : p.text3);
            d.label(VOLT_LEVEL[History.voltLevel(now)] + (s == Draw.NORMAL ? "" : ", last reading"), 80, 253, Draw.L, 600, 32, p.text);
        }
        d.line(44, 282, 548, 282, p.border, 2);
        double[] x = {q.running, q.afterParking, q.lowest, q.highest};
        String[] name = {"When running", "After parking", "Lowest", "Highest"};
        for (int i = 0; i < 4; i++)
            figure(name[i], Double.isNaN(x[i]) ? "–" : f(x[i], 1), "V", 44 + i % 2 * 266, 330 + i / 2 * 128, 58);

        panel(588, 1188, "Voltage over time");
        d.label("Grey: app was closed", 1748, 66, Draw.R, 500, 28, p.text2);
        final String[] span = {"24 hours", "7 days", set.keepDays + " days"};
        voltGraph(620, 100, 1040, 300, span[trendRange] + " ago");
        voltShare(q, 620, 476, 1128);
        button(16, 604, 560, 100, "Back to Car", false, () -> screen = CAR);
        ranges(902, 604, 874, 100);
    }

    /** How much of the time the battery was at each level. */
    void voltShare(History.VoltStats q, float x, float y, float cw) {
        String[] range = {f(History.VOLTS_GOOD, 1) + " V and up", f(History.VOLTS_LOW, 1) + " to " + f(History.VOLTS_GOOD, 1) + " V", "Below " + f(History.VOLTS_LOW, 1) + " V"};
        int[] col = {p.charge, p.warning, p.critical};
        d.card(x, y, cw, 20, 10, p.track, 0, 0);
        float at = x;
        for (int i = 0; i < 3; i++) {
            float w = (float) (q.share(i) / 100 * cw);
            if (w >= 1) d.card(at, y, Math.max(4, w - 3), 20, 6, col[i], 0, 0);
            at += w;
            float cx = x + i * cw / 3;
            d.dot(cx + 9, y + 57, 9, col[i]);
            d.label(VOLT_LEVEL[i] + " " + f(q.share(i), 0) + "%", cx + 30, y + 67, Draw.L, 600, 30, p.text);
            d.label(range[i], cx + 30, y + 102, Draw.L, 500, cw > 900 ? 27 : 25, p.text2);
        }
    }

    // ---- pages behind the other tiles ----

    int orange() { return p == Palette.LIGHT ? 0xFFB34700 : 0xFFFF9A4D; }

    void key(float right, String name, int col) {
        d.label(name, right, 66, Draw.R, 500, 28, p.text2);
        d.card(right - d.width(name) - 46, 52, 34, 10, 5, col, 0, 0);
    }

    interface Conv { double of(double x); }

    /** One or two readings over time on one scale. Grey joins the times the app was closed. */
    void trendGraph(List<double[]> rows, int a, int b, Conv conv, double least, long from, long to, String since,
                            float x, float y, float w, float h) {
        d.label(since, x, y + h + 38, Draw.L, 500, 28, p.text2);
        d.label("Now", x + w, y + h + 38, Draw.R, 500, 28, p.text2);
        double lo = Double.NaN, hi = Double.NaN;
        for (double[] q : rows)
            for (int k = a; k <= b; k++) {
                double c = conv.of(q[k]);
                if (!(c >= lo) && !Double.isNaN(c)) lo = c;
                if (!(c <= hi) && !Double.isNaN(c)) hi = c;
            }
        if (Double.isNaN(hi)) {
            d.label("Collecting readings", x + w / 2, y + h / 2 + 10, Draw.C, 500, 30, p.text2);
            return;
        }
        double s = step(Math.max(least, hi - lo), h > 240 ? 5 : 3);
        lo = Math.floor(lo / s + 1e-6) * s;
        hi = Math.max(lo + Math.ceil(least / s - 1e-6) * s, Math.ceil(hi / s - 1e-6) * s);
        for (double g = lo; g < hi + s / 2; g += s) {
            float gy = (float) (y + h - (g - lo) / (hi - lo) * h);
            d.line(x, gy, x + w, gy, p.border, 1.5f);
            d.label(f(g, s < 0.095 ? 2 : s < 0.95 ? 1 : 0), x + w + 14, gy + 10, Draw.L, 500, 28, p.text2);
        }
        double gap = Math.max(20 * 60_000, (to - from) / 60.0);
        for (int k = b; k >= a; k--) {
            int col = k == a ? p.drive : orange();
            float px = Float.NaN, py = 0;
            double was = 0;
            for (double[] q : rows) {
                double c = conv.of(q[k]);
                if (Double.isNaN(c)) continue;
                float cx = (float) (x + (q[0] - from) / (to - from) * w), cy = (float) (y + h - (c - lo) / (hi - lo) * h);
                if (!Float.isNaN(px)) {
                    if (q[0] - was > gap) d.line(px, py, cx, cy, p.borderStrong, 2.5f);
                    else d.plot(new float[]{px, py, cx, cy}, col, 5, 0, 0);
                }
                px = cx; py = cy; was = q[0];
            }
            end(px, py, col);
        }
    }

    String[] spans() { return new String[]{"24 hours", "7 days", set.keepDays + " days"}; }

    void pageButtons(boolean ranges) {
        button(16, 604, 560, 100, "Back to Car", false, () -> screen = CAR);
        if (ranges) ranges(902, 604, 874, 100);
    }

    String n(String name, int dp) { return Double.isNaN(v(name)) ? "–" : f(v(name), dp); }

    void tempPage() {
        String u = set.temp;
        panel(16, 560, "Battery temperature");
        d.value(f(temp(v(T_AVG)), 0), u, 42, 200, 140, 44, 600, false, Draw.L, p.text, st(T_AVG), false);
        d.label("Average now", 44, 252, Draw.L, 500, 30, p.text2);
        d.line(44, 282, 548, 282, p.border, 2);
        figure("Lowest", f(temp(v(T_MIN)), 0), u, 44, 330, 58);
        figure("Highest", f(temp(v(T_MAX)), 0), u, 310, 330, 58);
        figure("Outside", f(temp(v(OUTSIDE)), 0), u, 44, 458, 58);
        figure("Cabin", f(temp(v(CABIN)), 0), u, 310, 458, 58);
        panel(588, 1188, "Over time");
        key(1748, "Highest", orange());
        key(1570, "Lowest", p.drive);
        trendGraph(packRows, 1, 2, this::temp, 4, voltFrom, voltTo, spans()[trendRange] + " ago", 620, 100, 1060, 230);
        d.label("Each module now, " + u, 616, 426, Draw.L, 500, 28, p.text2);
        for (int i = 0; i < 16; i++) {
            float x = 616 + i % 8 * 142, y = 442 + i / 8 * 70;
            String m = String.format(Locale.ROOT, "000_Battery Pack B%02d", i + 1);
            d.card(x, y, 134, 62, 14, p.subtle, 0, 0);
            d.label("" + (i + 1), x + 14, y + 41, Draw.L, 500, 24, p.text2);
            d.label(n(m, 0).equals("–") ? "–" : f(temp(v(m)), 0), x + 120, y + 43, Draw.R, 600, 34, p.text);
        }
        pageButtons(true);
    }

    void cellPage() {
        double lo = v(CELL_MIN), hi = v(CELL_MAX);
        panel(16, 560, "Cells");
        d.value(Double.isNaN(hi - lo) ? "" : f((hi - lo) * 1000, 0), "mV", 42, 200, 140, 44, 600, false, Draw.L, p.text, st(CELL_MAX), false);
        d.label("Between lowest and highest", 44, 252, Draw.L, 500, 30, p.text2);
        d.line(44, 282, 548, 282, p.border, 2);
        figure("Lowest", f(lo, 2), "V", 44, 330, 58);
        figure("Highest", f(hi, 2), "V", 310, 330, 58);
        figure("Lowest is cell", n("000_Minimum Cell Voltage No", 0), "", 44, 458, 58);
        figure("Highest is cell", n("000_Maximum Cell Voltage No", 0), "", 310, 458, 58);
        panel(588, 1188, "Over time, V");
        key(1748, "Highest", orange());
        key(1570, "Lowest", p.drive);
        trendGraph(packRows, 3, 4, c -> c, 0.1, voltFrom, voltTo, spans()[trendRange] + " ago", 620, 110, 1060, 400);
        pageButtons(true);
    }

    void healthPage() {
        panel(16, 560, "Battery health");
        d.value(f(v(SOH), 1), "%", 42, 200, 140, 44, 600, false, Draw.L, p.text, st(SOH, true), false);
        d.label("As reported by the car", 44, 252, Draw.L, 500, 30, p.text2);
        d.line(44, 282, 548, 282, p.border, 2);
        figure("Charged in total", n("000_Cumulative Energy Charged", 0), "kWh", 44, 330, 50);
        figure("Used in total", n("000_Cumulative Energy Discharged", 0), "kWh", 310, 330, 50);
        figure("Most worn cell", n("000_Maximum Deterioration Cell No", 0), "", 44, 458, 58);
        figure("Odometer", Double.isNaN(v("001_Odometer")) ? "–" : f(dist(v("001_Odometer")), 0), distUnit(), 310, 458, 50);
        panel(588, 1188, "Over time, %");
        trendGraph(packRows, 5, 5, c -> c, 2, voltFrom, voltTo, spans()[trendRange] + " ago", 620, 110, 1060, 400);
        pageButtons(true);
    }

    void allowPage() {
        panel(16, 560, "Battery allows");
        figure("Out, for driving", f(power(v(MAX_OUT)), 0), set.power, 44, 120, 110);
        figure("In, for charging and regen", f(power(v(MAX_IN)), 0), set.power, 44, 300, 110);
        d.label("Set by the car. Changes with the", 44, 500, Draw.L, 500, 28, p.text2);
        d.label("battery's temperature and charge.", 44, 538, Draw.L, 500, 28, p.text2);
        panel(588, 1188, "Over time, " + set.power);
        key(1748, "In", orange());
        key(1640, "Out", p.drive);
        trendGraph(packRows, 6, 7, this::power, 50, voltFrom, voltTo, spans()[trendRange] + " ago", 620, 110, 1060, 400);
        pageButtons(true);
    }

    void motorPage() {
        panel(16, 560, "Motors");
        figure("Front", Double.isNaN(v(RPM_FRONT)) ? "–" : f(Math.abs(v(RPM_FRONT)), 0), "rpm", 44, 120, 110);
        figure("Rear", Double.isNaN(v(RPM_REAR)) ? "–" : f(Math.abs(v(RPM_REAR)), 0), "rpm", 44, 300, 110);
        panel(588, 1188, "Last five minutes, rpm");
        key(1748, "Rear", orange());
        key(1610, "Front", p.drive);
        trendGraph(recent, 4, 5, c -> c, 1000, recentTo - Recent.SPAN_MS, recentTo, "5 min ago", 620, 110, 1040, 400);
        pageButtons(false);
    }

    // ---- opening another app beside this one ----

    static final class App {
        String pkg, name;
        android.graphics.drawable.Drawable icon;
    }

    void openChooser() {
        android.content.pm.PackageManager pm = getContext().getPackageManager();
        List<String> used = java.util.Arrays.asList(set.beside.split(","));
        apps.clear();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (android.content.pm.ResolveInfo q : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
            App a = new App();
            a.pkg = q.activityInfo.packageName;
            if (a.pkg.equals(getContext().getPackageName()) || !seen.add(a.pkg)) continue;
            a.name = String.valueOf(q.loadLabel(pm));
            a.icon = q.loadIcon(pm);
            apps.add(a);
        }
        // Last used first, then by name
        apps.sort((a, b) -> {
            int i = used.indexOf(a.pkg), j = used.indexOf(b.pkg);
            if (i != j) return Integer.compare(i < 0 ? 99 : i, j < 0 ? 99 : j);
            return a.name.compareToIgnoreCase(b.name);
        });
        appPage = 0;
        choosing = true;
    }

    void chooser() {
        final int pages = Math.max(1, (apps.size() + 9) / 10);
        d.card(0, 0, 1920, 720, 0, 0xB8000000, 0, 0);
        hits.clear();
        hit(0, 0, 1920, 720, () -> choosing = false);
        front(40, 24, 1736, 672, () -> { });
        d.card(40, 24, 1736, 672, 36, p.card, p.border, 2);
        d.label("Open on the right", 84, 102, Draw.L, 600, 44, p.text);
        if (pages > 1) {
            d.card(1180, 48, 270, 84, 22, p.subtle, 0, 0);
            d.label("More apps", 1315, 101, Draw.C, 600, 32, p.text);
            front(1170, 36, 290, 108, () -> appPage = (appPage + 1) % pages);
        }
        d.card(1472, 48, 270, 84, 22, p.subtle, 0, 0);
        d.label("Cancel", 1607, 101, Draw.C, 600, 32, p.text);
        front(1462, 36, 290, 108, () -> choosing = false);
        for (int i = 0; i < 10 && appPage * 10 + i < apps.size(); i++) {
            final App a = apps.get(appPage * 10 + i);
            float x = 74 + i % 5 * 336, y = 152 + i / 5 * 264;
            d.card(x, y, 324, 252, 26, p.bg, 0, 0);
            a.icon.setBounds((int) x + 104, (int) y + 34, (int) x + 220, (int) y + 150);
            a.icon.draw(d.c);
            d.font(500, 32, false);
            d.text(d.fit(a.name, 296), x + 162, y + 208, Draw.C, p.text);
            front(x, y, 330, 258, () -> {
                choosing = false;
                List<String> used = new ArrayList<>(java.util.Arrays.asList(set.beside.split(",")));
                used.remove(a.pkg);
                used.add(0, a.pkg);
                set.beside = String.join(",", used.subList(0, Math.min(5, used.size())));
                set.save();
                ((MainActivity) getContext()).openBeside(a.pkg);
            });
        }
    }

    History hist() { return demo != null ? demoHistory : history; }

    // ---- shared controls for the detail pages ----

    void button(float x, float y, float w, float h, String s, boolean on, Runnable r) {
        d.card(x, y, w, h, 24, on ? p.text : p.subtle, 0, 0);
        d.label(s, x + w / 2, y + h / 2 + 11, Draw.C, 600, 30, on ? p.bg : p.text);
        hit(x - 5, y - 5, w + 10, h + 10, r);
    }

    interface Pick { void set(String v); }

    void segments(float x, float y, float w, float h, String now, Pick pick, String... opts) {
        d.card(x, y, w, h, 24, p.subtle, 0, 0);
        float q = w / opts.length;
        for (int i = 0; i < opts.length; i++) {
            final String o = opts[i];
            boolean on = o.equals(now);
            if (on) d.card(x + i * q + 5, y + 5, q - 10, h - 10, 20, p.text, 0, 0);
            d.label(o, x + i * q + q / 2, y + h / 2 + 11, Draw.C, 600, 30, on ? p.bg : p.text);
            hit(x + i * q, y - 8, q, h + 16, () -> pick.set(o));
        }
    }

    void flip(float x, float y, boolean on, Runnable r) {
        d.label(on ? "On" : "Off", x - 22, y + 44, Draw.R, 600, 30, p.text2);
        d.card(x, y, 120, 66, 33, on ? p.charge : p.borderStrong, 0, 0);
        d.dot(x + (on ? 87 : 33), y + 33, 26, 0xFFFFFFFF);
        hit(x - 100, y - 12, 250, 90, () -> { r.run(); set.save(); });
    }

    void note(String s, float x, float y, float room) {
        d.font(500, 28, false);
        d.text(d.fit(s, room), x, y, Draw.L, p.text2);
    }

    /** A titled figure, as used in the side panels. */
    void figure(String name, String s, String unit, float x, float y, float size) {
        d.label(name, x, y, Draw.L, 500, 28, p.text2);
        d.value(s, unit, x - 2, y + size + 6, size, 30, 600, false, Draw.L, p.text, s.isEmpty() ? Draw.NODATA : Draw.NORMAL, false);
    }

    void panel(float x, float w, String title) {
        d.card(x, 16, w, 576, 26, p.card, 0, 0);
        d.label(title, x + 28, 66, Draw.L, 500, 32, p.text2);
    }

    void line(float[] xy, int col, float base) { d.plot(xy, col, 5, base, base > 0 ? tint(col) : 0); }

    void end(float x, float y, int col) {
        d.dot(x, y, 11, p.card);
        d.dot(x, y, 7.5f, col);
    }

    /** A dashed line with its own dash length; the short one reads as dots. */
    void dashes(float x1, float y1, float x2, float y2, int col, float on, float off) {
        float len = (float) Math.hypot(x2 - x1, y2 - y1);
        for (float a = 0; a < len; a += on + off) {
            float b = Math.min(len, a + on);
            d.line(x1 + (x2 - x1) * a / len, y1 + (y2 - y1) * a / len, x1 + (x2 - x1) * b / len, y1 + (y2 - y1) * b / len, col, 5);
        }
    }

    // ---- Trip details ----

    static final String[] TRIP_TAB = {"Overview", "Arrival", "Charge curves", "Where it went", "Parked losses"};

    void tripTabs() {
        for (int i = 0; i < 5; i++) {
            final int k = i;
            boolean on = screen == TRIPS ? i == 0 : i == energyPage + 1;
            button(16 + i * 354.4f, 604, 342.4f, 100, TRIP_TAB[i], on, () -> {
                screen = k == 0 ? TRIPS : ENERGY;
                if (k > 0) energyPage = k - 1;
            });
        }
    }

    void energy() {
        if (energyPage == 0) arrival();
        else if (energyPage == 1) curves();
        else if (energyPage == 2) whereItWent();
        else parked();
        tripTabs();
    }

    void arrival() {
        History.Route r = hist().route();
        panel(16, 560, "Battery on arrival");
        d.card(588, 16, 1188, 576, 26, p.card, 0, 0);
        if (r == null) {
            String[] s = {"Enter the distance that your map", "app shows. The battery you should", "arrive with is worked out from your",
                    "recent use, then checked against", "the real battery as you drive."};
            for (int i = 0; i < s.length; i++) d.label(s[i], 44, 134 + i * 44, Draw.L, 500, 30, p.text);
            button(40, 472, 512, 100, "Set distance", true, this::askDistance);
            d.label("No destination set", 1182, 314, Draw.C, 500, 32, p.text2);
            return;
        }
        double end = r.expected();
        d.value(end < 0 ? "0" : f(end, 0), "%", 42, 196, 150, 56, 600, false, Draw.L, p.text, Draw.NORMAL, false);
        figure("At the start", f(Math.max(0, r.predicted()), 0), "%", 44, 262, 60);
        figure("Distance left", f(dist(r.left()), dist(r.left()) < 10 ? 1 : 0), distUnit(), 310, 262, 60);
        String[] use = consumption(r.km < 0.5 ? r.use : r.kwh / r.km * 100);
        if (end < 0) figure("Short by", f(-end / 100 * History.usableKwh, 1), "kWh", 44, 392, 52);
        else figure(r.km < 0.5 ? "Your usual use" : "Used this trip", use[0], use[1], 44, 392, 52);
        button(40, 482, 250, 90, "Change", false, this::askDistance);
        button(302, 482, 250, 90, "End trip", false, () -> hist().endRoute());
        arrivalGraph(r, 588, 16, 1188, 576);
    }

    void arrivalGraph(History.Route r, float x, float y0, float cw, float ch) {
        boolean there = r.left() == 0, wide = cw > 900;
        double end = r.expected(), total = Math.max(1, dist(r.total));
        double top = Math.min(100, Math.ceil((r.startSoc + 1) / 20) * 20);
        for (double[] q : r.points) if (q[1] > top) top = 100;
        final float l = x + 112, w = cw - 158, b = y0 + ch - 72, h = ch - 176;
        for (double g = 0; g <= top; g += 20) {
            float y = (float) (b - g / top * h);
            d.line(l, y, l + w, y, p.border, 1);
            d.label(f(g, 0) + "%", l - 14, y + 10, Draw.R, 500, 28, p.text2);
        }
        double s = step(total, wide ? 5 : 3);
        for (double g = 0; g <= total * 0.94; g += s)
            d.label(f(g, 0) + " " + distUnit(), (float) (l + g / total * w), b + 46, g == 0 ? Draw.L : Draw.C, 500, 28, p.text2);
        float at = (float) (l + Math.min(1, dist(r.km) / total) * w), now = (float) (b - r.soc() / top * h);
        dashes(l, (float) (b - r.startSoc / top * h), l + w, (float) (b - Math.max(0, r.predicted()) / top * h), p.text2, 5, 12);
        float[] xy = new float[r.points.size() * 2];
        for (int i = 0; i < r.points.size(); i++) {
            xy[i * 2] = (float) (l + Math.min(1, dist(r.points.get(i)[0]) / total) * w);
            xy[i * 2 + 1] = (float) (b - r.points.get(i)[1] / top * h);
        }
        line(xy, p.drive, b);
        if (!there) dashes(at, now, l + w, (float) (b - Math.max(0, end) / top * h), p.drive, 18, 12);
        end(at, now, p.drive);
        String[] key = {"Actual", "Expected", "Predicted at start"};
        float[] kx = wide ? new float[]{x + 252, x + 452, x + 702} : new float[]{x + 24, x + 184, x + 378};
        for (int i = 0; i < 3; i++) {
            if (i == 0) d.line(kx[i], y0 + 38, kx[i] + 40, y0 + 38, p.drive, 5);
            else dashes(kx[i], y0 + 38, kx[i] + 40, y0 + 38, i == 1 ? p.drive : p.text2, i == 1 ? 15 : 5, i == 1 ? 10 : 12);
            d.label(key[i], kx[i] + 52, y0 + 48, Draw.L, 500, 28, p.text2);
        }
    }

    void curves() {
        List<History.Session> all = hist().sessions(30);
        d.card(16, 16, 1240, 576, 26, p.card, 0, 0);
        if (all.isEmpty()) {
            d.label("Draws itself the next time you charge", 636, 314, Draw.C, 500, 32, p.text2);
            panel(1268, 508, "No charges yet");
            return;
        }
        int at = 0;
        for (int i = 0; i < all.size(); i++) if (all.get(i).start == pickedSession) at = i;
        History.Session s = all.get(at);
        SimpleDateFormat day = new SimpleDateFormat("d MMM  HH:mm", Locale.ENGLISH);
        // Three at a time; picking the last one brings the next into view.
        int from = Math.max(0, Math.min(at - 1, all.size() - 3));
        for (int i = from; i < Math.min(all.size(), from + 3); i++) {
            final History.Session q = all.get(i);
            float y = 16 + (i - from) * 196;
            boolean on = i == at;
            d.card(1268, y, 508, 184, 26, on ? p.text : p.card, 0, 0);
            d.label(day.format(new Date(q.start)), 1298, y + 62, Draw.L, 600, 34, on ? p.bg : p.text);
            d.label(q.fast() ? "DC" : "AC", 1746, y + 62, Draw.R, 600, 32, on ? p.bg : p.text2);
            d.label(f(q.first()[2], 0) + " → " + f(q.last()[2], 0) + "%", 1298, y + 142, Draw.L, 600, 32, on ? p.bg : p.text2);
            d.label(f(q.added(), 1) + " kWh", 1746, y + 142, Draw.R, 600, 32, on ? p.bg : p.text2);
            hit(1262, y - 6, 520, 196, () -> pickedSession = q.start);
        }
        curveGraph(s, 16, 16, 1240, 576);
    }

    void curveGraph(History.Session s, float x, float y0, float cw, float ch) {
        boolean wide = cw > 900;
        long min = Math.round(s.hours() * 60);
        double peak = power(s.peak());
        String[] name = {"Peak", "Average", "Added", "Time"}, unit = {set.power, set.power, "kWh", "h"};
        String[] val = {f(peak, peak < 10 ? 1 : 0), "", f(s.added(), 1), min / 60 + ":" + String.format(Locale.ROOT, "%02d", min % 60)};
        if (s.hours() > 0.02) val[1] = f(power(s.added() / s.hours()), peak < 10 ? 1 : 0);
        for (int i = 0; i < 4; i++) figure(name[i], val[i], unit[i], x + 28 + (wide ? i * 300 : i % 2 * 350), y0 + 46 + (wide ? 0 : i / 2 * 112), wide ? 68 : 60);

        double st = step(peak * 1.02, 3), hi = Math.max(st, Math.ceil(peak * 1.02 / st) * st);
        final float l = x + 104, w = cw - 150, b = y0 + ch - 62, h = ch - (wide ? 226 : 340);
        for (double g = 0; g <= hi + st / 100; g += st) {
            float y = (float) (b - g / hi * h);
            d.line(l, y, l + w, y, p.border, 1);
            d.label(f(g, st < 1 ? 1 : 0), l - 14, y + 10, Draw.R, 500, 28, p.text2);
        }
        for (int g = 0; g <= 100; g += 25)
            d.label(g + "%", l + g / 100f * w, b + 44, g == 0 ? Draw.L : g == 100 ? Draw.R : Draw.C, 500, 28, p.text2);
        float[] xy = new float[s.points.size() * 2];
        for (int i = 0; i < s.points.size(); i++) {
            xy[i * 2] = (float) (l + s.points.get(i)[2] / 100 * w);
            xy[i * 2 + 1] = (float) (b - Math.max(0, power(s.points.get(i)[3])) / hi * h);
        }
        line(xy, p.charge, b);
        end(xy[xy.length - 2], xy[xy.length - 1], p.charge);
    }

    void whereItWent() {
        for (int i = 0; i < 2; i++) used(i, 16 + i * 886, 16, 874);
    }

    /** Needs 576 of height. */
    void used(int i, float x, float y0, float cw) {
            History.Trip t = hist().trip(i == 1);
            float l = x + 28, w = cw - 56;
            d.card(x, y0, cw, 576, 26, p.card, 0, 0);
            d.label(i == 0 ? "Since start" : "Since last charge", l, y0 + 50, Draw.L, 500, 32, p.text2);
            d.label("Estimate, " + f(dist(t.km), 1) + " " + distUnit(), l + w, y0 + 50, Draw.R, 500, 28, p.text2);
            d.value(f(t.kwh, 1), "kWh", l - 2, y0 + 136, 92, 40, 600, false, Draw.L, p.text, Draw.NORMAL, false);
            if (t.kwh < 0.1 || t.km < 0.5) {
                d.label("Fills in after the first 500 m of driving", l, y0 + 314, Draw.L, 500, 30, p.text2);
                return;
            }
            double[] q = {t.driving(), t.climate, t.elevation()};
            String[] name = {"Driving", "Climate and electronics", q[2] < 0 ? "Given back going downhill" : "Climbing"};
            double lo = Math.min(0, Math.min(q[0], q[2])), hi = Math.max(0.1, Math.max(q[0], Math.max(q[1], q[2])));
            float zero = (float) (l - lo / (hi - lo) * w);
            for (int k = 0; k < 3; k++) {
                float y = y0 + 180 + k * 92, len = (float) (Math.abs(q[k]) / (hi - lo) * w);
                boolean none = k == 2 && Double.isNaN(t.climb());
                d.label(name[k], l, y + 24, Draw.L, 600, 30, p.text);
                d.label(none ? "No GPS yet" : f(q[k], 1) + " kWh   " + f(q[k] / t.kwh * 100, 0) + "%", l + w, y + 24, Draw.R, 600, 30, p.text);
                d.card(l, y + 38, w, 24, 6, p.subtle, 0, 0);
                if (!none) d.card(q[k] < 0 ? zero - len : zero, y + 38, Math.max(4, len), 24, 6, q[k] < 0 ? p.regen : p.drive, 0, 0);
            }
            figure("Recovered by braking", f(t.regen, 1), "kWh", l, y0 + 490, 50);
            figure("Height change", signed(t.climb(), 0), "m", x + cw / 2 + 10, y0 + 490, 50);
    }

    void parked() {
        List<double[]> all = hist().parks(10_000);
        panel(16, 560, "Lost while parked");
        panel(588, 1188, "Each time, newest first");
        if (all.isEmpty()) {
            String[] s = {"Fills in after the car has been", "parked for over an hour without", "charging."};
            for (int i = 0; i < 3; i++) d.label(s[i], 44, 134 + i * 44, Draw.L, 500, 30, p.text);
            d.label("Nothing recorded yet", 1182, 314, Draw.C, 500, 32, p.text2);
            return;
        }
        String[] q = parkFacts(all);
        d.value(q[0], "Wh a day", 42, 206, 130, 44, 600, false, Draw.L, p.text, Draw.NORMAL, false);
        d.line(44, 256, 548, 256, p.border, 2);
        figure("Battery a day", q[1], "%", 44, 310, 58);
        figure("Parked for", q[2], "h", 310, 310, 58);
        figure("Last time", q[3], "Wh", 44, 448, 58);
        figure("Of the battery", q[4], "%", 310, 448, 58);
        parkList(all, 588, 16, 1188, 576);
    }

    /** The car's energy counter moves in steps of 0.1 kWh, so a stop it did not move in lost less than one step. */
    static final double PARK_STEP = 0.1;

    static String wh(double kwh) { return kwh < PARK_STEP / 2 ? "<" + f(PARK_STEP * 1000, 0) : f(kwh * 1000, 0); }

    static String whPercent(double kwh) {
        boolean under = kwh < PARK_STEP / 2;
        return (under ? "<" : "") + f((under ? PARK_STEP : kwh) / History.usableKwh * 100, 2);
    }

    /** Wh a day, % a day, then hours, Wh and % of the last stop. */
    static String[] parkFacts(List<double[]> all) {
        double kwh = 0, hours = 0;
        for (double[] q : all) { kwh += q[4]; hours += (q[1] - q[0]) / 3.6e6; }
        boolean under = kwh < PARK_STEP / 2;
        double day = (under ? PARK_STEP * all.size() : kwh) / hours * 24;
        double[] last = all.get(all.size() - 1);
        String less = under ? "<" : "";
        return new String[]{less + f(day * 1000, 0), less + f(day / History.usableKwh * 100, 2),
                f((last[1] - last[0]) / 3.6e6, 0), wh(last[4]), whPercent(last[4])};
    }

    /** The latest stops, newest first. */
    void parkList(List<double[]> all, float x, float y0, float cw, float ch) {
        boolean wide = cw > 900;
        float l = x + 28, r = x + cw - 28, row = wide ? 68 : 108, top = y0 + 78;
        int n = Math.min(all.size(), (int) ((ch - 78 - 62) / row));
        SimpleDateFormat day = new SimpleDateFormat("d MMM  H:mm", Locale.ENGLISH);
        for (int i = 0; i < n; i++) {
            double[] q = all.get(all.size() - 1 - i);
            float y = top + i * row;
            String when = day.format(new Date((long) q[0])) + "  to  " + day.format(new Date((long) q[1]));
            String hours = f((q[1] - q[0]) / 3.6e6, 0) + " h";
            if (i > 0) d.line(l, y, r, y, p.border, 2);
            if (wide) {
                d.label(when, l, y + 45, Draw.L, 500, 30, p.text);
                d.label(hours, l + 610, y + 45, Draw.R, 500, 30, p.text2);
                d.label(wh(q[4]) + " Wh", l + 880, y + 45, Draw.R, 600, 32, p.text);
                d.label(whPercent(q[4]) + "%", r, y + 45, Draw.R, 600, 32, p.text);
            } else {
                d.label(when, l, y + 42, Draw.L, 500, 28, p.text2);
                d.label(hours, l, y + 86, Draw.L, 600, 32, p.text);
                d.label(wh(q[4]) + " Wh", l + (r - l) * 0.62f, y + 86, Draw.R, 600, 32, p.text);
                d.label(whPercent(q[4]) + "%", r, y + 86, Draw.R, 600, 32, p.text);
            }
        }
        d.label("The car counts in steps of " + f(PARK_STEP * 1000, 0) + " Wh", l, y0 + ch - 24, Draw.L, 500, 28, p.text2);
    }

    // ---- Tyre graphs ----

    boolean tyreHeat;

    void tyres() {
        for (int a = 0; a < 2; a++) axle(a, 16 + a * 886, 16, 874, 576);
        button(16, 604, 270, 100, "Back to Car", false, () -> screen = CAR);
        tyreKind(298, 604, 592, 100);
        ranges(902, 604, 874, 100);
    }

    void tyreKind(float x, float y, float w, float h) {
        segments(x, y, w, h, tyreHeat ? "Temperature" : "Pressure", s -> tyreHeat = s.equals("Temperature"), "Pressure", "Temperature");
    }

    void ranges(float x, float y, float w, float h) {
        final String[] span = spans();
        segments(x, y, w, h, span[trendRange], s -> trendRange = s.equals(span[0]) ? 0 : s.equals(span[1]) ? 1 : 2, span);
    }

    void axle(int a, float x, float y0, float cw, float ch) {
        final int[] cols = {p.drive, p == Palette.LIGHT ? 0xFFB34700 : 0xFFFF9A4D};
        // Both axles share one scale so the graphs can be compared.
        double lo = Double.NaN, hi = Double.NaN;
        for (double[] r : trend)
            for (int i = 0; i < 4; i++) {
                double q = tyreHeat ? temp(r[5 + i]) : tyreUnits(r[1 + i]);
                if (!(q >= lo) && !Double.isNaN(q)) lo = q;
                if (!(q <= hi) && !Double.isNaN(q)) hi = q;
            }
        double[] steps = tyreHeat ? new double[]{5, 10, 20, 50} : set.tyre.equals("bar") ? new double[]{0.1, 0.2, 0.5, 1}
                : set.tyre.equals("psi") ? new double[]{1, 2, 5, 10} : new double[]{10, 20, 50, 100};
        double step = steps[3];
        for (int i = 3; i >= 0; i--) if (Math.ceil(hi / steps[i]) - Math.floor(lo / steps[i]) <= 4) step = steps[i];
        lo = Math.floor(lo / step + 1e-6) * step;
        hi = Math.max(lo + 2 * step, Math.ceil(hi / step - 1e-6) * step);
            float l = x + 110, w = cw - 140, b = y0 + ch - 82, h = ch - 296;
            d.card(x, y0, cw, ch, 26, p.card, 0, 0);
            for (int i = 0; i < 2; i++) {
                String t = TYRE[a * 2 + i], n = (tyreHeat ? "001_Tire Temperature " : "001_Tire Pressure ") + t;
                float tx = x + 28 + i * (cw / 2 - 19);
                d.card(tx, y0 + 26, 34, 10, 5, cols[i], 0, 0);
                d.label((a == 0 ? "Front " : "Rear ") + (i == 0 ? "left" : "right"), tx + 46, y0 + 40, Draw.L, 500, 30, p.text2);
                d.value(tyreHeat ? f(temp(v(n)), 0) : tyre(v(n)), tyreHeat ? set.temp : set.tyre, tx - 2, y0 + 134, 92, 38, 600, false, Draw.L,
                        p.text, st(n, true), false);
            }
            if (trend.size() < 2) {
                d.label("Collecting readings", x + cw / 2, y0 + ch * 0.63f, Draw.C, 500, 30, p.text2);
                return;
            }
            for (double g = lo; g < hi + step / 2; g += step) {
                float y = (float) (b - (g - lo) / (hi - lo) * h);
                d.line(l, y, l + w, y, p.border, 1);
                d.label(f(g, step < 1 ? 1 : 0), l - 16, y + 10, Draw.R, 500, 28, p.text2);
            }
            d.label(trendRange == 0 ? "24 hours ago" : (trendRange == 1 ? 7 : set.keepDays) + " days ago", l, y0 + ch - 30, Draw.L, 500, 28, p.text2);
            d.label("Now", l + w, y0 + ch - 30, Draw.R, 500, 28, p.text2);
            for (int i = 0; i < 2; i++) {
                float[] xy = new float[trend.size() * 2];
                for (int k = 0; k < trend.size(); k++) {
                    double[] r = trend.get(k);
                    double q = tyreHeat ? temp(r[5 + a * 2 + i]) : tyreUnits(r[1 + a * 2 + i]);
                    xy[k * 2] = (float) (l + (r[0] - trendFrom) / (trendTo - trendFrom) * w);
                    xy[k * 2 + 1] = (float) (b - (q - lo) / (hi - lo) * h);
                }
                line(xy, cols[i], 0);
                if (!Float.isNaN(xy[xy.length - 1])) end(xy[xy.length - 2], xy[xy.length - 1], cols[i]);
            }
    }

    // ---- Debug ----

    boolean showLog;

    void debug() {
        boolean recon = !online && !asleep && ObdService.running;
        int live = 0;
        for (PidTemplate.Pid q : tiles) if (st(q.name) == Draw.NORMAL) live++;
        String volts = ObdService.adapterVolts.replaceFirst("\\s*V$", "");
        String[] name = {"Adapter", "Live", "One round", "Dropouts", "Adapter supply"};
        String[] now = {online ? "Connected" : recon ? "Connecting" : asleep ? "Car asleep" : "Stopped", live + " of " + tiles.size(),
                online ? f(ObdService.cycleMs / 1000.0, 1) + " s" : "–", "" + ObdService.reconnects, volts.isEmpty() ? "–" : volts + " V"};
        for (int i = 0; i < 5; i++) {
            float x = 16 + i * 354.4f;
            d.card(x, 16, 342.4f, 118, 24, p.card, 0, 0);
            d.label(name[i], x + 26, 58, Draw.L, 500, 28, p.text2);
            d.label(now[i], x + 26, 110, Draw.L, 600, 38, i > 0 ? p.text : online ? p.regen : p.text2);
        }
        segments(16, 604, 640, 100, showLog ? "Adapter log" : "Readings", s -> showLog = s.equals("Adapter log"), "Readings", "Adapter log");
        if (showLog) adapterLog();
        else readings();
        button(1434, 604, 342, 100, ObdService.running ? "Stop reading" : "Start reading", false, () -> {
            Intent i = new Intent(getContext(), ObdService.class);
            if (ObdService.running) getContext().stopService(i);
            else getContext().startForegroundService(i);
        });
    }

    /** Three across; drag or use the buttons to scroll. */
    void readings() {
        float max = Math.max(0, (tiles.size() + 2) / 3 * 90 - 450);
        debugScroll = Math.max(0, Math.min(max, debugScroll));
        d.c.save();
        d.c.clipRect(16, 146, 1776, 588);
        for (int i = (int) (debugScroll / 90) * 3; i < tiles.size(); i++) {
            float x = 16 + i % 3 * 590.7f, y = 146 + i / 3 * 90 - debugScroll;
            if (y > 588) break;
            PidTemplate.Pid q = tiles.get(i);
            int s = st(q.name, true);
            double val = v(q.name);
            String txt = val == Math.rint(val) ? f(val, 0) : f(val, Math.abs(val) >= 100 ? 1 : 2);
            if (q.coded()) txt = q.text(val);
            else if (!q.unit.isEmpty()) txt += " " + (q.unit.equals("C") ? "°C" : q.unit);
            if (s == Draw.NODATA) txt = "–";
            d.card(x, y, 578.7f, 82, 20, p.card, 0, 0);
            d.font(600, 34, false);
            float w = d.width(txt);
            d.text(txt, x + 554, y + 53, Draw.R, s == Draw.NORMAL ? p.text : s == Draw.STALE ? p.stale : p.text3);
            d.font(500, 30, false);
            d.text(d.fit(q.label, 512 - w), x + 24, y + 52, Draw.L, p.text2);
        }
        d.c.restore();
        button(902, 604, 206, 100, "Up", false, () -> debugScroll = Math.round(debugScroll / 90) * 90 - 450);
        button(1120, 604, 206, 100, "Down", false, () -> debugScroll = Math.round(debugScroll / 90) * 90 + 450);
    }

    void adapterLog() {
        d.card(16, 146, 1760, 442, 24, p.card, 0, 0);
        float y = 200;
        for (ObdService.LogLine l : pausedLog != null ? pausedLog : ObdService.lastLog(8)) {
            boolean tx = l.dir.equals("TX"), rx = l.dir.equals("RX");
            d.label(logTime.format(new Date(l.time)), 44, y, Draw.L, 500, 30, p.text2);
            d.label(tx ? "Sent" : rx ? "Got" : "Note", 274, y, Draw.L, 600, 30, tx ? p.drive : rx ? p.regen : p.text);
            d.font(500, 30, false);
            d.text(d.fit(l.msg, 1330), 400, y, Draw.L, p.text);
            y += 50;
        }
        button(902, 604, 206, 100, pausedLog != null ? "Resume" : "Pause", pausedLog != null,
                () -> pausedLog = pausedLog == null ? ObdService.lastLog(8) : null);
        button(1120, 604, 206, 100, "Clear", false, () -> { ObdService.clearLog(); pausedLog = null; });
    }

    // ---- Settings ----

    static final String[] TOPIC = {"Units", "General", "Auto-close", "Upload", "Data", "Phone", "Update", "Adapter"};
    /** The adapter comes first in the list. */
    static final int[] ORDER = {7, 0, 1, 2, 3, 4, 5, 6};
    int topic = 7;
    boolean checks;

    void menu() {
        for (int i = 0; i < 8; i++) {
            final int k = ORDER[i];
            float y = 16 + i * 86.6f;
            boolean on = topic == k;
            d.card(16, y, 340, 81.8f, 24, on ? p.text : p.card, 0, 0);
            d.label(TOPIC[k], 46, y + 53, Draw.L, 600, 34, on ? p.bg : p.text);
            hit(10, y - 2, 352, 86.6f, () -> { topic = k; checks = false; });
        }
        if (topic == 0) units();
        else if (topic == 1) display();
        else if (topic == 2 && checks) checkList();
        else if (topic == 2) autoClose();
        else if (topic == 3) uploads();
        else if (topic == 4) storedData();
        else if (topic == 5) phones();
        else if (topic == 7) adapter();
        else update();
    }

    /** One setting; its control goes on the right. */
    void row(float y, float h, String name, String sub, float room) {
        d.card(372, y, 1404, h, 24, p.card, 0, 0);
        d.label(name, 402, y + h / 2 + (sub == null ? 12 : -6), Draw.L, 600, 34, p.text);
        if (sub != null) note(sub, 402, y + h / 2 + 34, room);
    }

    void unit(int i, String name, String now, Pick pick, String... opts) {
        float y = 16 + i * 116;
        row(y, 106, name, null, 0);
        segments(1006, y + 11, 750, 84, now, s -> { pick.set(s); set.save(); }, opts);
    }

    void units() {
        unit(0, "Tyre pressure", set.tyre, s -> set.tyre = s, "psi", "bar", "kPa");
        unit(1, "Temperature", set.temp, s -> set.temp = s, "°C", "°F");
        unit(2, "Power", set.power, s -> set.power = s, "kW", "hp", "PS");
        unit(3, "Torque", set.torque, s -> set.torque = s, "Nm", "lb-ft");
        unit(4, "Efficiency", set.consumption, s -> set.consumption = s, "kWh/100km", "km/kWh", "Wh/km");
        unit(5, "Distance", set.distance, s -> set.distance = s, "km", "miles");
    }

    void display() {
        row(16, 126, "Car", null, 0);
        segments(706, 37, 1040, 84, set.car, s -> { set.choose(s); set.save(); }, Settings.CARS);
        row(152, 126, "Usable battery", "Used for trips and parked losses. Match it to your car.", 860);
        adjust(173, set.usable + " kWh", () -> set.battery(set.usable - 1), () -> set.battery(set.usable + 1));
        row(288, 126, "Colours", "Auto is light from 7:00 to 19:00", 680);
        segments(1136, 309, 610, 84, set.theme, s -> { set.theme = s; set.save(); }, "Light", "Dark", "Auto");
        row(424, 88, "Open Charge when charging starts", null, 900);
        flip(1616, 435, set.autoCharge, () -> set.autoCharge = !set.autoCharge);
        row(522, 88, "Open when the box powers on", null, 900);
        flip(1616, 533, set.startOnBoot, () -> set.startOnBoot = !set.startOnBoot);
        row(620, 88, "Layout", null, 0);
        segments(1136, 625, 610, 78, set.layout, s -> { set.layout = s; set.save(); }, "Auto", "Phone", "Car screen");
    }

    void adjust(float y, String now, Runnable less, Runnable more) {
        button(1316, y, 110, 84, "−", false, () -> { less.run(); set.save(); });
        d.label(now, 1531, y + 56, Draw.C, 600, 40, p.text);
        button(1636, y, 110, 84, "+", false, () -> { more.run(); set.save(); });
    }

    void autoClose() {
        final Safeguard.Config c = set.guard;
        row(16, 126, "Close when the car is off", "Lets the car sleep and protects the 12 V battery", 1000);
        flip(1616, 46, c.on, () -> c.on = !c.on);
        row(152, 126, "Wait before closing", "You can press Keep on during this time", 860);
        final int[] steps = {1, 2, 3, 5, 10, 15, 20, 30, 45, 60};
        int at = 0;
        while (at < steps.length - 1 && steps[at] < c.minutes) at++;
        final int k = at;
        adjust(173, c.minutes + " min", () -> c.minutes = steps[Math.max(0, k - 1)], () -> c.minutes = steps[Math.min(steps.length - 1, k + 1)]);
        row(288, 126, "Low 12 V level", "Closes after 30 seconds below this", 860);
        adjust(309, f(c.lowVolts, 1) + " V", () -> c.lowVolts = Math.max(11.0, Math.round(c.lowVolts * 10 - 1) / 10.0),
                () -> c.lowVolts = Math.min(12.2, Math.round(c.lowVolts * 10 + 1) / 10.0));
        d.card(372, 424, 1404, 280, 24, p.card, 0, 0);
        d.label("Last times it closed", 402, 474, Draw.L, 500, 30, p.text2);
        List<double[]> log = history.shutdowns;
        if (log.isEmpty()) d.label("None yet", 402, 532, Draw.L, 600, 30, p.text);
        SimpleDateFormat day = new SimpleDateFormat("d MMM  HH:mm", Locale.ENGLISH);
        for (int i = 0; i < 3 && i < log.size(); i++) {
            double[] s = log.get(log.size() - 1 - i);
            d.label(day.format(new Date((long) s[0])), 402, 532 + i * 56, Draw.L, 500, 30, p.text2);
            d.label(Safeguard.WHY[(int) s[1]], 650, 532 + i * 56, Draw.L, 600, 30, p.text);
        }
        button(1446, 448, 300, 106, "Checks", false, () -> checks = true);
        button(1446, 574, 300, 106, "Test now", false, () -> { if (ObdService.running) ObdService.guard.test(SystemClock.elapsedRealtime()); });
    }

    void checkList() {
        final Safeguard g = ObdService.guard;
        final Safeguard.Config c = set.guard;
        button(372, 16, 220, 86, "Back", false, () -> checks = false);
        d.label("Checked in this order", 622, 70, Draw.L, 600, 34, p.text);
        String now = !ObdService.running ? "Not running" : !c.on ? "Switched off" : g.reason != Safeguard.NONE ? Safeguard.WHY[g.reason]
                : g.keepLeftMs > 0 ? "Kept on for " + (g.keepLeftMs / 60_000 + 1) + " more min" : "Staying on";
        d.label(now, 1746, 70, Draw.R, 500, 30, p.text2);
        check(0, "Driving", "Never closes while moving", g.moving, true, null);
        check(1, "Charging", "Never closes during a charge", g.charging, true, null);
        check(2, "High voltage off", "The best sign that the car is off", g.hvOff, c.hv, () -> c.hv = !c.hv);
        check(3, "Car stopped answering", "Adapter works, car is asleep", g.silent, c.silent, () -> c.silent = !c.silent);
        check(4, "Adapter lost", "No Bluetooth link to the adapter", g.lost, c.lost, () -> c.lost = !c.lost);
        check(5, "12 V low", "Below " + f(c.lowVolts, 1) + " V", g.low, c.low, () -> c.low = !c.low);
    }

    /** One numbered step; "r" is null for the two that cannot be switched off. */
    void check(int i, String name, String sub, boolean yes, boolean on, Runnable r) {
        float y = 112 + i * 99;
        d.card(372, y, 1404, 93, 24, p.card, 0, 0);
        d.label("" + (i + 1), 420, y + 58, Draw.C, 600, 34, p.text2);
        d.label(name, 462, y + 42, Draw.L, 600, 32, on ? p.text : p.text2);
        note(sub, 462, y + 77, 700);
        d.label("Now: " + (yes ? "Yes" : "No"), 1202, y + 57, Draw.L, 600, 30, yes ? p.charge : p.text2);
        if (r == null) d.label("Always on", 1736, y + 57, Draw.R, 600, 30, p.text2);
        else flip(1616, y + 13, on, r);
    }

    // ---- The Bluetooth adapter ----

    final Adapters ads;
    int adPage;

    String adapterState() {
        String s = ObdService.status, r = ads.result();
        return !ObdService.running ? "Stopped" : ObdService.connected ? (asleep ? "Connected, car asleep" : r.isEmpty() ? "Connected" : "Connected. " + r) : s;
    }

    static String foundNote(Adapters.Found f) {
        String s = f.known != null ? "Proven on " + f.known.car : Adapters.rank(f) == 1 ? "Not proven yet" : "May not be a car adapter";
        return Adapters.rank(f) == 2 ? s : s + "  ·  " + Adapters.kind(f.type);
    }

    void searchAdapters() {
        adPage = 0;
        String no = ads.blocked();
        if (no != null && no.startsWith("Allow")) ((MainActivity) getContext()).askNeeded();
        else ads.search();
    }

    void shareAdapter() {
        Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, ads.report());
        getContext().startActivity(Intent.createChooser(i, "Share the adapter result"));
    }

    void adapter() {
        d.card(372, 16, 1404, 140, 24, p.card, 0, 0);
        d.font(600, 34, false);
        d.text(d.fit(ads.address() == null ? "No adapter chosen" : ads.name(), 760), 402, 78, Draw.L, p.text);
        note(adapterState(), 402, 120, 760);
        if (!ads.result().isEmpty()) button(1196, 34, 270, 104, "Share result", false, this::shareAdapter);
        button(1486, 34, 260, 104, ads.searching ? "Searching" : "Search", ads.address() == null, this::searchAdapters);
        row(168, 106, "Connection", null, 0);
        segments(906, 179, 840, 84, ads.linkMode(), ads::linkMode, "Auto", "Bluetooth LE", "Classic");
        List<Adapters.Found> list = ads.list();
        int n = 4, count = Math.max(1, (list.size() + n - 1) / n);
        adPage = Math.min(adPage, count - 1);
        if (list.isEmpty()) {
            d.card(372, 286, 1404, 418, 24, p.card, 0, 0);
            String no = ads.blocked();
            d.label(no != null ? no : ads.searching ? "Searching" : "Press Search with the adapter plugged in and the car on", 1074, 505, Draw.C, 500, 32, p.text2);
            return;
        }
        for (int i = 0; i < n && adPage * n + i < list.size(); i++) {
            final Adapters.Found f = list.get(adPage * n + i);
            float y = 286 + i * 105.5f;
            boolean on = f.address.equals(ads.address());
            float w = count > 1 ? 1192 : 1404;
            d.card(372, y, w, 98, 24, p.card, 0, 0);
            d.font(600, 32, false);
            d.text(d.fit(f.name, w - 330), 402, y + 44, Draw.L, p.text);
            note(foundNote(f), 402, y + 80, w - 330);
            button(372 + w - 244, y + 10, 220, 78, on ? "Chosen" : "Use", on, () -> ads.choose(f));
        }
        if (count > 1) button(1576, 286, 200, 414, (adPage + 1) + " of " + count, false, () -> adPage = (adPage + 1) % ((ads.list().size() + 3) / 4));
    }

    void uploads() {
        String state = Uploader.state;
        row(16, 164, "Send to Home Assistant", !set.upload || state.isEmpty() || state.equals("OK") ? "Every 20 seconds, through Node-RED" : state, 1000);
        flip(1616, 65, set.upload, () -> {
            set.upload = !set.upload;
            if (set.upload && set.uploadUrl.isEmpty()) editUpload();
        });
        row(192, 164, "Server", set.uploadUrl.isEmpty() ? "No address yet" : set.needGps ? "Address is set. Sends only with a GPS lock" : "Address is set", 1000);
        button(1486, 222, 260, 104, "Change", false, this::editUpload);
        d.card(372, 368, 1404, 336, 24, p.card, 0, 0);
        d.label("Since the app started", 402, 424, Draw.L, 500, 32, p.text2);
        String[] name = {"Sent", "Failed", "Last sent"}, val = {"" + Uploader.okCount, "" + Uploader.failCount,
                Uploader.lastOkMs == 0 ? "" : new SimpleDateFormat("H:mm:ss", Locale.ROOT).format(new Date(Uploader.lastOkMs))};
        for (int i = 0; i < 3; i++) {
            d.value(val[i], "", 400 + i * 440, 570, 96, 30, 600, false, Draw.L, p.text, val[i].isEmpty() ? Draw.NODATA : Draw.NORMAL, false);
            d.label(name[i], 402 + i * 440, 622, Draw.L, 600, 32, p.text2);
        }
    }

    void update() {
        final Context c = getContext();
        final int s = Updater.state;
        final boolean moving = ObdService.running && ObdService.guard.moving;
        row(16, 164, "Update from", "GitHub, only when you press Check", 1000);
        d.card(372, 192, 1404, 336, 24, p.card, 0, 0);
        d.label("Installed", 402, 248, Draw.L, 500, 32, p.text2);
        button(900, 216, 190, 92, "About", false, hello::about);
        button(1106, 216, 312, 92, "Take the tour", false, hello::tour);
        button(1434, 216, 312, 92, "Terms of use", false, hello::read);
        d.value(Updater.installed(c), "", 400, 344, 84, 30, 600, false, Draw.L, p.text, Draw.NORMAL, false);
        boolean found = s == Updater.READY || s == Updater.LOADING || s == Updater.INSTALLING;
        if (found) {
            d.label("New", 702, 248, Draw.L, 500, 32, p.text2);
            d.value(Updater.name, "", 700, 344, 84, 30, 600, false, Draw.L, p.charge, Draw.NORMAL, false);
        }
        String line = s == Updater.CHECKING ? "Checking"
                : s == Updater.CURRENT ? "You have the newest version" : s == Updater.LOADING || s == Updater.INSTALLING ? Updater.step()
                : s == Updater.FAILED ? Updater.error
                : s == Updater.READY ? moving ? "Stop the car to install it" : Updater.notes : "Press Check to look for a new version";
        d.font(600, 32, false);
        boolean failed = s == Updater.FAILED;
        d.text(d.fit(line, failed ? 800 : 920), 402, failed && !Updater.detail.isEmpty() ? 440 : 464, Draw.L, p.text);
        if (failed) {
            d.font(500, 28, false);
            d.text(d.fit(Updater.detail, 800), 402, 488, Draw.L, p.text2);
            button(1226, 398, 296, 106, "Open GitHub", false, () -> Updater.page((MainActivity) c));
            button(1538, 398, 208, 106, "Check", true, () -> Updater.check(c));
            return;
        }
        if (Updater.waiting()) button(1376, 398, 370, 106, "Try again", true, () -> Updater.again((MainActivity) c));
        if (Updater.busy()) return;
        if (s != Updater.READY) button(1376, 398, 370, 106, "Check", false, () -> Updater.check(c));
        else if (!moving) button(1376, 398, 370, 106, "Update", true, () -> Updater.install((MainActivity) c));
    }

    // ---- Stored data and phones ----

    Bitmap qr;
    String qrFor = "";
    final Paint sharp = new Paint();

    void storedData() {
        row(16, 140, "Keep history", "Charges, tyres, batteries, parking", 640);
        segments(1086, 44, 660, 84, set.keepDays + " days", s -> { keepDays(Integer.parseInt(s.split(" ")[0])); set.save(); },
                "30 days", "90 days", "120 days");
        row(168, 140, "Save a backup", "To the box or a USB stick", 1000);
        button(1486, 186, 260, 104, "Save", false, () -> ((MainActivity) getContext()).backup());
        row(320, 140, "Load a backup", "Adds to what is here, deletes nothing", 1000);
        button(1486, 338, 260, 104, "Load", false, () -> ((MainActivity) getContext()).restore());
        d.card(372, 472, 1404, 232, 24, p.card, 0, 0);
        long[] n = history.stored();
        String[] name = {"Charges", "Tyre readings", "Parked times", "Size"};
        String[] val = {"" + n[0], String.format(Locale.ENGLISH, "%,d", n[1]), "" + n[2], f(Math.max(1, n[4] / 1024.0), 0)};
        for (int i = 0; i < 4; i++) {
            d.value(val[i], i == 3 ? "kB" : "", 400 + i * 346, 560, 60, 32, 600, false, Draw.L, p.text, Draw.NORMAL, false);
            d.label(name[i], 402 + i * 346, 602, Draw.L, 600, 28, p.text2);
        }
        note("Uninstalling the app deletes this. Save a backup first.", 402, 668, 1340);
    }

    void drawQr(String link, float x, float y, float size) {
        if (!link.equals(qrFor)) {
            boolean[][] m = Qr.encode(link, 2);
            int n = m.length;
            qr = Bitmap.createBitmap(n + 8, n + 8, Bitmap.Config.ARGB_8888);
            qr.eraseColor(0xFFFFFFFF);
            for (int r = 0; r < n; r++) for (int c = 0; c < n; c++) if (m[r][c]) qr.setPixel(c + 4, r + 4, 0xFF000000);
            qrFor = link;
        }
        sharp.setFilterBitmap(false);
        d.c.drawBitmap(qr, null, new RectF(x, y, x + size, y + size), sharp);
    }

    void phones() {
        final PhoneServer ps = PhoneServer.get(getContext());
        row(16, 130, "Phone view", !set.phones ? "Lets a phone on the same Wi-Fi see the car" : !ps.error.isEmpty() ? ps.error
                : !ps.running() ? "Starts with the car connection" : PhoneServer.address() == null ? "No Wi-Fi connection"
                : "View only, for phones on the same Wi-Fi", 1000);
        flip(1616, 48, set.phones, () -> {
            set.phones = !set.phones;
            if (set.phones && ObdService.running) ps.start();
            else ps.stop();
        });
        d.card(372, 158, 600, 546, 24, p.card, 0, 0);
        String link = ps.link();
        if (link != null) {
            drawQr(link, 472, 176, 400);
            long s = ps.codeLeft() / 1000;
            d.label("Scan with the phone's camera", 672, 626, Draw.C, 600, 32, p.text);
            d.label("Works once, for " + s / 60 + ":" + String.format(Locale.ROOT, "%02d", s % 60), 672, 670, Draw.C, 600, 30, p.text2);
        } else if (ps.running() && PhoneServer.address() != null) {
            d.label("Add a phone", 672, 380, Draw.C, 600, 32, p.text);
            button(512, 430, 320, 110, "Show QR code", false, ps::newCode);
        } else {
            d.label(set.phones ? "Not ready yet" : "Turn on Phone view first", 672, 440, Draw.C, 600, 32, p.text2);
        }
        d.card(984, 158, 792, 546, 24, p.card, 0, 0);
        d.label("Phones allowed", 1014, 214, Draw.L, 600, 32, p.text2);
        List<PhoneServer.Phone> list = ps.phones();
        if (list.isEmpty()) d.label("None yet", 1014, 290, Draw.L, 500, 32, p.text2);
        float pitch = Math.min(134, 450f / Math.max(1, list.size()));
        for (int i = 0; i < list.size(); i++) {
            final PhoneServer.Phone q = list.get(i);
            float y = 242 + i * pitch;
            boolean now = q.seenMs > 0 && SystemClock.elapsedRealtime() - q.seenMs < 10_000;
            d.font(600, 34, false);
            d.text(d.fit(q.name, 480), 1014, y + 36, Draw.L, p.text);
            d.label(now ? "Watching now" : "Not connected", 1014, y + 72, Draw.L, 500, 28, now ? p.charge : p.text2);
            button(1546, y, 200, Math.min(94, pitch - 10), "Remove", false, () -> ps.remove(q));
        }
    }

    /** A round step giving at most n divisions of a range. */
    static double step(double range, int n) {
        double raw = range / n, e = Math.pow(10, Math.floor(Math.log10(raw)));
        return (raw <= e ? 1 : raw <= 2 * e ? 2 : raw <= 5 * e ? 5 : 10) * e;
    }

    void askDistance() {
        if (demo != null) return;
        Context c = getContext();
        EditText in = new EditText(c);
        in.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        in.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_ACTION_DONE); // keep the dialog in view
        in.setHint("Distance in " + distUnit());
        LinearLayout box = new LinearLayout(c);
        box.setPadding(48, 16, 48, 0);
        box.addView(in, new LinearLayout.LayoutParams(-1, -2));
        AlertDialog a = new AlertDialog.Builder(c).setTitle("How far is it, in " + distUnit() + "?").setView(box)
                .setPositiveButton("Start", null).setNegativeButton("Cancel", null).show();
        a.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(x -> {
            double n;
            try {
                n = Double.parseDouble(in.getText().toString().trim());
            } catch (NumberFormatException e) {
                n = 0;
            }
            if (n < 1 || n > 2000) { in.setError("Enter a distance from 1 to 2000"); return; }
            double soc = v(SOC);
            if (Double.isNaN(soc)) { in.setError("Waiting for the battery reading from the car"); return; }
            history.startRoute(set.distance.equals("miles") ? n * 1.609344 : n, soc, v("001_Odometer"));
            a.dismiss();
            invalidate();
        });
    }

    void editUpload() {
        Context c = getContext();
        EditText url = new EditText(c);
        url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        url.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_ACTION_DONE);
        url.setText(set.uploadUrl);
        url.setHint("https://your-server/upload");
        CheckBox gps = new CheckBox(c);
        gps.setText("Only upload while GPS has a lock");
        gps.setChecked(set.needGps);
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(48, 16, 48, 0);
        box.addView(url);
        box.addView(gps);
        AlertDialog a = new AlertDialog.Builder(c).setTitle("Upload address").setView(box)
                .setPositiveButton("Save", null).setNegativeButton("Cancel", null)
                .setNeutralButton("Clear address", null).show();
        // Set here rather than above so that a wrong address keeps the dialog open.
        a.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(x -> url.setText(""));
        a.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(x -> {
            String s = url.getText().toString().trim();
            if (!s.isEmpty() && !s.matches("https?://[^\\s/?#]+[^\\s#]*")) {
                url.setError("Must start with http:// or https://");
                return;
            }
            set.uploadUrl = s;
            set.needGps = gps.isChecked();
            set.save();
            a.dismiss();
        });
    }

    /** Keeping less deletes what is older, so ask first when there is any. */
    void keepDays(int days) {
        int gone = history.olderThan(days);
        if (gone == 0) { set.keepDays = days; return; }
        new AlertDialog.Builder(getContext()).setTitle("Keep only " + days + " days?")
                .setMessage(gone + " older records will be deleted. This cannot be undone unless you have a backup.")
                .setPositiveButton("Delete older", (a, b) -> { set.keepDays = days; set.save(); history.keep(days); invalidate(); })
                .setNegativeButton("Cancel", null).show();
    }

    /** Shown over every screen while a phone that scanned the code waits to be let in. */
    void phoneAsk() {
        final PhoneServer ps = PhoneServer.get(getContext());
        final PhoneServer.Pending q = ps.asking();
        if (q == null) return;
        boolean full = ps.phones().size() >= PhoneServer.MAX_PHONES;
        float x = 420, y = 510, w = 880, h = 122;
        d.card(x, y, w, h, 18, p.bg, p.drive, 2);
        d.card(x, y, w, h, 18, p.driveWash, p.drive, 2);
        d.label(full ? "Too many phones" : "Let this phone see the car?", x + 28, y + 50, Draw.L, 600, 22, p.text);
        d.label(full ? "Remove one in Car, Settings, Phone first" : q.name + "  ·  view only, no location", x + 28, y + 86, Draw.L, 500, 17, p.text2);
        d.card(x + w - 400, y + 20, 180, 82, 14, p.subtle, p.border, 1);
        d.label("DENY", x + w - 310, y + 69, Draw.C, 600, 20, p.text);
        if (!full) {
            d.card(x + w - 204, y + 20, 180, 82, 14, p.drive, 0, 0);
            d.label("ALLOW", x + w - 114, y + 69, Draw.C, 600, 20, 0xFFFFFFFF);
        }
        front(x, y, w, h, () -> { });
        front(x + w - 410, y, 200, h, () -> ps.answer(q, false));
        if (!full) front(x + w - 210, y, 210, h, () -> ps.answer(q, true));
    }

    /** Shown over every screen while the safeguard is about to close the app. */
    void countdown() {
        Safeguard g = ObdService.guard;
        long left = demoLeft >= 0 ? demoLeft * 1000L : g.leftMs;
        if (left < 0 || demoLeft < 0 && !ObdService.running) return;
        // A short gap is normal while the adapter reconnects, so the first 20 seconds stay quiet.
        if (demoLeft < 0 && set.guard.minutes > 1 && left > set.guard.minutes * 60_000L - 20_000) return;
        String why = Safeguard.WHY[demoLeft >= 0 ? Safeguard.HV_OFF : g.reason];
        float x = 410, y = 482, w = 900, h = 150;
        d.card(x, y, w, h, 18, p.bg, p.warning, 2);
        d.card(x, y, w, h, 18, p.warningWash, p.warning, 2);
        d.label(why, x + 30, y + 64, Draw.L, 600, 36, p.text);
        long s = (left + 999) / 1000;
        d.label("Closing in " + s / 60 + ":" + String.format(Locale.ROOT, "%02d", s % 60) + " to let the car sleep", x + 30, y + 112, Draw.L, 500, 27, p.text2);
        d.card(x + w - 262, y + 20, 240, 110, 16, p.warning, 0, 0);
        d.label("Keep on", x + w - 142, y + 70, Draw.C, 600, 34, p.bg);
        d.label("30 minutes", x + w - 142, y + 108, Draw.C, 600, 24, p.bg);
        // First in the list, so nothing underneath takes the tap.
        front(x, y, w, h, () -> { });
        front(x + w - 280, y, 280, h, () -> { demoLeft = -1; g.keepOn(SystemClock.elapsedRealtime()); });
    }

    @Override
    public void computeScroll() { if (hello.on()) hello.fling(); else if (phone) pages.fling(); }

    /** The phone's Back: up one page. False at the top. */
    boolean back() { return hello.on() ? hello.back() : phone && pages.back(); }

    // ---- touch ----

    float downX, downY, lastY;
    boolean dragging;

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (hello.on()) { hello.touch(e); return true; }
        float x = e.getX(), y = e.getY();
        if (phone) pages.track(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = x; downY = lastY = y;
                if (phone) pages.grab(e);
                dragging = false;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (Math.abs(y - downY) > 14 * scale || Math.abs(x - downX) > 24 * scale) dragging = true;
                if (dragging && phone) pages.drag(lastY - y);
                if (dragging && !phone && screen == DEBUG && !showLog && downX < 1780 * scale) {
                    debugScroll += (lastY - y) / scale;
                    invalidate();
                }
                lastY = y;
                return true;
            case MotionEvent.ACTION_UP:
                if (phone && pages.release(e, dragging && Math.abs(y - downY) > Math.abs(x - downX))) return true;
                if ((split || phone) && screen == DRIVE && Math.abs(x - downX) > 60 * scale && Math.abs(x - downX) > Math.abs(y - downY)) {
                    metric = (metric + (x < downX ? 1 : 2)) % 3;
                    tick();
                    return true;
                }
                if (dragging) return true;
                for (Hit h : new ArrayList<>(hits)) {
                    if (x >= h.x && x < h.x + h.w && y >= h.y && y < h.y + h.h) {
                        h.run.run();
                        performClick();
                        tick();
                        break;
                    }
                }
                return true;
            default:
                return true;
        }
    }

    @Override
    public boolean performClick() { return super.performClick(); }

    // ---- layout check ----

    void setDemo(String mode) {
        demoLights = "lights".equals(mode);
        demoLeft = "guard".equals(mode) ? 272 : -1;
        if ("update".equals(mode)) { demo = null; screen = MENU; topic = 6; return; }
        if ("guard".equals(mode) || "guardmenu".equals(mode)) {
            demo = null;
            screen = demoLeft >= 0 ? DRIVE : MENU;
            topic = 2;
            checks = demoLeft < 0;
            return;
        }
        if (mode == null || mode.equals("off")) { demo = null; return; }
        boolean regen = mode.equals("regen");
        demo = new HashMap<>();
        for (PidTemplate.Pid q : template.pids) {
            double real = ObdService.latest(q.name);
            if (!Double.isNaN(real)) demo.put(q.name, real);
        }
        demo.put(POWER, regen ? -42.6 : 64.8);
        demo.put(AMPS, regen ? -57.9 : 87.8);
        demo.put(RPM_REAR, regen ? 4860.0 : 6180.0);
        demo.put(RPM_FRONT, regen ? 0.0 : 6150.0);
        demo.put(MAX_OUT, 228.0);
        demo.put(MAX_IN, 112.0);
        demo.put("001_Real Vehicle Speed", 72.0);
        demo.put("demo consumption", regen ? -11.2 : 17.4);
        demo.put("demo torque", regen ? -84.0 : 100.0);
        demoCharging = mode.equals("charge");
        if (demoCharging) {
            demo.put(POWER, -165.0);
            demo.put(AMPS, -226.0);
            demo.put(VOLTS, 730.0);
            demo.put(MAX_IN, 239.0);
            wasCharging = true;
        }
        demoHistory = History.demo();
        demo.put(SOC, 60.0);
        screen = mode.equals("tyres") ? TYRES : mode.matches("energy[0-3]") ? ENERGY : mode.equals("charge") ? CHARGE
                : mode.equals("trips") ? TRIPS : mode.equals("car") ? CAR : mode.equals("menu") ? MENU : mode.equals("debug") ? DEBUG : DRIVE;
        if (screen == ENERGY) energyPage = mode.charAt(6) - '0';
    }
}
