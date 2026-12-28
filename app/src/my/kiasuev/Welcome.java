package my.kiasuev;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Canvas;
import android.net.Uri;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.widget.OverScroller;

import java.util.ArrayList;
import java.util.List;

/** What comes before the dashboard: the splash, the terms (once) and a short tour for whoever wants it. */
final class Welcome {
    /** Raise this when the terms change, and everyone is asked again. */
    static final int TERMS = 2;
    private static final int OFF = 0, SPLASH = 1, AGREE = 2, OFFER = 3, TOUR = 4, READ = 5;
    private static final long SPLASH_MS = 4000;
    private static final String DEVELOPER = "https://github.com/anas-ivs";
    private static final int INK = 0xFF0B1413, WHITE = 0xFFF5F7F6, GREEN = 0xFF34D18F;

    static final String[][] TERM = {
            {"Use it at your own risk", "This is a free hobby app, given as it is, with no warranty. As far as the law allows, the maker is not liable for any damage, fault, cost or loss from using it."},
            {"It can drain the 12 V battery", "Leaving the app running or the adapter plugged in while parked can keep the car awake. That can flatten the 12 V battery, make it recharge more often and wear it out sooner. Auto-close lowers this risk but cannot rule it out."},
            {"Trust the car, not the app", "Readings can be late, wrong or missing. Always go by the car's own display and warnings."},
            {"Eyes on the road", "Set it up while parked. Do not operate it while driving."},
            {"Check your warranty", "The app only asks the car for readings. Check for yourself whether using an OBD adapter affects your warranty or insurance."},
            {"Your data", "Readings stay on this device unless you turn on uploads or phone view, or share them yourself. An upload includes your location. Not made or endorsed by Kia or Hyundai."},
    };

    private static final String[][] PAGE = {
            {"Drive", "Power, torque and efficiency over the last five minutes."},
            {"Charge", "Opens by itself when charging starts. Shows charging power, pack voltage and pack current."},
            {"Trips", "Energy used, battery left on arrival, past charges, and what the car loses while parked."},
            {"Car", "Tyres, batteries, cells and motors. Tap any of them to see its history."},
            {"Auto-close", "When the car is off, the app counts down and closes so the car can sleep. Tap Keep on if you need longer."},
            {"Your adapter", "Plug it into the car's OBD port and switch the car on. Then open Car, Settings, Adapter and press Search."},
    };
    private static final String[] DEMO = {"drive", "charge", "trips", "car"};

    private final ClusterView v;
    private int step = OFF, page, home;
    private long since;
    private float downX, downY, lastY;
    /** How far the terms are scrolled, and can be, in drawing units. */
    private float scroll, max;
    private boolean dragging;
    private OverScroller scroller;
    private VelocityTracker speed;
    /** Opened from Settings: stays until tapped. */
    private boolean held;
    /** Where the code is, in window pixels. */
    private float qrX, qrY, qrSide;
    private Draw d;
    private Palette p;

    Welcome(ClusterView v) { this.v = v; }

    boolean on() { return step != OFF; }

    static boolean agreed(Settings s) { return s.terms >= TERMS; }

    /** When the window opens. The splash is skipped when it only moved, for example into a split. */
    void begin(boolean splash) {
        since = SystemClock.elapsedRealtime();
        held = false;
        step = splash ? SPLASH : OFF;
        if (!splash) next();
    }

    private void next() {
        top();
        step = !agreed(v.set) ? AGREE : !v.set.tourAsked ? OFFER : OFF;
        if (step == OFF) ((MainActivity) v.getContext()).begin();
        v.invalidate();
    }

    void read() { top(); step = READ; }

    private void top() {
        if (scroller != null) scroller.forceFinished(true);
        scroll = 0;
    }

    void about() {
        since = SystemClock.elapsedRealtime();
        held = true;
        step = SPLASH;
    }

    private void leaveSplash() {
        if (held) step = OFF;
        else next();
        v.invalidate();
    }

    void tour() {
        home = v.screen;
        step = TOUR;
        show(0);
    }

