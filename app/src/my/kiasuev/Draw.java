package my.kiasuev;

import android.content.res.AssetManager;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;

/** Drawing helpers and the original icon set from the design handoff. */
class Draw {
    static final int NORMAL = 0, STALE = 1, NODATA = 2;
    static final int L = 0, C = 1, R = 2;

    Canvas c;
    Palette p;
    private final Typeface[] sans = new Typeface[3], mono = new Typeface[3];
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), stroke = new Paint(Paint.ANTI_ALIAS_FLAG),
            type = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final RectF rect = new RectF();
    private final Path path = new Path();
    private final DashPathEffect dash = new DashPathEffect(new float[]{4, 4}, 0);

    Draw(AssetManager a) {
        String[] w = {"Regular", "Medium", "SemiBold"};
        for (int i = 0; i < 3; i++) {
            sans[i] = Typeface.createFromAsset(a, "sans-" + w[i] + ".ttf");
            mono[i] = Typeface.createFromAsset(a, "mono-" + w[i] + ".ttf");
        }
        stroke.setStyle(Paint.Style.STROKE);
        type.setFontFeatureSettings("tnum");
    }

    void card(float x, float y, float w, float h, float r, int fillCol, int strokeCol, float lw) {
        rect.set(x, y, x + w, y + h);
        r = Math.min(r, Math.min(w, h) / 2);
        if (fillCol != 0) { fill.setColor(fillCol); c.drawRoundRect(rect, r, r, fill); }
        if (strokeCol != 0) { pen(strokeCol, lw, false); c.drawRoundRect(rect, r, r, stroke); }
    }

    private void pen(int col, float w, boolean round) {
        stroke.setColor(col);
        stroke.setStrokeWidth(w);
        stroke.setStrokeCap(round ? Paint.Cap.ROUND : Paint.Cap.BUTT);
        stroke.setStrokeJoin(round ? Paint.Join.ROUND : Paint.Join.MITER);
    }

    void line(float x1, float y1, float x2, float y2, int col, float w) {
        pen(col, w, false);
        c.drawLine(x1, y1, x2, y2, stroke);
    }

    void arc(float cx, float cy, float r, float start, float end, int col, float w) {
        pen(col, w, false);
        rect.set(cx - r, cy - r, cx + r, cy + r);
        c.drawArc(rect, start, end - start, false, stroke);
    }

    /** A straight mark across a gauge ring, from radius r1 to r2 at an angle. */
    void radial(float cx, float cy, double deg, float r1, float r2, int col, float w) {
        double a = Math.toRadians(deg);
        float cos = (float) Math.cos(a), sin = (float) Math.sin(a);
        line(cx + cos * r1, cy + sin * r1, cx + cos * r2, cy + sin * r2, col, w);
    }

    void dot(float x, float y, float r, int col) { fill.setColor(col); c.drawCircle(x, y, r, fill); }

    void ring(float x, float y, float r, int col, float w) { pen(col, w, false); c.drawCircle(x, y, r, stroke); }

    void font(int weight, float size, boolean isMono) {
        type.setTypeface((isMono ? mono : sans)[weight >= 600 ? 2 : weight >= 500 ? 1 : 0]);
        type.setTextSize(size);
    }

    float width(String s) { return type.measureText(s); }

    void text(String s, float x, float y, int align, int col) {
        type.setColor(col);
        if (align != L) x -= width(s) / (align == C ? 2 : 1);
        c.drawText(s, x, y, type);
    }

    void label(String s, float x, float y, int align, int weight, float size, int col) {
        font(weight, size, false);
        text(s, x, y, align, col);
    }

    void mono(String s, float x, float y, int align, int weight, float size, int col) {
        font(weight, size, true);
        text(s, x, y, align, col);
    }

    /** Shortens a string with an ellipsis so that it fits, using the current font. */
    String fit(String s, float max) {
        if (width(s) <= max) return s;
        int n = type.breakText(s, true, max - width("…"), null);
        return s.substring(0, n) + "…";
    }

    /** One reading: normal, stale (muted with a dashed amber underline) or no data (a dash). */
    void value(String s, String unit, float x, float y, float size, float unitSize, int weight, boolean isMono,
               int align, int col, int state, boolean staleDot) {
        if (state == NODATA) { s = "——"; unit = ""; }
        String u = unit.isEmpty() ? "" : " " + unit;
        font(weight, size, isMono);
        float vw = width(s), uw = 0;
        if (!u.isEmpty()) { font(500, unitSize, false); uw = width(u); }
        if (align == R) x -= vw + uw;
        else if (align == C) x -= (vw + uw) / 2;
        font(weight, size, isMono);
        text(s, x, y, L, state == NODATA ? p.noData : state == STALE ? p.stale : col);
        if (!u.isEmpty()) {
            font(500, unitSize, false);
            text(u, x + vw, y, L, state == STALE ? p.stale : p.text3);
        }
        if (state == STALE) {
            pen(p.staleLine, 1.5f, false);
            stroke.setPathEffect(dash);
            c.drawLine(x, y + 6, x + vw, y + 6, stroke);
            stroke.setPathEffect(null);
            if (staleDot) ring(x + vw + uw + 9, y - size * 0.35f, 3.5f, p.staleLine, 1.6f);
        }
    }

    void triangle(float x, float y, boolean up, int col) {
        float d = up ? 1 : -1;
        path.reset();
        path.moveTo(x, y - 5 * d);
        path.lineTo(x + 5.5f, y + 4.5f * d);
        path.lineTo(x - 5.5f, y + 4.5f * d);
        path.close();
        fill.setColor(col);
        c.drawPath(path, fill);
    }

    void carBody(float cx, float top, float h) {
        path.reset();
        path.moveTo(cx - 42, top + 6);
        path.quadTo(cx, top - 6, cx + 42, top + 6);
        path.quadTo(cx + 64, top + 20, cx + 64, top + 68);
        path.lineTo(cx + 64, top + h - 44);
        path.quadTo(cx + 62, top + h - 6, cx + 38, top + h);
        path.lineTo(cx - 38, top + h);
        path.quadTo(cx - 62, top + h - 6, cx - 64, top + h - 44);
        path.lineTo(cx - 64, top + 68);
        path.quadTo(cx - 64, top + 20, cx - 42, top + 6);
        path.close();
        fill.setColor(p.carFill);
        c.drawPath(path, fill);
        pen(p.carStroke, 2, false);
        c.drawPath(path, stroke);
        path.reset();
        path.moveTo(cx - 44, top + 102);
        path.quadTo(cx, top + 88, cx + 44, top + 102);
        path.lineTo(cx + 38, top + 236);
        path.quadTo(cx, top + 246, cx - 38, top + 236);
        path.close();
        pen(p.borderStrong, 1.4f, false);
        c.drawPath(path, stroke);
        ring(cx + 20, top + 142, 4, p.text3, 1.4f);
    }

    // ---- icons, drawn in a 24 x 24 box ----

    private void begin(float cx, float cy, float size, float origin) {
        c.save();
        c.translate(cx, cy);
        c.scale(size / 24, size / 24);
        c.translate(-origin, -origin);
        path.reset();
    }

    void iconDrive(float cx, float cy, float size, int col) {
        begin(cx, cy, size, 12);
        pen(col, 2.1f, true);
        rect.set(3.5f, 4.5f, 20.5f, 21.5f);
        c.drawArc(rect, 140, 260, false, stroke);
        c.drawLine(12, 13, 17.5f, 7.5f, stroke);
        dot(12, 13, 1.8f, col);
        c.restore();
    }

    /** Small status marks: the plug to the car, and the upload to the house. */
    void iconStatus(int which, float cx, float cy, float size, int col) {
        begin(cx, cy, size, 12);
        pen(col, 2.4f, true);
        if (which == 0) {
            c.drawLine(8.5f, 2.5f, 8.5f, 8, stroke);
            c.drawLine(15.5f, 2.5f, 15.5f, 8, stroke);
            path.moveTo(5, 8); path.lineTo(19, 8); path.lineTo(19, 11.5f);
            path.cubicTo(19, 18, 5, 18, 5, 11.5f);
            path.close();
            c.drawPath(path, stroke);
            c.drawLine(12, 16.5f, 12, 22, stroke);
        } else {
            path.moveTo(2.5f, 11.5f); path.lineTo(12, 3); path.lineTo(21.5f, 11.5f);
            c.drawPath(path, stroke);
            path.reset();
            path.moveTo(5.5f, 10); path.lineTo(5.5f, 21); path.lineTo(18.5f, 21); path.lineTo(18.5f, 10);
            c.drawPath(path, stroke);
        }
        c.restore();
    }

    void iconBolt(float cx, float cy, float size, int col, boolean filled) {
        begin(cx, cy, size, 12);
        path.moveTo(13.5f, 2.5f); path.lineTo(5.5f, 13.5f); path.lineTo(11.5f, 13.5f);
        path.lineTo(10.5f, 21.5f); path.lineTo(18.5f, 10.5f); path.lineTo(12.5f, 10.5f);
        path.close();
        fill.setColor(col);
        pen(col, 2, true);
        c.drawPath(path, filled ? fill : stroke);
        c.restore();
    }

    void iconDebug(float cx, float cy, float size, int col) {
        begin(cx, cy, size, 12);
        pen(col, 2, true);
        rect.set(3, 4, 21, 20);
        c.drawRoundRect(rect, 3, 3, stroke);
        path.moveTo(7.5f, 9.5f); path.lineTo(10.8f, 12); path.lineTo(7.5f, 14.5f);
        c.drawPath(path, stroke);
        c.drawLine(13, 14.5f, 16.5f, 14.5f, stroke);
        c.restore();
    }

    void iconMenu(float cx, float cy, float size, int col) {
        begin(cx, cy, size, 12);
        float[] ys = {6.5f, 12, 17.5f}, ks = {9, 15.5f, 11};
        for (int i = 0; i < 3; i++) {
            pen(col, 2, true);
            c.drawLine(3.5f, ys[i], 20.5f, ys[i], stroke);
            dot(ks[i], ys[i], 2.3f, col);
        }
        c.restore();
    }

    void iconEnergy(float cx, float cy, float size, int col) {
        begin(cx, cy, size, 0);
        pen(col, 2, true);
        c.drawLine(-9, -9, -9, 9, stroke);
        c.drawLine(-9, 9, 9, 9, stroke);
        path.reset();
        path.moveTo(-5, 3);
        path.lineTo(-1, -3);
        path.lineTo(3, 1);
        path.lineTo(8, -7);
        c.drawPath(path, stroke);
        c.restore();
    }

    void iconTyre(float cx, float cy, float size, int col) {
        begin(cx, cy, size, 0);
        ring(0, 0, 9.2f, col, 2.6f);
        ring(0, 0, 4.6f, col, 1.6f);
        for (int i = 0; i < 5; i++) {
            pen(col, 1.6f, true);
            c.drawLine(0, -4.6f, 0, -1.4f, stroke);
            c.rotate(72);
        }
        c.restore();
    }

    /** A line through points (x0, y0, x1, y1, ...), with an optional tint down to a baseline. NaN breaks it. */
    void plot(float[] xy, int col, float w, float base, int tint) {
        path.reset();
        boolean pen = false;
        for (int i = 0; i < xy.length; i += 2) {
            if (Float.isNaN(xy[i + 1])) { pen = false; continue; }
            if (pen) path.lineTo(xy[i], xy[i + 1]); else path.moveTo(xy[i], xy[i + 1]);
            pen = true;
        }
        if (tint != 0) {
            Path area = new Path();
            int first = -1, last = -1;
            for (int i = 0; i < xy.length; i += 2) if (!Float.isNaN(xy[i + 1])) { if (first < 0) first = i; last = i; }
            if (last > first) {
                area.moveTo(xy[first], base);
                for (int i = first; i <= last; i += 2) if (!Float.isNaN(xy[i + 1])) area.lineTo(xy[i], xy[i + 1]);
                area.lineTo(xy[last], base);
                area.close();
                fill.setColor(tint);
                c.drawPath(area, fill);
            }
        }
        pen(col, w, true);
        c.drawPath(path, stroke);
    }

    void dashed(float x1, float y1, float x2, float y2, int col, float w) {
        pen(col, w, false);
        stroke.setPathEffect(dash);
        c.drawLine(x1, y1, x2, y2, stroke);
        stroke.setPathEffect(null);
    }

    void iconFan(float cx, float cy, float size, int col, boolean active) {
        begin(cx, cy, size, 0);
        ring(0, 0, 9.5f, col, 1.6f);
        path.moveTo(0, -1.5f);
        path.quadTo(5.5f, -2.5f, 6.2f, -7.2f);
        path.quadTo(1.2f, -7.8f, -1.2f, -3);
        path.close();
        c.rotate(-17);
        for (int i = 0; i < 3; i++) {
            fill.setColor(col);
            c.drawPath(path, active ? fill : stroke);
            c.rotate(120);
        }
        dot(0, 0, 2, col);
        c.restore();
    }

    void iconAmbient(float cx, float cy, float size, int col) {
        begin(cx, cy, size, 0);
        ring(0, 0, 4.2f, col, 1.9f);
        pen(col, 1.9f, true);
        for (int i = 0; i < 8; i++) {
            c.drawLine(6.8f, 0, 9.2f, 0, stroke);
            c.rotate(45);
        }
        c.restore();
    }

    void iconCabin(float cx, float cy, float size, int col) {
        begin(cx, cy, size, 12);
        pen(col, 1.9f, true);
        path.moveTo(7, 5); path.lineTo(9.2f, 14.5f); path.lineTo(17.5f, 14.5f); path.lineTo(19, 19);
        path.moveTo(13.5f, 7); path.quadTo(15, 9, 13.5f, 11);
        path.moveTo(17, 7); path.quadTo(18.5f, 9, 17, 11);
        c.drawPath(path, stroke);
        c.restore();
    }

    void icon12V(float cx, float cy, float size, int col) {
        begin(cx, cy, size, 12);
        pen(col, 1.8f, false);
        rect.set(3, 7, 21, 19);
        c.drawRoundRect(rect, 2, 2, stroke);
        fill.setColor(col);
        c.drawRect(6, 4.5f, 9, 7, fill);
        c.drawRect(15, 4.5f, 18, 7, fill);
        c.drawLine(6.5f, 13, 9.5f, 13, stroke);
        c.drawLine(8, 11.5f, 8, 14.5f, stroke);
        c.drawLine(14.5f, 13, 17.5f, 13, stroke);
        c.restore();
    }

    void iconMoon(float cx, float cy, float size, int col) {
        begin(cx, cy, size, 12);
        pen(col, 2, true);
        rect.set(4.5f, 4.5f, 19.5f, 19.5f);
        path.addArc(rect, 35, 220);
        path.quadTo(11, 12, 18.2f, 16.3f);
        c.drawPath(path, stroke);
        c.restore();
    }

    void iconCar(float cx, float cy, float size, int col) {
        begin(cx, cy, size, 0);
        pen(col, 2, true);
        path.moveTo(-11, 7); path.lineTo(-11, 0); path.lineTo(-7.5f, -7); path.lineTo(7.5f, -7);
        path.lineTo(11, 0); path.lineTo(11, 7); path.close();
        path.moveTo(-11, 0); path.lineTo(11, 0);
        c.drawPath(path, stroke);
        c.restore();
    }

    void iconWindow(float cx, float cy, float size, int col, boolean divided) {
        begin(cx, cy, size, 0);
        pen(col, 2, true);
        c.drawRect(-11, -7.5f, 11, 7.5f, stroke);
        if (divided) c.drawLine(1, -7.5f, 1, 7.5f, stroke);
        c.restore();
    }
}
