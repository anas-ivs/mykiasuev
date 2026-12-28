package my.kiasuev;

import android.content.Context;
import android.content.SharedPreferences;

/** The options on the Menu screen. */
final class Settings {
    private static Settings instance;
    private final SharedPreferences prefs;

    static final String[] CARS = {"EV6", "EV9", "Ioniq 5", "Ioniq 6"};
    private static final int[] USABLE = {74, 96, 70, 74}, MASS = {2200, 2800, 2200, 2100};

    /** A phone or tablet held upright by nature, not a car screen or box. */
    final boolean isPhone;
    /** "Auto", "Phone" or "Car screen". */
    volatile String layout;
    volatile boolean awake, sleepAsked, tourAsked;
    /** Which terms the owner agreed to; 0 for none yet. */
    volatile int terms;

    boolean phone() { return layout.equals("Phone") || layout.equals("Auto") && isPhone; }

    /** Car screens are made wide; phones, also folding ones, are made tall and only turned sideways. */
    private static boolean tall(Context c) {
        android.hardware.display.DisplayManager m = (android.hardware.display.DisplayManager) c.getSystemService(Context.DISPLAY_SERVICE);
        android.view.Display d = m == null ? null : m.getDisplay(android.view.Display.DEFAULT_DISPLAY);
        if (d == null) return false;
        android.graphics.Point q = new android.graphics.Point();
        d.getRealSize(q);
        if (q.x >= q.y * 2.4) return false; // wider than any phone, whatever it says about its rotation
        boolean turned = d.getRotation() % 2 == 1;
        return (turned ? q.y : q.x) < (turned ? q.x : q.y);
    }

    volatile String car;
    /** kWh between 0 and 100 % on the display. */
    volatile int usable;
    volatile String tyre, temp, power, torque, consumption, distance, theme, uploadUrl;
    /** Apps opened beside this one, last used first. */
    volatile String beside;
    volatile int keepDays;
    volatile boolean autoCharge, startOnBoot, upload, needGps, phones;
    final Safeguard.Config guard = new Safeguard.Config();

    static synchronized Settings load(Context c) {
        if (instance == null) instance = new Settings(c.getApplicationContext());
        return instance;
    }

    private Settings(Context c) {
        prefs = c.getSharedPreferences("settings", Context.MODE_PRIVATE);
        isPhone = tall(c);
        layout = prefs.getString("layout", "Auto");
        awake = prefs.getBoolean("awake", true);
        sleepAsked = prefs.getBoolean("sleepAsked", false);
        terms = prefs.getInt("terms", 0);
        tourAsked = prefs.getBoolean("tourAsked", false);
        car = prefs.getString("car", CARS[0]);
        battery(prefs.getInt("usable", USABLE[index()]));
        tyre = prefs.getString("tyre", "bar");
        temp = prefs.getString("temp", "°C");
        power = prefs.getString("power", "kW");
        torque = prefs.getString("torque", "Nm");
        consumption = prefs.getString("consumption", "kWh/100km");
        distance = prefs.getString("distance", "km");
        theme = prefs.getString("theme", "Dark");
        beside = prefs.getString("beside", "");
        autoCharge = prefs.getBoolean("autoCharge", true);
        startOnBoot = prefs.getBoolean("startOnBoot", !phone());
        upload = prefs.getBoolean("upload", false);
        uploadUrl = prefs.getString("uploadUrl", ""); // never ship an address: each owner enters their own
        needGps = prefs.getBoolean("needGps", false);
        keepDays = prefs.getInt("keepDays", 90);
        phones = prefs.getBoolean("phones", false);
        guard.on = prefs.getBoolean("guard", true);
        guard.hv = prefs.getBoolean("guardHv", true);
        guard.silent = prefs.getBoolean("guardSilent", true);
        guard.lost = prefs.getBoolean("guardLost", true);
        guard.low = prefs.getBoolean("guardLow", true);
        guard.minutes = prefs.getInt("guardMinutes", 5);
        guard.lowVolts = prefs.getInt("guardLowTenths", 118) / 10.0;
    }

    private int index() {
        for (int i = 0; i < CARS.length; i++) if (CARS[i].equals(car)) return i;
        return 0;
    }

    /** The usual battery for that car. Some were sold with others, so it can be changed. */
    void choose(String name) {
        car = name;
        battery(USABLE[index()]);
    }

    void battery(int kwh) {
        usable = Math.max(40, Math.min(120, kwh));
        History.usableKwh = usable;
        History.massKg = MASS[index()];
    }

    void save() {
        prefs.edit().putString("car", car).putInt("usable", usable).putString("tyre", tyre).putString("temp", temp).putString("power", power)
                .putString("torque", torque).putString("consumption", consumption).putString("distance", distance)
                .putString("layout", layout).putBoolean("awake", awake).putBoolean("sleepAsked", sleepAsked)
                .putInt("terms", terms).putBoolean("tourAsked", tourAsked)
                .putString("theme", theme).putString("beside", beside)
                .putBoolean("autoCharge", autoCharge).putBoolean("startOnBoot", startOnBoot)
                .putBoolean("upload", upload)
                .putString("uploadUrl", uploadUrl).putBoolean("needGps", needGps)
                .putInt("keepDays", keepDays).putBoolean("phones", phones)
                .putBoolean("guard", guard.on).putBoolean("guardHv", guard.hv).putBoolean("guardSilent", guard.silent)
                .putBoolean("guardLost", guard.lost).putBoolean("guardLow", guard.low)
                .putInt("guardMinutes", guard.minutes)
                .putInt("guardLowTenths", (int) Math.round(guard.lowVolts * 10)).apply();
    }
}