    private void show(int k) {
        page = k;
        if (k < DEMO.length) {
            v.moving = true; // the sample car is on the move, so a page is not switched away
            v.setDemo(DEMO[k]);
            v.demo.putIfAbsent(ClusterView.AUX, 14.1);
            v.demo.putIfAbsent(ClusterView.T_AVG, 30.0);
            v.demo.putIfAbsent(ClusterView.T_MIN, 29.0);
            v.demo.putIfAbsent(ClusterView.T_MAX, 31.0);
            v.demo.putIfAbsent(ClusterView.CELL_MIN, 3.86);
            v.demo.putIfAbsent(ClusterView.CELL_MAX, 3.88);
            v.demo.putIfAbsent(ClusterView.SOH, 100.0);
            for (int i = 0; i < 4; i++) {
                v.demo.putIfAbsent("001_Tire Pressure " + ClusterView.TYRE[i], i < 2 ? 36.0 : 37.0);
                v.demo.putIfAbsent("001_Tire Temperature " + ClusterView.TYRE[i], 34.0 + i % 2);
            }
        } else v.setDemo("off");
        v.tick();
    }

    private void endTour() {
        v.setDemo("off");
        v.wasCharging = ObdService.charging;
        v.screen = home;
        asked();
    }

    private void asked() {
        v.set.tourAsked = true;
        v.set.save();
        next();
    }

    /** The real thing goes first: a car that sets off, a countdown or a phone asking to connect ends the tour. */
    void tick() {
        if (step == TOUR && ObdService.running && (ObdService.guard.moving || ObdService.guard.leftMs >= 0
                || PhoneServer.get(v.getContext()).asking() != null)) endTour();
        else if ((step == READ || step == SPLASH && held) && ObdService.running && ObdService.guard.leftMs >= 0) step = OFF;
    }

    /** False when Back should leave the app. */
    boolean back() {
        if (step == READ || step == SPLASH && held) step = OFF;
        else if (step == TOUR && page > 0) show(page - 1);
        else if (step == TOUR) endTour();
        else if (step == OFFER) asked();
        else return false;
        return true;
    }

