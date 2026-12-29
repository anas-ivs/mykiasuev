package my.kiasuev;

import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.widget.OverScroller;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * The same pages for a phone: cards that flow into one column, or two when the screen is wide enough
 * (a folding phone opened, or a phone on its side). They fill the height when they can and scroll when they cannot.
 */
final class PhonePages {
    private interface Body { void draw(float x, float y, float w, float h); }

    private static final class Card {
        float min, grow;
        boolean bare, wide;
        Body body;
    }

    private static final float GAP = 14, COL = 728;

    private final ClusterView v;
    private final List<Card> cards = new ArrayList<>();
    private float scroll, max, avail;
    private String shown = "", title;
    private Runnable up;
    private boolean inTopic;
    private Draw d;
    private Palette p;
    private Settings set;
    private OverScroller scroller;
    private VelocityTracker speed;

    PhonePages(ClusterView v) { this.v = v; }

    private Card card(float min, float grow, Body b) {
        Card c = new Card();
        c.min = min;
        c.grow = grow;
        c.body = b;
        cards.add(c);
        return c;
    }

    /** Draws its own backgrounds. */
    private Card bare(float min, Body b) {
        Card c = card(min, 0, b);
        c.bare = true;
        return c;
    }

    private void header(String s, Runnable back) { title = s; up = back; }

    // ---- frame ----

    void frame() {
        d = v.d;
        p = v.p;
        set = v.set;
        float dp = v.getResources().getDisplayMetrics().density;
        int cols = v.getWidth() / dp >= 600 ? 2 : 1;
        float W = 32 + cols * COL + (cols - 1) * GAP, s = v.getWidth() / W, H = v.getHeight() / s;
        v.scale = s;
        title = null;
        up = null;
        cards.clear();
        float top = 60, bar = 116;
        avail = H - top - bar;
        build(cols);
        if (title != null) { top = 92; avail = H - top - bar; }

        String key = v.screen + "/" + (v.screen == ClusterView.MENU ? inTopic + "/" + v.topic + "/" + v.checks : v.screen == ClusterView.ENERGY ? "" + v.energyPage
                : v.screen == ClusterView.DEBUG ? "" + v.showLog : "");
        if (!key.equals(shown)) { shown = key; scroll = 0; if (scroller != null) scroller.forceFinished(true); }

        // Each card goes to the shorter column, keeping its order.
        int n = cards.size();
        float[] at = new float[cols], grow = new float[cols], y = new float[n];
        int[] col = new int[n];
        for (int i = 0; i < n; i++) {
            Card c = cards.get(i);
            int k = 0;
            if (cols == 2 && at[1] < at[0] - 1) k = 1;
            if (c.wide) { k = 0; at[0] = cols == 2 ? Math.max(at[0], at[1]) : at[0]; }
            col[i] = k;
            y[i] = at[k];
            at[k] += c.min + GAP;
            grow[k] += c.grow;
            if (c.wide && cols == 2) at[1] = at[0];
        }
        float full = avail;
        for (float a : at) full = Math.max(full, a);
        max = Math.max(0, full - avail);
        scroll = Math.max(0, Math.min(max, scroll));

        d.c.save();
        v.place(0, 0, s);
        d.c.save();
        d.c.clipRect(0, top, W, H - bar);
        v.clipTop = top * s;
        v.clipBottom = (H - bar) * s;
        float[] more = new float[cols];
        for (int i = 0; i < n; i++) {
            Card c = cards.get(i);
            int k = col[i];
            // Room to spare goes to the graphs. Not where one card spans both columns: the rest would shift.
            float extra = grow[k] > 0 && !anyWide() ? (full - at[k]) * c.grow / grow[k] : 0;
            float cy = top + y[i] + more[k] - scroll, h = c.min + extra, w = c.wide ? W - 32 : COL, x = 16 + k * (COL + GAP);
            more[k] += extra;
            if (cy > H - bar || cy + h < top) continue;
            if (!c.bare) d.card(x, cy, w, h, 28, p.card, 0, 0);
            c.body.draw(x, cy, w, h);
        }
        v.clipBottom = 0;
        d.c.restore();
        if (max > 1) { // where in the page this is
            float len = Math.max(60, avail * avail / full);
            d.card(W - 10, top + scroll / max * (avail - len), 5, len, 2.5f, p.borderStrong, 0, 0);
        }
        head(W, top);
        tabs(W, H - bar + 8);
        ask(W, H - bar);
        countdown(W, H - bar);
        d.c.restore();
    }

    private boolean anyWide() {
        for (Card c : cards) if (c.wide) return true;
        return false;
    }

    private void head(float W, float top) {
        if (title != null) {
            d.label("‹", 30, 62, Draw.L, 500, 64, p.text);
            d.label(title, 74, 60, Draw.L, 600, 38, p.text);
            v.hit(0, 0, W - 130, top, up);
        } else {
            d.c.save();
            v.place(20, 31, 1.4f);
            v.small12V(0, 0);
            d.c.restore();
            v.hitX = v.hitY = 0;
            v.hitS = v.scale;
            v.hit(0, 0, 200, top, () -> v.screen = ClusterView.VOLT);
            if (!v.online) banner(W / 2);
        }
        d.c.save();
        v.place(W - 92, top / 2 - 10, 1.3f);
        v.lights(0, 0, 44);
        d.c.restore();
        v.hitX = v.hitY = 0;
        v.hitS = v.scale;
    }

    private void banner(float cx) {
        boolean recon = ObdService.running && !v.asleep;
        String s = v.asleep ? "Car asleep" : !recon ? "Stopped" : ObdService.status.startsWith("Bluetooth") ? "Turn on Bluetooth"
                : ObdService.status.startsWith("Allow") ? "Allow Nearby devices"
                : ObdService.status.startsWith("Choose") ? "No adapter yet" : "Connecting";
        d.font(600, 28, false);
        float w = d.width(s) + 56;
        d.card(cx - w / 2, 7, w, 46, 23, p.subtle, 0, 0);
        d.label(s, cx, 40, Draw.C, 600, 28, p.text);
    }

    private void tabs(float W, float y) {
        float w = (W - 32 - 3 * 10) / 4;
        for (int i = 0; i < 4; i++) {
            final int k = i;
            float x = 16 + i * (w + 10);
            boolean on = i == v.tab();
            int col = on ? p.bg : p.text;
            d.card(x, y, w, 98, 26, on ? p.text : p.card, 0, 0);
            v.tabIcon(i, x + w / 2, y + 35, col);
            d.label(ClusterView.TAB[i], x + w / 2, y + 84, Draw.C, 600, 26, col);
            v.hit(x - 5, y - 6, w + 10, 114, () -> { v.tap(k); inTopic = false; });
        }
    }

    // ---- touch ----

