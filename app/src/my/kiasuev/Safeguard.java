package my.kiasuev;

/**
 * Decides when the car is really off, so the app can let go of the adapter instead of keeping the car awake.
 * No Android code in here: the same class is replayed against recorded trips on a PC.
 *
 * The 12 V reading cannot be used to tell on from off: this car lets it sit at 12.3 V while driving. The inverter
 * capacitor can: it is only charged while the high-voltage contactors are closed. Once off, though, the car may
 * stop reading it and send 6553 ("no reading") instead of a low voltage. Then the ignition decides.
 */
final class Safeguard {
    static final int NONE = 0, HV_OFF = 1, SILENT = 2, LOST = 3, LOW_12V = 4, TEST = 5;
    static final String[] WHY = {"", "Car switched off", "Car stopped answering", "Adapter lost", "12 V battery low", "Test"};

    static final long KEEP_ON_MS = 30 * 60_000;
    private static final long FRESH_MS = 15_000, LOW_WAIT_MS = 30_000, TEST_WAIT_MS = 15_000;
    /** Contact lost in the middle of a charge: likely a radio problem, so allow time to get it back. */
    private static final long CHARGING_LOST_MS = 30 * 60_000;

    /** No real reading of this 800 V car comes near this. */
    static final double NO_READING = 1000;

    static final class Config {
        boolean on = true, hv = true, silent = true, lost = true, low = true;
        int minutes = 5;
        double lowVolts = 11.8;
    }

    static final class Input {
        boolean connected, charging;
        /** Age of the battery readings below. */
        long ageMs = Long.MAX_VALUE;
        double capacitor = Double.NaN, amps = Double.NaN, rpm = Double.NaN, kmh = Double.NaN, aux = Double.NaN;
        /** From a recent good satellite fix, else 0. */
        double gpsKmh;
        /** Known to be off, from a recent reading. */
        boolean ignitionOff;
    }

    // Results of the last step, for the screen.
    volatile boolean moving, charging, hvOff, silent, lost, low;
    volatile int reason = NONE;
    volatile long leftMs = -1;       // time to shutdown; -1 when not counting
    volatile long keepLeftMs;

    private long since = -1, lowSince = -1, testSince = -1, keepUntil = -1;
    private boolean wasCharging;

    /** Returns true when it is time to shut down. "now" must never jump, so not the wall clock. */
    synchronized boolean step(long now, Input in, Config c) {
        boolean fresh = in.ageMs < FRESH_MS;
        moving = fresh ? Math.abs(in.rpm) > 50 || in.kmh > 3 : in.gpsKmh > 15;
        charging = fresh && in.charging;
        hvOff = fresh && (in.capacitor < 100 || in.capacitor > NO_READING && in.ignitionOff && !charging)
                && Math.abs(in.amps) < 1 && !moving;
        silent = in.connected && !fresh;
        lost = !in.connected;
        low = fresh && in.aux > 6 && in.aux < c.lowVolts;
        if (fresh) wasCharging = in.charging;

        if (testSince >= 0) return count(now, testSince, TEST_WAIT_MS, TEST);

        boolean stay = moving || charging;
        if (stay) keepUntil = -1;
        keepLeftMs = Math.max(0, keepUntil - now);
        if (!c.on || stay || keepLeftMs > 0) {
            since = lowSince = -1;
            reason = NONE;
            leftMs = -1;
            return false;
        }

        int why = c.hv && hvOff ? HV_OFF : c.silent && silent ? SILENT : c.lost && lost ? LOST : NONE;
        // One clock for all three: a car switching off goes through them one after another.
        if (why == NONE) since = -1;
        else if (since < 0) since = now;
        if (!c.low || !low) lowSince = -1;
        else if (lowSince < 0) lowSince = now;

        long wait = c.minutes * 60_000L;
        if (wasCharging && why != HV_OFF) wait = Math.max(wait, CHARGING_LOST_MS);
        long left = why == NONE ? Long.MAX_VALUE : wait - (now - since);
        if (lowSince >= 0 && LOW_WAIT_MS - (now - lowSince) < left) return count(now, lowSince, LOW_WAIT_MS, LOW_12V);
        if (why != NONE) return count(now, since, wait, why);
        reason = NONE;
        leftMs = -1;
        return false;
    }

    private boolean count(long now, long from, long wait, int why) {
        reason = why;
        leftMs = Math.max(0, wait - (now - from));
        return leftMs == 0;
    }

    synchronized void keepOn(long now) {
        testSince = since = lowSince = -1;
        keepUntil = now + KEEP_ON_MS;
        keepLeftMs = KEEP_ON_MS;
        reason = NONE;
        leftMs = -1;
    }

    synchronized void reset() {
        testSince = since = lowSince = keepUntil = -1;
        wasCharging = false;
        reason = NONE;
        leftMs = -1;
        keepLeftMs = 0;
    }

    synchronized void test(long now) { testSince = now; }
}
