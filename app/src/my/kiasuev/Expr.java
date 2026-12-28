package my.kiasuev;

import java.util.ArrayList;
import java.util.Locale;

/**
 * Evaluates the equation column of a Torque-style PID file.
 * Supported: + - * /, "a<8" (shift left), Signed(x), Int16(a:b), Int24(a:b:c),
 * MAX(a:b), MIN(a:b), ABS(x), {x:bit}, val{Other PID name}, byte variables A..Z, AA..
 */
final class Expr {
    interface Ctx {
        /** Byte at variable index (A=0). Throws if the reply is too short. */
        double var(int index);
        /** Latest value of another PID, NaN if unknown. */
        double val(String name);
    }

    private final String s;
    private int p;
    private Ctx c;

    Expr(String src) {
        s = balance(src == null ? "" : src.trim());
    }

    /** The source files contain a few unbalanced brackets; drop stray ')' and close open '('. */
    private static String balance(String t) {
        StringBuilder b = new StringBuilder();
        int depth = 0;
        for (char ch : t.toCharArray()) {
            if (ch == '(') depth++;
            else if (ch == ')') {
                if (depth == 0) continue;
                depth--;
            }
            b.append(ch);
        }
        while (depth-- > 0) b.append(')');
        return b.toString();
    }

    synchronized double eval(Ctx ctx) {
        if (s.isEmpty()) return Double.NaN;
        c = ctx;
        p = 0;
        try {
            return expr();
        } catch (RuntimeException e) {
            return Double.NaN;
        }
    }

    private void ws() {
        while (p < s.length() && Character.isWhitespace(s.charAt(p))) p++;
    }

    private char peek() {
        ws();
        return p < s.length() ? s.charAt(p) : '\0';
    }

    private double expr() {
        double v = term();
        while (true) {
            char ch = peek();
            if (ch == '+') { p++; v += term(); }
            else if (ch == '-') { p++; v -= term(); }
            else return v;
        }
    }

    private double term() {
        double v = shift();
        while (true) {
            char ch = peek();
            if (ch == '*') { p++; v *= shift(); }
            else if (ch == '/') { p++; v /= shift(); }
            else return v;
        }
    }

    private double shift() {
        double v = unary();
        while (peek() == '<') {
            p++;
            if (peek() == '<') p++;
            v = v * Math.pow(2, unary());
        }
        return v;
    }

    private double unary() {
        if (peek() == '-') { p++; return -unary(); }
        if (peek() == '+') { p++; return unary(); }
        return primary();
    }

    private double primary() {
        char ch = peek();
        if (Character.isDigit(ch) || ch == '.') {
            int st = p;
            while (p < s.length() && (Character.isDigit(s.charAt(p)) || s.charAt(p) == '.')) p++;
            return Double.parseDouble(s.substring(st, p));
        }
        if (ch == '(') {
            p++;
            double v = expr();
            if (peek() == ')') p++;
            return v;
        }
        if (ch == '{') {
            p++;
            int colon = s.indexOf(':', p);
            int close = s.indexOf('}', p);
            if (colon < 0 || close < colon) throw new IllegalStateException("bit");
            int idx = varIndex(s.substring(p, colon).trim());
            int bit = Integer.parseInt(s.substring(colon + 1, close).trim());
            p = close + 1;
            return (((int) c.var(idx)) >> bit) & 1;
        }
        if (Character.isLetter(ch)) {
            int st = p;
            while (p < s.length() && Character.isLetterOrDigit(s.charAt(p))) p++;
            String id = s.substring(st, p);
            char next = p < s.length() ? s.charAt(p) : '\0';
            if (next == '{') {
                int close = s.indexOf('}', p);
                if (close < 0) throw new IllegalStateException("val");
                String name = s.substring(p + 1, close).trim();
                p = close + 1;
                return c.val(name);
            }
            if (next == '(') {
                p++;
                ArrayList<Double> a = new ArrayList<>();
                while (true) {
                    a.add(expr());
                    char sep = peek();
                    if (sep == ':' || sep == ',') { p++; continue; }
                    if (sep == ')') p++;
                    break;
                }
                return call(id.toUpperCase(Locale.ROOT), a);
            }
            return c.var(varIndex(id));
        }
        throw new IllegalStateException("unexpected '" + ch + "'");
    }

    private static double call(String fn, ArrayList<Double> a) {
        switch (fn) {
            case "SIGNED": { double x = a.get(0); return x > 127 ? x - 256 : x; }
            case "INT16": return a.get(0) * 256 + a.get(1);
            case "INT24": return a.get(0) * 65536 + a.get(1) * 256 + a.get(2);
            case "MAX": return Math.max(a.get(0), a.get(1));
            case "MIN": return Math.min(a.get(0), a.get(1));
            case "ABS": return Math.abs(a.get(0));
            default: return Double.NaN;
        }
    }

    /** A=0 .. Z=25, AA=26, AB=27 ... */
    static int varIndex(String id) {
        int n = 0;
        for (char ch : id.toUpperCase(Locale.ROOT).toCharArray()) {
            if (ch < 'A' || ch > 'Z') throw new IllegalStateException("var " + id);
            n = n * 26 + (ch - 'A' + 1);
        }
        return n - 1;
    }
}
