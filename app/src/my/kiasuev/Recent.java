package my.kiasuev;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** The last five minutes of power, torque and energy use, and the highest of each since the app started. */
final class Recent {
    static final long SPAN_MS = 300_000;
    static final int KW = 0, NM = 1, USE = 2;

    private static final ArrayDeque<double[]> rows = new ArrayDeque<>(); // time, kW, Nm, kWh/100 km, front and rear motor rpm
    private static final double[] low = new double[3], high = new double[3];

    /** Torque from power and shaft speed; near standstill the sum means nothing. */
    static double torque(double kw, double rpm) {
        return Math.abs(rpm) > 300 ? kw * 9549.3 / Math.abs(rpm) : Double.NaN;
    }

    static synchronized void add(long now, double kw, double nm, double use, double front, double rear) {
        double[] r = {now, kw, nm, use, Math.abs(front), Math.abs(rear)};
        rows.add(r);
        while (!rows.isEmpty() && now - rows.peek()[0] > SPAN_MS) rows.poll();
        for (int i = 0; i < 3; i++) {
            if (r[i + 1] < low[i]) low[i] = r[i + 1];
            if (r[i + 1] > high[i]) high[i] = r[i + 1];
        }
    }

    static synchronized List<double[]> rows() { return new ArrayList<>(rows); }

    /** Lowest (zero or less) and highest seen. */
    static synchronized double[] seen(int what) { return new double[]{low[what], high[what]}; }

    /** A made-up drive for checking the layout. */
    static List<double[]> demo(long now) {
        List<double[]> out = new ArrayList<>();
        for (int s = 0; s <= 300; s++) {
            double pull = Math.exp(-Math.pow((s - 90) / 9.0, 2)) * 60 + Math.exp(-Math.pow((s - 230) / 10.0, 2)) * 95;
            double brake = Math.exp(-Math.pow((s - 150) / 9.0, 2)) * 45 + Math.exp(-Math.pow((s - 25) / 8.0, 2)) * 25;
            double kw = 14 + 2 * Math.sin(s / 11.0) + pull - brake;
            out.add(new double[]{now - (300 - s) * 1000L, kw, kw * 1.6, 17 + kw * 0.35 - 5, Math.max(0, pull * 60), 5200 + pull * 20 - brake * 30});
        }
        return out;
    }
}