    void touch(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) { downX = x; downY = lastY = y; }
        if ((step == AGREE || step == READ) && drag(e, y)) return;
        if (e.getActionMasked() != MotionEvent.ACTION_UP) return;
        if (step == SPLASH) {
            boolean code = x >= qrX && x < qrX + qrSide && y >= qrY && y < qrY + qrSide;
            if (code && !(ObdService.running && ObdService.guard.moving)) {
                try {
                    v.getContext().startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(DEVELOPER)));
                } catch (ActivityNotFoundException none) { /* no browser: the code can still be scanned */ }
            }
            leaveSplash();
            return;
        }
        if (step == TOUR && Math.abs(x - downX) > 60 * v.scale) {
            if (x < downX && page < PAGE.length - 1) show(page + 1);
            else if (x > downX && page > 0) show(page - 1);
            return;
        }
        for (ClusterView.Hit h : new ArrayList<>(v.hits)) {
            if (x >= h.x && x < h.x + h.w && y >= h.y && y < h.y + h.h) {
                h.run.run();
                v.performClick();
                v.tick();
                return;
            }
        }
    }

    /** True when the finger is scrolling the terms, so it is not a tap. */
    private boolean drag(MotionEvent e, float y) {
        int a = e.getActionMasked();
        if (speed == null) speed = VelocityTracker.obtain();
        if (a == MotionEvent.ACTION_DOWN) {
            dragging = false;
            speed.clear();
            if (scroller != null) scroller.forceFinished(true);
        }
        speed.addMovement(e);
        if (a == MotionEvent.ACTION_MOVE) {
            if (Math.abs(y - downY) > 14 * v.scale) dragging = true;
            if (dragging) {
                scroll = Math.max(0, Math.min(max, scroll + (lastY - y) / v.scale));
                v.invalidate();
            }
            lastY = y;
        }
        if (a != MotionEvent.ACTION_UP || !dragging) return dragging;
        dragging = false;
        speed.computeCurrentVelocity(1000);
        glide().fling(0, (int) (scroll * v.scale), 0, (int) -speed.getYVelocity(), 0, 0, 0, (int) Math.ceil(max * v.scale));
        v.postInvalidateOnAnimation();
        return true;
    }

    private OverScroller glide() {
        if (scroller == null) scroller = new OverScroller(v.getContext());
        return scroller;
    }

    void fling() {
        if (scroller == null || !scroller.computeScrollOffset()) return;
        scroll = Math.max(0, Math.min(max, scroller.getCurrY() / v.scale));
        v.postInvalidateOnAnimation();
    }

    // ---- drawing ----

    void draw(Canvas c) {
        d = v.d;
        p = v.p;
        v.clipTop = v.clipBottom = 0;
        float w = v.getWidth(), h = v.getHeight();
        if (step == SPLASH) splash(c, w, h);
        else if (step == TOUR) tourPage(w, h);
        else if (step == OFFER) offer(w, h);
        else terms(w, h);
    }

    /** Two eyes come up from behind a wall. */
    private void splash(Canvas c, float w, float h) {
        long t = SystemClock.elapsedRealtime() - since;
        if (!held && t >= SPLASH_MS) { v.post(() -> { if (step == SPLASH) next(); }); }
        boolean beside = w > h * 2; // room beside the name, otherwise the credit goes below it
        float s = beside ? h / 640 : Math.min(w / 760, h / 900), up = Math.min(1, t / 450f);
        up = 1 - (1 - up) * (1 - up) * (1 - up);
        c.drawColor(INK);
        c.save();
        float cx = beside ? w / 2 - 180 * s : w / 2, cy = beside ? h / 2 - 20 * s : h / 2 - 150 * s;
        v.place(cx, cy, s);
        float drop = (1 - up) * 230, wall = 0;
        for (int side = -1; side <= 1; side += 2) {
            float x = side * 93, y = wall - 92 + drop;
            d.dot(x, y, 113, INK);
            d.dot(x, y, 100, WHITE);
            d.dot(x + 40, y - 22, 48, INK);
            d.dot(x + 57, y - 40, 15, WHITE);
        }
        d.card(-3000, wall, 6000, 3000, 0, GREEN, 0, 0);
        for (int side = -1; side <= 1; side += 2) for (int i = -1; i <= 1; i++)
            d.card(side * 200 + i * 34 - 14, wall - (i == 0 ? 32 : 24) + drop * 0.4f, 28, 70, 14, WHITE, INK, 7);
        d.label("myKiasuEV", 0, 158, Draw.C, 600, 84, INK);
        d.label("Semua nak tahu", 0, 222, Draw.C, 500, 42, INK);
        d.label("Version " + Updater.installed(v.getContext()), 0, 256, Draw.C, 500, 18, INK);
        float q = Math.max(2, Math.round(64 * s / 33)) * 33 / s, x = beside ? w / 2 / s + 180 - q - 24 : -106, y = beside ? 252 : 290;
        x = (Math.round(cx + x * s) - cx) / s; // on whole pixels, so a small code still scans
        y = (Math.round(cy + y * s) - cy) / s;
        v.drawQr(DEVELOPER, x, y, q);
        qrX = cx + (x - 12) * s; qrY = cy + (y - 12) * s; qrSide = (q + 24) * s; // easier to tap than it is large
        float tx = beside ? x - 10 : x + q + 12, ty = y + q / 2;
        int al = beside ? Draw.R : Draw.L;
        d.label("Developer", tx, ty - 15, al, 500, 13, INK);
        d.label("github.com/anas-ivs", tx, ty + 4, al, 600, 15, INK);
        d.label("Built with Claude Code AI", tx, ty + 24, al, 500, 13, INK);
        c.restore();
        v.postInvalidateOnAnimation();
    }

    private List<String> lines(String s, float size, float room) {
        d.font(500, size, false);
        List<String> out = new ArrayList<>();
        StringBuilder b = new StringBuilder();
        for (String word : s.split(" ")) {
            if (b.length() > 0 && d.width(b + " " + word) > room) { out.add(b.toString()); b.setLength(0); }
            b.append(b.length() > 0 ? " " : "").append(word);
        }
        out.add(b.toString());
        return out;
    }

    private float para(String s, float x, float y, float room, float size) {
        for (String q : lines(s, size, room)) {
            d.label(q, x, y, Draw.L, 500, size, p.text2);
            y += size * 1.32f;
        }
        return y;
    }

    /** Fits W x H units into the window, in the middle. */
    private float[] fit(float w, float h, float W, float H) {
        float s = Math.min(w / W, h / H);
        v.scale = s;
        v.place(0, 0, s);
        return new float[]{(w / s - W) / 2, (h / s - H) / 2};
    }

    /** One full-width column to scroll through. The answer comes after the last of it. */
    private void terms(float w, float h) {
        boolean read = step == READ;
        float s = w > h * 1.3f ? h / 640 : w / (w < h * 0.8f ? 760 : 1080), W = w / s, H = h / s, x = 24, cw = W - 48, bar = 100;
        d.c.save();
        v.scale = s;
        v.place(0, 0, s);
        float[] ch = new float[TERM.length];
        float need = 104 + 128;
        for (int i = 0; i < TERM.length; i++) need += (ch[i] = 98 + lines(TERM[i][1], 32, cw - 64).size() * 42.24f) + 14;
        max = Math.max(0, need - H);
        scroll = Math.max(0, Math.min(max, scroll));
        boolean more = scroll < max - 4;
        v.clipTop = 0;
        v.clipBottom = more ? (H - bar) * s : h;
        float y = -scroll;
        d.label(read ? "Terms of use" : "Before you start", x + 4, y + 70, Draw.L, 600, 48, p.text);
        y += 104;
        for (int i = 0; i < TERM.length; i++) {
            d.card(x, y, cw, ch[i], 28, p.card, 0, 0);
            d.label(TERM[i][0], x + 32, y + 56, Draw.L, 600, 38, p.text);
            para(TERM[i][1], x + 32, y + 104, cw - 64, 32);
            y += ch[i] + 14;
        }
        float q = (cw - 14) / 2;
        if (read) v.button(x, y + 4, cw, 100, "Back", true, () -> step = OFF);
        else {
            v.button(x, y + 4, q, 100, "Close the app", false, MainActivity::close);
            v.button(x + q + 14, y + 4, q, 100, "I agree", true, () -> {
                v.set.terms = TERMS;
                v.set.save();
                next();
            });
        }
        if (max > 0) {
            float room = H - (more ? bar : 0) - 16, len = Math.max(60, room * H / need);
            d.card(W - 13, 8 + scroll / max * (room - len), 6, len, 3, p.borderStrong, 0, 0);
        }
        v.clipTop = v.clipBottom = 0;
        if (more) {
            d.card(0, H - bar, W, bar + 40, 0, p.bg, 0, 0);
            v.button(x, H - bar + 10, cw, 78, "Scroll down to read more", false, () -> {
                float by = Math.min(max - scroll, H - bar - 60);
                glide().startScroll(0, (int) (scroll * v.scale), 0, (int) Math.ceil(by * v.scale), 350);
                v.postInvalidateOnAnimation();
            });
        }
        d.c.restore();
    }

    private void offer(float w, float h) {
        d.c.save();
        float[] o = fit(w, h, 760, 560);
        float x = o[0] + 16, y = o[1], cx = o[0] + 380;
        d.label("Take a quick tour?", cx, y + 190, Draw.C, 600, 56, p.text);
        d.label("Six short pages.", cx, y + 250, Draw.C, 500, 32, p.text2);
        d.label("You can open it later from Settings, Update.", cx, y + 294, Draw.C, 500, 32, p.text2);
        v.button(x, y + 370, 357, 104, "Skip", false, this::asked);
        v.button(x + 371, y + 370, 357, 104, "Show me", true, this::tour);
        d.c.restore();
    }

    private void tourPage(float w, float h) {
        boolean wide = w > h * 1.1f, full = !v.phone && !v.split;
        float pw = full ? 1792 : 1005, ph = full ? 720 : 574; // the page itself, without its buttons
        float W = wide ? 1640 : 760, shotW = wide ? 960 : 728, shotH = shotW * ph / pw, H = wide ? Math.max(shotH, 420) + 90 : 90 + shotH + 440;
        d.c.save();
        float[] o = fit(w, h, W, H);
        float s = v.scale, x = o[0] + 16, y = o[1] + (wide ? 60 : 86);
        final float hx = v.hitX, hy = v.hitY;
        if (page < DEMO.length) {
            boolean split = v.split;
            v.split = !full;
            d.c.save();
            v.place(x, y, shotW / pw);
            d.card(0, 0, pw, ph, 40, p.bg, p.border, 5);
            d.c.clipRect(4f, 4f, pw - 4, ph - 4);
            if (page == 0) v.drive();
            else if (page == 1) v.charge();
            else if (page == 2) v.trips();
            else v.car();
            d.c.restore();
            v.split = split;
            v.hits.clear(); // a picture, not the page
            v.hitX = hx; v.hitY = hy; v.hitS = s;
        } else {
            d.card(x, y, shotW, shotH, 28, p.card, 0, 0);
            if (page == 4) closing(x + shotW / 2, y + shotH / 2);
            else lamps(x + (shotW - 560) / 2, y + shotH / 2);
        }
        float tx = wide ? x + shotW + 44 : x + 8, ty = wide ? y + 60 : y + shotH + 80, room = wide ? W - shotW - 76 - 16 : 712;
        d.label(PAGE[page][0], tx, ty, Draw.L, 600, 52, p.text);
        String text = PAGE[page][1] + (page == 0 && !full ? " Swipe the dial to switch between them." : "");
        para(text, tx, ty + 58, room, 33);
        if (page < DEMO.length) d.label("Example readings", wide ? x + 12 : o[0] + W - 24, wide ? y - 16 : ty, wide ? Draw.L : Draw.R, 500, 26, p.text3);
        float by = wide ? y + Math.max(shotH, 420) - 104 : o[1] + H - 120, dots = by - 40;
        for (int i = 0; i < PAGE.length; i++) d.dot(tx + 8 + i * 30, dots, i == page ? 9 : 6, i == page ? p.text : p.borderStrong);
        boolean last = page == PAGE.length - 1;
        float q = (room - 14) / 2, bx = wide ? tx : x, bw = wide ? room : 728;
        q = (bw - 14) / 2;
        v.button(bx, by, q, 104, page == 0 ? "Skip" : "Back", false, page == 0 ? this::endTour : () -> show(page - 1));
        v.button(bx + q + 14, by, q, 104, last ? "Done" : "Next", true, last ? this::endTour : () -> show(page + 1));
        if (page > 0 && !last) {
            float ex = o[0] + W - 16;
            d.label("Skip", ex - 12, (wide ? y - 16 : o[1] + 56), Draw.R, 600, 32, p.text2);
            v.hit(ex - 150, o[1] - 10, 166, wide ? 64 : 92, this::endTour);
        }
        d.c.restore();
    }

    /** What the countdown looks like. */
    private void closing(float cx, float cy) {
        float x = cx - 320, y = cy - 122;
        d.card(x, y, 640, 244, 28, p.warningWash, p.warning, 3);
        d.label("Closing in 4:32", x + 28, y + 58, Draw.L, 600, 38, p.text);
        d.label("Car switched off. Lets the car sleep.", x + 28, y + 102, Draw.L, 500, 29, p.text2);
        d.card(x + 28, y + 132, 584, 88, 24, p.text, 0, 0);
        d.label("Keep on for 30 min", cx, y + 187, Draw.C, 600, 32, p.bg);
    }

    /** What the two small lights mean. */
    private void lamps(float x, float cy) {
        d.iconStatus(0, x + 26, cy - 112, 50, p.text);
        d.label("Car", x + 68, cy - 100, Draw.L, 600, 34, p.text);
        d.iconStatus(1, x + 306, cy - 112, 50, p.text);
        d.label("Upload", x + 348, cy - 100, Draw.L, 600, 34, p.text);
        String[] name = {"Working", "Waiting", "Problem", "Off"};
        int[] col = {p.charge, p.warning, p.critical, p.text3};
        for (int i = 0; i < 4; i++) {
            float lx = x + 26 + i % 2 * 280, ly = cy - 10 + i / 2 * 76;
            d.dot(lx, ly, 13, col[i]);
            if (i == 3) d.dot(lx, ly, 7, p.card);
            d.label(name[i], lx + 42, ly + 12, Draw.L, 500, 34, p.text2);
        }
    }
}