    void track(MotionEvent e) {
        if (speed == null) speed = VelocityTracker.obtain();
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) speed.clear();
        speed.addMovement(e);
    }

    /** A finger on a moving page stops it. */
    void grab(MotionEvent e) { if (scroller != null) scroller.forceFinished(true); }

    void drag(float px) {
        scroll = Math.max(0, Math.min(max, scroll + px / v.scale));
        v.invalidate();
    }

    /** True when the finger was scrolling, so it is not a tap or a swipe. */
    boolean release(MotionEvent e, boolean vertical) {
        if (!vertical) return false;
        if (scroller == null) scroller = new OverScroller(v.getContext());
        speed.computeCurrentVelocity(1000);
        scroller.fling(0, (int) (scroll * v.scale), 0, (int) -speed.getYVelocity(), 0, 0, 0, (int) (max * v.scale));
        v.postInvalidateOnAnimation();
        return true;
    }

    void fling() {
        if (scroller == null || !scroller.computeScrollOffset()) return;
        scroll = scroller.getCurrY() / v.scale;
        v.postInvalidateOnAnimation();
    }

    boolean back() {
        if (up != null) { up.run(); return true; }
        if (v.screen == ClusterView.DRIVE) return false;
        v.screen = ClusterView.DRIVE;
        return true;
    }

    // ---- pages ----

    private void build(int cols) {
        Runnable car = () -> v.screen = ClusterView.CAR;
        switch (v.screen) {
            case ClusterView.DRIVE: drive(); break;
            case ClusterView.CHARGE: charge(); break;
            case ClusterView.TRIPS: trips(); break;
            case ClusterView.CAR: car(); break;
            case ClusterView.ENERGY: energy(); break;
            case ClusterView.TYRES:
                header("Tyres", car);
                card(520, 1, (x, y, w, h) -> v.axle(0, x, y, w, h));
                card(520, 1, (x, y, w, h) -> v.axle(1, x, y, w, h));
                bare(96, (x, y, w, h) -> v.tyreKind(x, y, w, h));
                range();
                break;
            case ClusterView.VOLT: volt(car); break;
            case ClusterView.TEMP: temp(car); break;
            case ClusterView.CELLS:
                header("Cells", car);
                double a = v.v(ClusterView.CELL_MIN), b = v.v(ClusterView.CELL_MAX);
                facts(Double.isNaN(b - a) ? "" : ClusterView.f((b - a) * 1000, 0), "mV", "Between lowest and highest", v.st(ClusterView.CELL_MAX),
                        "Lowest", ClusterView.f(a, 2), "V", "Highest", ClusterView.f(b, 2), "V",
                        "Lowest is cell", v.n("000_Minimum Cell Voltage No", 0), "", "Highest is cell", v.n("000_Maximum Cell Voltage No", 0), "");
                trend("Over time, V", "Lowest", "Highest", 3, 4, q -> q, 0.1);
                range();
                break;
            case ClusterView.HEALTH:
                header("Battery health", car);
                facts(ClusterView.f(v.v(ClusterView.SOH), 1), "%", "As reported by the car", v.st(ClusterView.SOH, true),
                        "Charged in total", v.n("000_Cumulative Energy Charged", 0), "kWh", "Used in total", v.n("000_Cumulative Energy Discharged", 0), "kWh",
                        "Most worn cell", v.n("000_Maximum Deterioration Cell No", 0), "",
                        "Odometer", Double.isNaN(v.v("001_Odometer")) ? "–" : ClusterView.f(v.dist(v.v("001_Odometer")), 0), v.distUnit());
                trend("Over time, %", null, null, 5, 5, q -> q, 2);
                range();
                break;
            case ClusterView.ALLOWS:
                header("Battery allows", car);
                card(330, 0, (x, y, w, h) -> {
                    v.figure("Out, for driving", ClusterView.f(v.power(v.v(ClusterView.MAX_OUT)), 0), set.power, x + 28, y + 54, 92);
                    v.figure("In, for charging", ClusterView.f(v.power(v.v(ClusterView.MAX_IN)), 0), set.power, x + w / 2 + 10, y + 54, 92);
                    wrap("Set by the car. Changes with the battery's temperature and charge.", x + 28, y + 236, w - 56);
                });
                trend("Over time, " + set.power, "Out", "In", 6, 7, v::power, 50);
                range();
                break;
            case ClusterView.MOTORS:
                header("Motors", car);
                card(210, 0, (x, y, w, h) -> {
                    v.figure("Front", rpm(ClusterView.RPM_FRONT), "rpm", x + 28, y + 54, 92);
                    v.figure("Rear", rpm(ClusterView.RPM_REAR), "rpm", x + w / 2 + 10, y + 54, 92);
                });
                card(440, 1, (x, y, w, h) -> {
                    keys(x, y, w, "Last five minutes", "Front", "Rear");
                    v.trendGraph(v.recent, 4, 5, q -> q, 1000, v.recentTo - Recent.SPAN_MS, v.recentTo, "5 min ago", x + 28, y + 90, w - 150, h - 154);
                });
                break;
            case ClusterView.DEBUG: debug(car); break;
            default: menu(car);
        }
    }

    private String rpm(String n) { return Double.isNaN(v.v(n)) ? "–" : ClusterView.f(Math.abs(v.v(n)), 0); }

    /** Lines of text no wider than the room. Returns where the next line would go. */
    private float wrap(String s, float x, float y, float room) {
        d.font(500, 28, false);
        StringBuilder line = new StringBuilder();
        for (String word : s.split(" ")) {
            if (line.length() > 0 && d.width(line + " " + word) > room) {
                d.text(line.toString(), x, y, Draw.L, p.text2);
                line.setLength(0);
                y += 36;
            }
            line.append(line.length() > 0 ? " " : "").append(word);
        }
        d.text(line.toString(), x, y, Draw.L, p.text2);
        return y + 36;
    }

    private void drive() {
        notices();
        final int m = v.metric;
        card(Math.max(400, Math.min(640, avail - 10)), 1, (x, y, w, h) -> dial(m, x, y, w, h));
        for (int i = 1; i < 3; i++) {
            final int k = (m + i) % 3;
            card(230, 1, (x, y, w, h) -> lane(k, x, y, w, h));
        }
    }

    /** First steps that are still open. */
    private void notices() {
        if (v.demo != null) return;
        if (v.ads.address() == null) {
            card(236, 0, (x, y, w, h) -> {
                d.label("Choose your adapter", x + 28, y + 58, Draw.L, 600, 36, p.text);
                wrap("Plug it into the car's OBD port first.", x + 28, y + 102, w - 56);
                v.button(x + 28, y + 128, w - 56, 84, "Choose", true, () -> { v.screen = ClusterView.MENU; v.topic = 7; inTopic = true; v.searchAdapters(); });
            });
        } else if (!set.sleepAsked && !noSleep()) {
            card(274, 0, (x, y, w, h) -> {
                d.label("Keep reading with the screen off?", x + 28, y + 58, Draw.L, 600, 34, p.text);
                wrap("Your phone may stop the app to save battery, which leaves gaps in the graphs.", x + 28, y + 102, w - 56);
                v.button(x + 28, y + 166, w / 2 - 34, 84, "Not now", false, () -> { set.sleepAsked = true; set.save(); });
                v.button(x + w / 2 + 6, y + 166, w / 2 - 34, 84, "Allow", true, () -> { set.sleepAsked = true; set.save(); ((MainActivity) v.getContext()).askNoSleep(); });
            });
        }
    }

    private boolean noSleep() {
        PowerManager m = (PowerManager) v.getContext().getSystemService(Context.POWER_SERVICE);
        return m == null || m.isIgnoringBatteryOptimizations(v.getContext().getPackageName());
    }

    private void dial(int m, float x, float y, float w, float h) {
        float r = Math.min(w * 0.40f, (h - 150) / 1.78f), need = r * 1.72f + 130, cx = x + w / 2, cy = y + (h - need) / 2 + 28 + r;
        double[] e = v.dialEnds(m), b = v.window(m);
        v.ring(cx, cy, r, e[0], e[1], v.shown[m], ClusterView.METRIC[m], v.num(m, v.live(m)), v.unit(m), v.mark(m, e[0]), v.mark(m, e[1]),
                v.live(m) < 0 ? p.regen : p.drive, v.stateOf(m), (gx, gy, gw, gh) -> v.trace(m, gx, gy, gw, gh, b[0], b[1]));
        float by = y + h - 28;
        final int before = (m + 2) % 3, after = (m + 1) % 3;
        d.label("‹  " + ClusterView.METRIC[before], x + 30, by, Draw.L, 500, 30, p.text2);
        d.label(ClusterView.METRIC[after] + "  ›", x + w - 30, by, Draw.R, 500, 30, p.text2);
        v.hit(x, y + h - 96, 260, 96, () -> v.metric = before);
        v.hit(x + w - 260, y + h - 96, 260, 96, () -> v.metric = after);
        for (int i = 0; i < 3; i++) d.dot(cx - 36 + i * 36, by - 10, i == m ? 9 : 6, i == m ? p.text : p.text3);
    }

    private void lane(int m, float x, float y, float w, float h) {
        d.label(ClusterView.METRIC[m], x + 28, y + 56, Draw.L, 500, 34, p.text2);
        d.value(v.num(m, v.live(m)), v.unit(m), x + w - 28, y + 74, 72, 32, 600, false, Draw.R, p.text, v.stateOf(m), false);
        double[] b = v.window(m);
        float gx = x + 28, gy = y + 108, gw = w - 142, gh = h - 108 - (h > 260 ? 62 : 28);
        d.line(gx, gy, gx + gw, gy, p.border, 1);
        v.trace(m, gx, gy, gw, gh, b[0], b[1]);
        d.label(v.mark(m, b[1]), gx + gw + 18, gy + 12, Draw.L, 500, 28, p.text2);
        d.label(v.mark(m, 0), gx + gw + 18, (float) (gy + b[1] / (b[1] - b[0]) * gh) + 10, Draw.L, 500, 28, p.text2);
        if (h > 260) {
            d.label("5 min ago", gx, y + h - 20, Draw.L, 500, 28, p.text2);
            d.label("Now", gx + gw, y + h - 20, Draw.R, 500, 28, p.text2);
        }
        v.hit(x, y, w, h, () -> v.metric = m);
    }

    private void charge() {
        final boolean ch = v.charging();
        final double kw = ch ? Math.abs(v.v(ClusterView.POWER)) : 0, hi = v.chargeTop();
        card(Math.max(400, Math.min(600, avail - 10)), 1, (x, y, w, h) -> {
            float r = Math.min(w * 0.40f, (h - 100) / 1.78f), need = r * 1.72f + 86, cy = y + (h - need) / 2 + 28 + r;
            v.ring(x + w / 2, cy, r, 0, hi, ch ? -v.shown[0] : 0, ch ? "Charging" : "Not charging", v.num(0, kw), set.power, "0", v.mark(0, hi),
                    p.charge, v.st(ClusterView.POWER), (gx, gy, gw, gh) -> v.chargeGraph(1, gx, gy, gw, gh, true));
        });
        chargeLane(2, "Pack voltage", ClusterView.f(v.v(ClusterView.VOLTS), 0), "V", v.st(ClusterView.VOLTS));
        double a = Math.abs(v.v(ClusterView.AMPS));
        chargeLane(3, "Pack current", ClusterView.f(a, a < 100 ? 1 : 0), "A", v.st(ClusterView.AMPS));
        double add = v.demo != null ? 34 : ObdService.energyAdded;
        if (!ch && add <= 0 && v.charge.size() > 1) add = v.charge.get(v.charge.size() - 1)[5] - v.charge.get(0)[5];
        final double added = add;
        bare(190, (x, y, w, h) -> {
            float q = (w - GAP) / 2;
            v.big(x, y, q, h, ch ? "Added" : "Last charge", ClusterView.f(added, 1), "kWh", 72, added > 0 || ch ? Draw.NORMAL : Draw.NODATA);
            v.big(x + q + GAP, y, q, h, "Battery temp.", ClusterView.f(v.temp(v.v(ClusterView.T_AVG)), 0), set.temp, 72, v.st(ClusterView.T_AVG));
        });
    }

    private void chargeLane(int k, String name, String value, String unit, int state) {
        card(270, 1, (x, y, w, h) -> {
            d.label(name, x + 28, y + 56, Draw.L, 500, 34, p.text2);
            d.value(value, unit, x + w - 28, y + 74, 72, 32, 600, false, Draw.R, p.text, state, false);
            float gx = x + 28, gy = y + 108, gw = w - 142, gh = h - 170;
            double[] b = v.chargeGraph(k, gx, gy, gw, gh, k != 2);
            if (b == null) {
                d.label("Draws itself as the car charges", x + w / 2, gy + gh / 2 + 10, Draw.C, 500, 28, p.text2);
                return;
            }
            d.label(ClusterView.f(b[1], b[1] < 10 ? 1 : 0), gx + gw + 18, gy + 12, Draw.L, 500, 28, p.text2);
            d.label(ClusterView.f(b[0], 0), gx + gw + 18, gy + gh + 8, Draw.L, 500, 28, p.text2);
            d.label(ClusterView.f(v.charge.get(0)[2], 0) + "%", gx, y + h - 20, Draw.L, 500, 28, p.text2);
            d.label("100%", gx + gw, y + h - 20, Draw.R, 500, 28, p.text2);
        });
    }

    // ---- Trips ----

    private void trips() {
        for (int i = 0; i < 2; i++) {
            final int k = i;
            card(360, 1, (x, y0, w, h) -> {
                History.Trip t = v.hist().trip(k == 1);
                String[] c = v.consumption(t.average());
                boolean none = Double.isNaN(t.average()) || c[0].isEmpty();
                float y = y0 + (h - 360) / 2;
                d.label(k == 0 ? "Since start" : "Since last charge", x + 28, y0 + 56, Draw.L, 500, 34, p.text2);
                d.value(c[0], c[1], x + 26, y + 188, 124, 42, 600, false, Draw.L, p.text, none ? Draw.NODATA : Draw.NORMAL, false);
                d.line(x + 28, y + 226, x + w - 28, y + 226, p.border, 2);
                d.value(ClusterView.f(v.dist(t.km), 1), v.distUnit(), x + 26, y + 312, 68, 34, 600, false, Draw.L, p.text, Draw.NORMAL, false);
                d.value(ClusterView.f(t.kwh, 1), "kWh", x + w / 2 + 10, y + 312, 68, 34, 600, false, Draw.L, p.text, Draw.NORMAL, false);
            });
        }
        for (int i = 0; i < 2; i++) {
            final int k = i;
            bare(110, (x, y, w, h) -> {
                float q = (w - GAP) / 2;
                for (int j = 0; j < 2; j++) {
                    final int to = k * 2 + j;
                    v.button(x + j * (q + GAP), y, q, h, ClusterView.TRIP_TAB[to + 1], false, () -> { v.screen = ClusterView.ENERGY; v.energyPage = to; });
                }
            });
        }
    }

    private void energy() {
        header(ClusterView.TRIP_TAB[v.energyPage + 1], () -> v.screen = ClusterView.TRIPS);
        if (v.energyPage == 0) arrival();
        else if (v.energyPage == 1) curves();
        else if (v.energyPage == 2) for (int i = 0; i < 2; i++) {
            final int k = i;
            bare(576, (x, y, w, h) -> v.used(k, x, y, w));
        }
        else parked();
    }

    private void arrival() {
        final History.Route r = v.hist().route();
        if (r == null) {
            card(360, 0, (x, y, w, h) -> {
                d.label("Battery on arrival", x + 28, y + 58, Draw.L, 600, 36, p.text);
                wrap("Enter the distance that your map app shows. The battery you should arrive with is worked out from your recent use, then checked against the real battery as you drive.",
                        x + 28, y + 106, w - 56);
                v.button(x + 28, y + h - 112, w - 56, 88, "Set distance", true, v::askDistance);
            });
            return;
        }
        final double end = r.expected();
        String[] use = v.consumption(r.km < 0.5 ? r.use : r.kwh / r.km * 100);
        facts(end < 0 ? "0" : ClusterView.f(end, 0), "%", "Expected on arrival", Draw.NORMAL,
                "At the start", ClusterView.f(Math.max(0, r.predicted()), 0), "%",
                "Distance left", ClusterView.f(v.dist(r.left()), v.dist(r.left()) < 10 ? 1 : 0), v.distUnit(),
                end < 0 ? "Short by" : r.km < 0.5 ? "Your usual use" : "Used this trip", end < 0 ? ClusterView.f(-end / 100 * History.usableKwh, 1) : use[0], end < 0 ? "kWh" : use[1],
                null, null, null);
        card(480, 1, (x, y, w, h) -> v.arrivalGraph(r, x, y, w, h));
        bare(96, (x, y, w, h) -> {
            float q = (w - GAP) / 2;
            v.button(x, y, q, h, "Change", false, v::askDistance);
            v.button(x + q + GAP, y, q, h, "End trip", false, () -> v.hist().endRoute());
        });
    }

    private void curves() {
        List<History.Session> all = v.hist().sessions(30);
        if (all.isEmpty()) {
            card(200, 0, (x, y, w, h) -> d.label("Draws itself the next time you charge", x + w / 2, y + 110, Draw.C, 500, 32, p.text2));
            return;
        }
        History.Session now = all.get(0);
        for (History.Session q : all) if (q.start == v.pickedSession) now = q;
        final History.Session s = now;
        card(640, 1, (x, y, w, h) -> v.curveGraph(s, x, y, w, h));
        final SimpleDateFormat day = new SimpleDateFormat("d MMM  HH:mm", Locale.ENGLISH);
        for (final History.Session q : all) {
            bare(132, (x, y, w, h) -> {
                boolean on = q == s;
                int a = on ? p.bg : p.text, b = on ? p.bg : p.text2;
                d.card(x, y, w, h, 26, on ? p.text : p.card, 0, 0);
                d.label(day.format(new Date(q.start)), x + 28, y + 52, Draw.L, 600, 34, a);
                d.label(q.fast() ? "DC" : "AC", x + w - 28, y + 52, Draw.R, 600, 32, b);
                d.label(ClusterView.f(q.first()[2], 0) + " → " + ClusterView.f(q.last()[2], 0) + "%", x + 28, y + 104, Draw.L, 600, 32, b);
                d.label(ClusterView.f(q.added(), 1) + " kWh", x + w - 28, y + 104, Draw.R, 600, 32, b);
                v.hit(x, y, w, h, () -> { v.pickedSession = q.start; scroll = 0; });
            });
        }
    }

    private void parked() {
        final List<double[]> all = v.hist().parks(10_000);
        if (all.isEmpty()) {
            card(190, 0, (x, y, w, h) -> {
                d.label("Nothing recorded yet", x + 28, y + 58, Draw.L, 600, 36, p.text);
                wrap("Fills in after the car has been parked for over an hour without charging.", x + 28, y + 106, w - 56);
            });
            return;
        }
        String[] q = ClusterView.parkFacts(all);
        facts(q[0], "Wh a day", "Lost while parked", Draw.NORMAL, "Battery a day", q[1], "%", "Parked for", q[2], "h",
                "Last time", q[3], "Wh", "Of the battery", q[4], "%");
        card(Math.min(6, all.size()) * 108 + 150, 1, (x, y, w, h) -> {
            d.label("Each time, newest first", x + 28, y + 50, Draw.L, 500, 32, p.text2);
            v.parkList(all, x, y, w, h);
        });
    }

    // ---- Car ----

    private void car() {
        card(350, 1, (x, y0, w, h) -> {
            d.label("Tyres", x + 28, y0 + 52, Draw.L, 500, 34, p.text2);
            d.label(set.tyre, x + w - 28, y0 + 52, Draw.R, 500, 28, p.text2);
            String[] tn = {"Front left", "Front right", "Rear left", "Rear right"};
            for (int i = 0; i < 4; i++) {
                String pn = "001_Tire Pressure " + ClusterView.TYRE[i];
                float tx = x + 28 + i % 2 * (w / 2 - 18), ty = y0 + 138 + (h - 350) / 6 + i / 2 * (140 + (h - 350) / 2);
                d.value(v.tyre(v.v(pn)), "", tx, ty, 72, 28, 600, false, Draw.L, p.text, v.st(pn, true), false);
                double tc = v.v("001_Tire Temperature " + ClusterView.TYRE[i]);
                d.label(tn[i] + (Double.isNaN(tc) ? "" : ", " + ClusterView.f(v.temp(tc), 0) + set.temp), tx, ty + 42, Draw.L, 500, 28, p.text2);
            }
            v.hit(x, y0, w, h, () -> v.screen = ClusterView.TYRES);
        });
        card(300, 1, (x, y, w, h) -> {
            d.label("12 V battery", x + 28, y + 56, Draw.L, 500, 34, p.text2);
            d.value(ClusterView.f(v.v(ClusterView.AUX), 1), "V", x + w - 28, y + 74, 72, 32, 600, false, Draw.R, p.text, v.st(ClusterView.AUX, true), false);
            v.voltGraph(x + 28, y + 112, w - 130, h - 172, "7 days ago");
            v.hit(x, y, w, h, () -> v.screen = ClusterView.VOLT);
        });
        final String front = Double.isNaN(v.v(ClusterView.RPM_FRONT)) ? "" : rpm(ClusterView.RPM_FRONT), rear = Double.isNaN(v.v(ClusterView.RPM_REAR)) ? "" : rpm(ClusterView.RPM_REAR);
        bare(210, (x, y, w, h) -> {
            float q = (w - GAP) / 2, x2 = x + q + GAP;
            v.pair(x, y, q, h, "Battery temp.", ClusterView.f(v.temp(v.v(ClusterView.T_MIN)), 0), ClusterView.f(v.temp(v.v(ClusterView.T_MAX)), 0), set.temp, "Lowest", "Highest", 64, v.st(ClusterView.T_MAX));
            v.pair(x2, y, q, h, "Battery allows", ClusterView.f(v.power(v.v(ClusterView.MAX_OUT)), 0), ClusterView.f(v.power(v.v(ClusterView.MAX_IN)), 0), set.power, "Out", "In", 64, v.st(ClusterView.MAX_OUT));
            v.hit(x, y, q, h, () -> v.screen = ClusterView.TEMP);
            v.hit(x2, y, q, h, () -> v.screen = ClusterView.ALLOWS);
        });
        bare(210, (x, y, w, h) -> {
            float q = (w - GAP) / 2, x2 = x + q + GAP;
            v.pair(x, y, q, h, "Cells", ClusterView.f(v.v(ClusterView.CELL_MIN), 2), ClusterView.f(v.v(ClusterView.CELL_MAX), 2), "V", "Lowest", "Highest", 60, v.st(ClusterView.CELL_MAX));
            v.pair(x2, y, q, h, "Motors", front, rear, "rpm", "Front", "Rear", 52, v.st(ClusterView.RPM_REAR));
            v.hit(x, y, q, h, () -> v.screen = ClusterView.CELLS);
            v.hit(x2, y, q, h, () -> v.screen = ClusterView.MOTORS);
        });
        bare(210, (x, y, w, h) -> {
            float q = (w - GAP) / 2, x2 = x + q + GAP, b = (h - GAP) / 2;
            v.big(x, y, q, h, "Battery health", ClusterView.f(v.v(ClusterView.SOH), 1), "%", 72, v.st(ClusterView.SOH, true));
            v.hit(x, y, q, h, () -> v.screen = ClusterView.HEALTH);
            v.button(x2, y, q, b, "Settings", false, () -> { v.screen = ClusterView.MENU; inTopic = false; });
            v.button(x2, y + b + GAP, q, b, "Debug", false, () -> v.screen = ClusterView.DEBUG);
        });
    }

    /** The main figure and up to four more: name, value, unit each. */
    private void facts(String main, String unit, String under, int state, String... q) {
        card(500, 0, (x, y, w, h) -> {
            d.value(main, unit, x + 26, y + 142, 124, 42, 600, false, Draw.L, p.text, state, false);
            d.label(under, x + 28, y + 194, Draw.L, 500, 30, p.text2);
            d.line(x + 28, y + 226, x + w - 28, y + 226, p.border, 2);
            for (int i = 0; i < 4; i++)
                if (q[i * 3] != null) v.figure(q[i * 3], q[i * 3 + 1], q[i * 3 + 2], x + 28 + i % 2 * (w / 2 - 18), y + 278 + i / 2 * 120, 56);
        });
    }

    private void keys(float x, float y, float w, String name, String a, String b) {
        d.label(name, x + 28, y + 50, Draw.L, 500, 32, p.text2);
        if (a == null) return;
        float at = x + w - 28;
        for (int i = 0; i < 2; i++) {
            String s = i == 0 ? b : a;
            d.label(s, at, y + 50, Draw.R, 500, 28, p.text2);
            at -= d.width(s) + 46;
            d.card(at, y + 36, 34, 10, 5, i == 0 ? v.orange() : p.drive, 0, 0);
            at -= 24;
        }
    }

    private void trend(String name, String a, String b, int from, int to, ClusterView.Conv conv, double least) {
        card(440, 1, (x, y, w, h) -> {
            keys(x, y, w, name, a, b);
            v.trendGraph(v.packRows, from, to, conv, least, v.voltFrom, v.voltTo, v.spans()[v.trendRange] + " ago", x + 28, y + 90, w - 140, h - 154);
        });
    }

    private void range() { bare(96, (x, y, w, h) -> v.ranges(x, y, w, h)); }

    private void volt(Runnable car) {
        header("12 V battery", car);
        final History.VoltStats q = v.hist().voltStats(v.voltFrom);
        double now = v.v(ClusterView.AUX);
        int s = v.st(ClusterView.AUX, true);
        double[] n = {q.running, q.afterParking, q.lowest, q.highest};
        String[] t = new String[4];
        for (int i = 0; i < 4; i++) t[i] = Double.isNaN(n[i]) ? "–" : ClusterView.f(n[i], 1);
        facts(ClusterView.f(now, 1), "V", s == Draw.NODATA ? "No reading yet" : ClusterView.VOLT_LEVEL[History.voltLevel(now)] + (s == Draw.NORMAL ? "" : ", last reading"), s,
                "When running", t[0], "V", "After parking", t[1], "V", "Lowest", t[2], "V", "Highest", t[3], "V");
        card(460, 1, (x, y, w, h) -> {
            d.label("Voltage over time", x + 28, y + 50, Draw.L, 500, 32, p.text2);
            d.label("Grey: app closed", x + w - 28, y + 50, Draw.R, 500, 28, p.text2);
            v.voltGraph(x + 28, y + 90, w - 136, h - 154, v.spans()[v.trendRange] + " ago");
        });
        card(156, 0, (x, y, w, h) -> v.voltShare(q, x + 28, y + 30, w - 56));
        range();
    }

    private void temp(Runnable car) {
        header("Battery temperature", car);
        String u = set.temp;
        facts(deg(ClusterView.T_AVG), u, "Average now", v.st(ClusterView.T_AVG), "Lowest", deg(ClusterView.T_MIN), u, "Highest", deg(ClusterView.T_MAX), u,
                "Outside", deg(ClusterView.OUTSIDE), u, "Cabin", deg(ClusterView.CABIN), u);
        trend("Over time", "Lowest", "Highest", 1, 2, v::temp, 4);
        range();
        card(392, 0, (x, y, w, h) -> {
            d.label("Each module now, " + u, x + 28, y + 50, Draw.L, 500, 32, p.text2);
            float q = (w - 56 - 30) / 4;
            for (int i = 0; i < 16; i++) {
                float cx = x + 28 + i % 4 * (q + 10), cy = y + 72 + i / 4 * 76;
                String m = String.format(Locale.ROOT, "000_Battery Pack B%02d", i + 1);
                d.card(cx, cy, q, 66, 14, p.subtle, 0, 0);
                d.label("" + (i + 1), cx + 14, cy + 43, Draw.L, 500, 26, p.text2);
                d.label(Double.isNaN(v.v(m)) ? "–" : deg(m), cx + q - 14, cy + 45, Draw.R, 600, 36, p.text);
            }
        });
    }

    private String deg(String n) { return ClusterView.f(v.temp(v.v(n)), 0); }

    // ---- Debug ----

    private void debug(Runnable car) {
        header("Debug", car);
        final boolean run = ObdService.running;
        int live = 0, all = 0;
        for (PidTemplate.Pid q : v.tiles) { all++; if (v.st(q.name) == Draw.NORMAL) live++; }
        String volts = ObdService.adapterVolts.replaceFirst("\\s*V$", "");
        final String[] name = {"Adapter", "Live", "One round", "Dropouts", "Adapter supply"};
        final String[] now = {v.online ? "Connected" : v.asleep ? "Car asleep" : run ? "Connecting" : "Stopped", live + " of " + all,
                v.online ? ClusterView.f(ObdService.cycleMs / 1000.0, 1) + " s" : "–", "" + ObdService.reconnects, volts.isEmpty() ? "–" : volts + " V"};
        card(326, 0, (x, y, w, h) -> {
            for (int i = 0; i < 5; i++) {
                d.label(name[i], x + 28, y + 56 + i * 58, Draw.L, 500, 32, p.text2);
                d.label(now[i], x + w - 28, y + 56 + i * 58, Draw.R, 600, 34, p.text);
            }
        });
        bare(96, (x, y, w, h) -> v.button(x, y, w, h, run ? "Stop reading" : "Start reading", false, () -> {
            Intent i = new Intent(v.getContext(), ObdService.class);
            if (ObdService.running) v.getContext().stopService(i);
            else v.getContext().startForegroundService(i);
        }));
        bare(96, (x, y, w, h) -> v.segments(x, y, w, h, v.showLog ? "Adapter log" : "Readings", s -> v.showLog = s.equals("Adapter log"), "Readings", "Adapter log"));
        if (v.showLog) {
            bare(96, (x, y, w, h) -> {
                float q = (w - GAP) / 2;
                v.button(x, y, q, h, v.pausedLog != null ? "Resume" : "Pause", v.pausedLog != null, () -> v.pausedLog = v.pausedLog == null ? ObdService.lastLog(40) : null);
                v.button(x + q + GAP, y, q, h, "Clear", false, () -> { ObdService.clearLog(); v.pausedLog = null; });
            });
            final List<ObdService.LogLine> log = v.pausedLog != null ? v.pausedLog : ObdService.lastLog(40);
            card(40 + 44 * Math.max(1, log.size()), 0, (x, y, w, h) -> {
                float ly = y + 50;
                for (int i = log.size() - 1; i >= 0; i--) { // newest first, so there is no need to scroll for it
                    ObdService.LogLine l = log.get(i);
                    d.label(l.dir.equals("TX") ? "Sent" : l.dir.equals("RX") ? "Got" : "Note", x + 28, ly, Draw.L, 600, 28, l.dir.equals("TX") ? p.drive : l.dir.equals("RX") ? p.regen : p.text);
                    d.font(500, 28, false);
                    d.text(d.fit(l.msg, w - 160), x + 118, ly, Draw.L, p.text);
                    ly += 44;
                }
            });
            return;
        }
        for (final PidTemplate.Pid q : v.tiles) {
            if (q.cell) continue;
            bare(76, (x, y, w, h) -> {
                int s = v.st(q.name, true);
                double val = v.v(q.name);
                String t = val == Math.rint(val) ? ClusterView.f(val, 0) : ClusterView.f(val, Math.abs(val) >= 100 ? 1 : 2);
                if (q.coded()) t = q.text(val);
                else if (!q.unit.isEmpty()) t += " " + (q.unit.equals("C") ? "°C" : q.unit);
                if (s == Draw.NODATA) t = "–";
                d.card(x, y, w, h, 20, p.card, 0, 0);
                d.font(600, 34, false);
                float tw = d.width(t);
                d.text(t, x + w - 26, y + 50, Draw.R, s == Draw.NORMAL ? p.text : s == Draw.STALE ? p.stale : p.text3);
                d.font(500, 30, false);
                d.text(d.fit(q.label, w - tw - 80), x + 26, y + 49, Draw.L, p.text2);
            });
        }
    }

    // ---- Settings ----

    private void menu(Runnable car) {
        if (!inTopic) {
            header("Settings", car);
            final String[] now = {"", set.car, set.guard.on ? "On, " + set.guard.minutes + " min" : "Off", set.upload ? "On" : "Off",
                    set.keepDays + " days", set.phones ? "On" : "Off", Updater.installed(v.getContext()), v.ads.address() == null ? "Not chosen" : v.ads.name()};
            for (int i : ClusterView.ORDER) {
                final int k = i;
                card(108, 0, (x, y, w, h) -> {
                    d.label(ClusterView.TOPIC[k], x + 28, y + 66, Draw.L, 600, 36, p.text);
                    d.font(500, 30, false);
                    d.text(d.fit(now[k], w - 330), x + w - 68, y + 65, Draw.R, p.text2);
                    d.label("›", x + w - 28, y + 70, Draw.R, 500, 48, p.text2);
                    v.hit(x, y, w, h, () -> { v.topic = k; inTopic = true; v.checks = false; });
                });
            }
            return;
        }
        final boolean checks = v.topic == 2 && v.checks;
        header(checks ? "Checks" : ClusterView.TOPIC[v.topic], checks ? () -> v.checks = false : () -> inTopic = false);
        if (v.topic == 0) {
            choice("Tyre pressure", null, set.tyre, s -> set.tyre = s, "psi", "bar", "kPa");
            choice("Temperature", null, set.temp, s -> set.temp = s, "°C", "°F");
            choice("Power", null, set.power, s -> set.power = s, "kW", "hp", "PS");
            choice("Torque", null, set.torque, s -> set.torque = s, "Nm", "lb-ft");
            choice("Efficiency", null, set.consumption, s -> set.consumption = s, "kWh/100km", "km/kWh", "Wh/km");
            choice("Distance", null, set.distance, s -> set.distance = s, "km", "miles");
        } else if (v.topic == 1) general();
        else if (checks) checkList();
        else if (v.topic == 2) autoClose();
        else if (v.topic == 3) upload();
        else if (v.topic == 4) data();
        else if (v.topic == 5) phones();
        else if (v.topic == 7) adapter();
        else update();
    }

    private float sub(String s) { return s == null ? 0 : s.length() > 44 ? 76 : 40; }

    private void words(String name, String sub, float x, float y, float room) {
        d.font(600, 34, false);
        d.text(d.fit(name, room), x + 28, y + 54, Draw.L, p.text);
        if (sub != null) wrap(sub, x + 28, y + 96, room);
    }

    private void choice(String name, String sub, String now, ClusterView.Pick pick, String... opts) {
        card(178 + sub(sub), 0, (x, y, w, h) -> {
            words(name, sub, x, y, w - 56);
            v.segments(x + 28, y + h - 104, w - 56, 84, now, s -> { pick.set(s); set.save(); }, opts);
        });
    }

    private void onOff(String name, String sub, boolean on, Runnable r) {
        card(sub == null ? 104 : 142, 0, (x, y, w, h) -> {
            d.label(name, x + 28, y + (sub == null ? 63 : 60), Draw.L, 600, 34, p.text);
            if (sub != null) v.note(sub, x + 28, y + 104, w - 270);
            v.flip(x + w - 148, y + (h - 66) / 2, on, r);
        });
    }

    private void steps(String name, String sub, String now, Runnable less, Runnable more) {
        card(178 + sub(sub), 0, (x, y, w, h) -> {
            words(name, sub, x, y, w - 56);
            float by = y + h - 104;
            v.button(x + 28, by, 150, 84, "−", false, () -> { less.run(); set.save(); });
            d.label(now, x + w / 2, by + 57, Draw.C, 600, 42, p.text);
            v.button(x + w - 178, by, 150, 84, "+", false, () -> { more.run(); set.save(); });
        });
    }

    private void action(String name, String sub, String button, boolean strong, Runnable r) {
        card(142, 0, (x, y, w, h) -> {
            float bw = button == null ? 0 : 200;
            d.font(600, 34, false);
            d.text(d.fit(name, w - 80 - bw), x + 28, y + 60, Draw.L, p.text);
            v.note(sub, x + 28, y + 104, w - 80 - bw);
            if (button != null) v.button(x + w - 228, y + 28, 200, 86, button, strong, r);
        });
    }

    private void general() {
        choice("Car", null, set.car, set::choose, Settings.CARS);
        steps("Usable battery", "Used for trips and parked losses. Match it to your car.", set.usable + " kWh", () -> set.battery(set.usable - 1), () -> set.battery(set.usable + 1));
        choice("Colours", "Auto is light from 7:00 to 19:00", set.theme, s -> set.theme = s, "Light", "Dark", "Auto");
        choice("Layout", "Auto picks it from the screen", set.layout, s -> set.layout = s, "Auto", "Phone", "Car screen");
        onOff("Open Charge by itself", "When charging starts", set.autoCharge, () -> set.autoCharge = !set.autoCharge);
        onOff("Keep the screen on", "While the app is open", set.awake, () -> {
            set.awake = !set.awake;
            ((MainActivity) v.getContext()).bars(true, p == Palette.LIGHT, p.bg);
        });
        boolean free = noSleep();
        action("Screen off", free ? "Keeps reading" : "Your phone may stop the app", free ? null : "Allow", true, () -> ((MainActivity) v.getContext()).askNoSleep());
        onOff("Open at power-on", "For a car screen, not a phone", set.startOnBoot, () -> set.startOnBoot = !set.startOnBoot);
    }

    private void autoClose() {
        final Safeguard.Config c = set.guard;
        onOff("Close when the car is off", "Protects the 12 V battery", c.on, () -> c.on = !c.on);
        final int[] steps = {1, 2, 3, 5, 10, 15, 20, 30, 45, 60};
        int at = 0;
        while (at < steps.length - 1 && steps[at] < c.minutes) at++;
        final int k = at;
        steps("Wait before closing", "You can press Keep on during this time", c.minutes + " min", () -> c.minutes = steps[Math.max(0, k - 1)], () -> c.minutes = steps[Math.min(steps.length - 1, k + 1)]);
        steps("Low 12 V level", "Closes after 30 seconds below this", ClusterView.f(c.lowVolts, 1) + " V", () -> c.lowVolts = Math.max(11.0, Math.round(c.lowVolts * 10 - 1) / 10.0),
                () -> c.lowVolts = Math.min(12.2, Math.round(c.lowVolts * 10 + 1) / 10.0));
        bare(96, (x, y, w, h) -> {
            float q = (w - GAP) / 2;
            v.button(x, y, q, h, "Checks", false, () -> v.checks = true);
            v.button(x + q + GAP, y, q, h, "Test now", false, () -> { if (ObdService.running) ObdService.guard.test(SystemClock.elapsedRealtime()); });
        });
        card(270, 0, (x, y, w, h) -> {
            d.label("Last times it closed", x + 28, y + 54, Draw.L, 500, 32, p.text2);
            List<double[]> log = v.history.shutdowns;
            if (log.isEmpty()) d.label("None yet", x + 28, y + 116, Draw.L, 600, 32, p.text);
            SimpleDateFormat day = new SimpleDateFormat("d MMM  HH:mm", Locale.ENGLISH);
            for (int i = 0; i < 3 && i < log.size(); i++) {
                double[] s = log.get(log.size() - 1 - i);
                d.label(day.format(new Date((long) s[0])), x + 28, y + 116 + i * 56, Draw.L, 500, 30, p.text2);
                d.label(Safeguard.WHY[(int) s[1]], x + 276, y + 116 + i * 56, Draw.L, 600, 30, p.text);
            }
        });
    }

    private void checkList() {
        final Safeguard g = ObdService.guard;
        final Safeguard.Config c = set.guard;
        check(1, "Driving", "Never closes while moving", g.moving, true, null);
        check(2, "Charging", "Never closes during a charge", g.charging, true, null);
        check(3, "High voltage off", "The best sign the car is off", g.hvOff, c.hv, () -> c.hv = !c.hv);
        check(4, "Car stopped answering", "Adapter works, car is asleep", g.silent, c.silent, () -> c.silent = !c.silent);
        check(5, "Adapter lost", "Also when you walk away", g.lost, c.lost, () -> c.lost = !c.lost);
        check(6, "12 V low", "Below " + ClusterView.f(c.lowVolts, 1) + " V", g.low, c.low, () -> c.low = !c.low);
    }

    private void check(int i, String name, String sub, boolean yes, boolean on, Runnable r) {
        card(178, 0, (x, y, w, h) -> {
            d.label(i + "  " + name, x + 28, y + 60, Draw.L, 600, 34, on ? p.text : p.text2);
            v.note(sub, x + 28, y + 104, w - (r == null ? 56 : 270));
            d.label("Now: " + (yes ? "Yes" : "No"), x + 28, y + 146, Draw.L, 600, 28, yes ? p.charge : p.text2);
            if (r != null) v.flip(x + w - 148, y + 56, on, r);
            else d.label("Always on", x + w - 28, y + 60, Draw.R, 600, 30, p.text2);
        });
    }

    private void upload() {
        String state = Uploader.state;
        onOff("Send to Home Assistant", !set.upload || state.isEmpty() || state.equals("OK") ? "Every 20 s, via Node-RED" : state, set.upload, () -> {
            set.upload = !set.upload;
            if (set.upload && set.uploadUrl.isEmpty()) v.editUpload();
        });
        action("Server", set.uploadUrl.isEmpty() ? "No address yet" : set.needGps ? "Only with a GPS lock" : "Address is set", "Change", false, v::editUpload);
        final String[] name = {"Sent", "Failed", "Last sent"}, val = {"" + Uploader.okCount, "" + Uploader.failCount,
                Uploader.lastOkMs == 0 ? "–" : new SimpleDateFormat("H:mm:ss", Locale.ROOT).format(new Date(Uploader.lastOkMs))};
        card(214, 0, (x, y, w, h) -> {
            for (int i = 0; i < 3; i++) {
                d.label(name[i], x + 28, y + 58 + i * 58, Draw.L, 500, 32, p.text2);
                d.label(val[i], x + w - 28, y + 58 + i * 58, Draw.R, 600, 34, p.text);
            }
        });
    }

    private void data() {
        final MainActivity a = (MainActivity) v.getContext();
        choice("Keep history", null, set.keepDays + " days", s -> v.keepDays(Integer.parseInt(s.split(" ")[0])), "30 days", "90 days", "120 days");
        action("Save a backup", "To a file on this phone", "Save", false, a::backup);
        action("Load a backup", "Deletes nothing", "Load", false, a::restore);
        card(364, 0, (x, y, w, h) -> {
            long[] n = v.history.stored();
            String[] name = {"Charges", "Tyre readings", "Parked times", "Size"};
            String[] val = {"" + n[0], String.format(Locale.ENGLISH, "%,d", n[1]), "" + n[2], ClusterView.f(Math.max(1, n[4] / 1024.0), 0) + " kB"};
            for (int i = 0; i < 4; i++) {
                d.label(name[i], x + 28, y + 58 + i * 58, Draw.L, 500, 32, p.text2);
                d.label(val[i], x + w - 28, y + 58 + i * 58, Draw.R, 600, 34, p.text);
            }
            wrap("Uninstalling the app deletes this. Save a backup first.", x + 28, y + 300, w - 56);
        });
    }

    private void phones() {
        final PhoneServer ps = PhoneServer.get(v.getContext());
        onOff("Phone view", !set.phones ? "For others on the same Wi-Fi" : !ps.error.isEmpty() ? ps.error : !ps.running() ? "Starts with the car connection"
                : PhoneServer.address() == null ? "No Wi-Fi connection" : "View only, same Wi-Fi", set.phones, () -> {
            set.phones = !set.phones;
            if (set.phones && ObdService.running) ps.start();
            else ps.stop();
        });
        final String link = ps.link();
        if (link != null) card(620, 0, (x, y, w, h) -> {
            v.drawQr(link, x + (w - 440) / 2, y + 28, 440);
            long s = ps.codeLeft() / 1000;
            d.label("Scan with the other phone's camera", x + w / 2, y + 524, Draw.C, 600, 32, p.text);
            d.label("Works once, for " + s / 60 + ":" + String.format(Locale.ROOT, "%02d", s % 60), x + w / 2, y + 570, Draw.C, 600, 30, p.text2);
        });
        else if (ps.running() && PhoneServer.address() != null) bare(96, (x, y, w, h) -> v.button(x, y, w, h, "Show QR code", true, ps::newCode));
        for (final PhoneServer.Phone q : ps.phones()) {
            boolean now = q.seenMs > 0 && SystemClock.elapsedRealtime() - q.seenMs < 10_000;
            action(q.name, now ? "Watching now" : "Not connected", "Remove", false, () -> ps.remove(q));
        }
    }

    private void adapter() {
        final Adapters a = v.ads;
        card(246, 0, (x, y, w, h) -> {
            d.font(600, 36, false);
            d.text(d.fit(a.address() == null ? "No adapter chosen" : a.name(), w - 56), x + 28, y + 60, Draw.L, p.text);
            v.note(v.adapterState(), x + 28, y + 106, w - 56);
            float q = (w - 56 - GAP) / 2;
            boolean share = !a.result().isEmpty();
            v.button(x + 28, y + 138, share ? q : w - 56, 84, a.searching ? "Searching" : "Search", a.address() == null, v::searchAdapters);
            if (share) v.button(x + 28 + q + GAP, y + 138, q, 84, "Share result", false, v::shareAdapter);
        });
        final List<Adapters.Found> list = a.list();
        if (list.isEmpty()) {
            final String no = a.blocked();
            card(130, 0, (x, y, w, h) -> wrap(no != null ? no : a.searching ? "Looking for Bluetooth devices" : "Plug the adapter in, switch the car on, then press Search.", x + 28, y + 60, w - 56));
        }
        for (final Adapters.Found f : list) {
            boolean on = f.address.equals(a.address());
            action(f.name, ClusterView.foundNote(f), on ? "Chosen" : "Use", on, () -> { a.choose(f); scroll = 0; });
        }
        choice("Connection", "Auto works for most. Change it only if yours will not connect.", a.linkMode(), a::linkMode, "Auto", "Bluetooth LE", "Classic");
    }

    private void update() {
        final Context c = v.getContext();
        final int s = Updater.state;
        final boolean moving = ObdService.running && ObdService.guard.moving;
        final boolean found = s == Updater.READY || s == Updater.LOADING || s == Updater.INSTALLING;
        final String line = s == Updater.CHECKING ? "Checking"
                : s == Updater.CURRENT ? "You have the newest version" : s == Updater.LOADING || s == Updater.INSTALLING ? Updater.step()
                : s == Updater.FAILED ? Updater.error
                : s == Updater.READY ? moving ? "Stop the car to install it" : Updater.notes : "Press Check to look for a new version on GitHub";
        final boolean can = (!Updater.busy() || Updater.waiting()) && !(s == Updater.READY && moving);
        final boolean failed = s == Updater.FAILED;
        card(failed ? 560 : can ? 372 : 270, 0, (x, y, w, h) -> {
            v.figure("Installed", Updater.installed(c), "", x + 28, y + 56, 76);
            if (found) v.figure("New", Updater.name, "", x + w / 2 + 10, y + 56, 76);
            if (failed) {
                d.font(600, 32, false);
                d.text(d.fit(line, w - 56), x + 28, y + 200, Draw.L, p.text);
                wrap(Updater.detail, x + 28, y + 244, w - 56);
                v.button(x + 28, y + 450, w / 2 - 36, 88, "Open GitHub", false, () -> Updater.page((MainActivity) c));
                v.button(x + w / 2 + 8, y + 450, w / 2 - 36, 88, "Check", true, () -> Updater.check(c));
                return;
            }
            wrap(line, x + 28, y + 196, w - 56);
            if (can && s == Updater.INSTALLING) v.button(x + 28, y + 262, w - 56, 88, "Try again", true, () -> Updater.again((MainActivity) c));
            else if (can && s != Updater.READY) v.button(x + 28, y + 262, w - 56, 88, "Check", false, () -> Updater.check(c));
            else if (can) v.button(x + 28, y + 262, w - 56, 88, "Update", true, () -> Updater.install((MainActivity) c));
        });
        action("Tour", "Six short pages", "Open", false, v.hello::tour);
        action("About", "Developer and credits", "Open", false, v.hello::about);
        action("Terms of use", "What you agreed to", "Read", false, v.hello::read);
    }

    // ---- questions above everything ----

    private float box(float W, float bottom, int line, int wash) {
        float w = Math.min(W - 32, 728), x = (W - w) / 2, y = bottom - 252;
        d.card(x, y, w, 244, 28, p.bg, line, 3);
        d.card(x, y, w, 244, 28, wash, line, 3);
        v.front(x, y, w, 244, () -> { });
        return x;
    }

    private void ask(float W, float bottom) {
        final PhoneServer ps = PhoneServer.get(v.getContext());
        final PhoneServer.Pending q = ps.asking();
        if (q == null) return;
        boolean full = ps.phones().size() >= PhoneServer.MAX_PHONES;
        float x = box(W, bottom, p.drive, p.driveWash), y = bottom - 252;
        d.label(full ? "Too many phones" : "Let this phone see the car?", x + 28, y + 56, Draw.L, 600, 34, p.text);
        v.note(full ? "Remove one in Settings, Phone first" : q.name + "  ·  view only, no location", x + 28, y + 100, 672);
        ends(x, y + 132, full ? null : "Allow", "Deny", () -> ps.answer(q, true), () -> ps.answer(q, false));
    }

    private void ends(float x, float y, String yes, String no, Runnable a, Runnable b) {
        float w = yes == null || no == null ? 672 : 329;
        if (no != null) {
            d.card(x + 28, y, w, 88, 24, p.subtle, 0, 0);
            d.label(no, x + 28 + w / 2, y + 56, Draw.C, 600, 32, p.text);
            v.front(x + 20, y - 8, w + 14, 104, b);
        }
        if (yes != null) {
            float yx = no == null ? x + 28 : x + 28 + 343;
            d.card(yx, y, w, 88, 24, p.text, 0, 0);
            d.label(yes, yx + w / 2, y + 56, Draw.C, 600, 32, p.bg);
            v.front(yx - 6, y - 8, w + 14, 104, a);
        }
    }

    private void countdown(float W, float bottom) {
        final Safeguard g = ObdService.guard;
        long left = v.demoLeft >= 0 ? v.demoLeft * 1000L : g.leftMs;
        if (left < 0 || v.demoLeft < 0 && !ObdService.running) return;
        if (v.demoLeft < 0 && set.guard.minutes > 1 && left > set.guard.minutes * 60_000L - 20_000) return;
        float x = box(W, bottom, p.warning, p.warningWash), y = bottom - 252;
        long s = (left + 999) / 1000;
        d.label("Closing in " + s / 60 + ":" + String.format(Locale.ROOT, "%02d", s % 60), x + 28, y + 56, Draw.L, 600, 36, p.text);
        v.note(Safeguard.WHY[v.demoLeft >= 0 ? Safeguard.HV_OFF : g.reason] + ". Lets the car sleep.", x + 28, y + 100, 672);
        ends(x, y + 132, "Keep on for 30 min", null, () -> { v.demoLeft = -1; g.keepOn(SystemClock.elapsedRealtime()); }, null);
    }
}
