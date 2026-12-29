package my.kiasuev;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowManager;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Hosts the cluster and refreshes it twice a second while it is on screen. */
public final class MainActivity extends Activity {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private ClusterView view;
    private static MainActivity shown;

    /** From the window itself when there is one: Android may drop a screen that is opened from the background. */
    static void open(android.content.Context c, android.content.Intent i) {
        if (shown != null) shown.startActivity(i);
        else c.startActivity(i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    /** Main thread only. */
    static void close() {
        if (shown != null) shown.finishAndRemoveTask();
    }

    @Override
    protected void onDestroy() {
        if (shown == this) shown = null;
        super.onDestroy();
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            view.split = isInMultiWindowMode() && !Settings.load(MainActivity.this).phone();
            view.tick();
            ui.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        shown = this;
        Updater.resume(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        view = new ClusterView(this);
        getWindow().setStatusBarColor(0);
        if (getIntent().hasExtra("screen")) view.resumeAt(getIntent().getIntExtra("screen", 0));
        if (saved != null) view.screen = saved.getInt("screen");
        setContentView(view);
        extras(getIntent());
        clearOfBars();
        view.hello.begin(saved == null && !getIntent().hasExtra("screen"));
    }

    /** Once the terms are agreed to: ask for what is missing, then start reading. */
    void begin() {
        String[] ask = Allow.atStart(this);
        if (ask.length == 0) startForegroundService(new Intent(this, ObdService.class));
        else requestPermissions(ask, 1); // the service starts after the answer, whatever it is
    }

    /** From Android 15 a window always reaches under the system bars and the camera hole, so the page is moved clear of them. */
    private void clearOfBars() {
        if (Build.VERSION.SDK_INT < 35) return;
        view.setOnApplyWindowInsetsListener((q, in) -> {
            boolean clear = Settings.load(this).phone() || isInMultiWindowMode();
            android.graphics.Insets i = clear ? in.getInsets(android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout())
                    : android.graphics.Insets.NONE;
            android.view.ViewGroup.MarginLayoutParams m = (android.view.ViewGroup.MarginLayoutParams) q.getLayoutParams();
            if (m.leftMargin != i.left || m.topMargin != i.top || m.rightMargin != i.right || m.bottomMargin != i.bottom) {
                m.setMargins(i.left, i.top, i.right, i.bottom);
                q.setLayoutParams(m);
            }
            return in;
        });
    }

    /** A phone keeps its own clock, signal and battery in view. */
    void bars(boolean phone, boolean light, int col) {
        android.view.Window w = getWindow();
        boolean awake = !phone || Settings.load(this).awake;
        if (awake) w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        w.setStatusBarColor(phone ? col : 0);
        w.setNavigationBarColor(phone ? col : 0xFF000000);
        if (phone) view.setSystemUiVisibility(light ? View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0);
        else onWindowFocusChanged(true);
        view.requestApplyInsets();
    }

    /** Location, and Nearby devices on newer Android. */
    void askNeeded() {
        String[] ask = Allow.needed(this);
        if (ask.length == 0) return;
        boolean again = !asked;
        for (String q : ask) again |= shouldShowRequestPermissionRationale(q);
        if (again) {
            asked = true;
            requestPermissions(ask, 1);
        } else { // Android no longer shows the question after two refusals
            startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
        }
    }

    private boolean asked;

    /** Android's own question whether this app may keep working with the screen off. */
    void askNoSleep() {
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName())));
        } catch (ActivityNotFoundException e) {
            say("Not possible on this device", "Look for the app's battery settings in Android's own Settings.");
        }
    }

    @Override
    public void onBackPressed() {
        if (view.back()) view.tick();
        else super.onBackPressed();
    }

    /** Uses the whole screen. A swipe from the edge brings the system bars back for a moment. */
    @Override
    public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && !Settings.load(this).phone()) view.setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        extras(i);
    }

    /** Sample readings on request are for testing from a PC. Without this, any other app could show made-up readings here. */
    private boolean developer() {
        return android.provider.Settings.Global.getInt(getContentResolver(), android.provider.Settings.Global.ADB_ENABLED, 0) == 1
                || android.provider.Settings.Global.getInt(getContentResolver(), "adb_wifi_enabled", 0) == 1;
    }

    private void extras(Intent i) {
        if (i.hasExtra("demo") && developer()) view.setDemo(i.getStringExtra("demo"));
        if (i.hasExtra("beside")) {
            String app = i.getStringExtra("beside");
            i.removeExtra("beside");
            ui.postDelayed(() -> bringBeside(app), 900);
        }
        if (i.hasExtra("split")) {
            String other = i.getStringExtra("split");
            i.removeExtra("split");
            if ("off".equals(other)) openFull();
            else openBeside(other);
        }
    }

    // Android's own numbers for where a window goes.
    private static final int WHOLE = 1, SPLIT_FIRST = 3, SPLIT_SECOND = 4; // on this box: first is the right half

    private static Bundle in(int mode) {
        Bundle b = ActivityOptions.makeBasic().toBundle();
        if (b == null) b = new Bundle();
        b.putInt("android.activity.windowingMode", mode);
        return b;
    }

    /**
     * Puts another app in the half next to a right-hand driver and this one in the other half.
     * Android ignores the requested half for an app that is already running, so an empty window opens the split first.
     * The app is then asked for "beside this one", which moves it across as it is.
     */
    void openBeside(String app) {
        if (getPackageManager().getLaunchIntentForPackage(app) == null) return;
        startActivity(new Intent(this, HalfActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), in(SPLIT_FIRST));
        ui.postDelayed(() -> reopen(SPLIT_SECOND, app), 700);
    }

    private void bringBeside(String app) {
        Intent other = getPackageManager().getLaunchIntentForPackage(app);
        if (other != null) startActivity(other.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT));
    }

    /** Leaves the split and takes the whole screen again. */
    void openFull() { reopen(WHOLE, null); }

    /** A window that is already open cannot be moved reliably, so close it and open a new one on the same page. */
    private void reopen(int mode, String beside) {
        Intent me = new Intent(this, MainActivity.class).putExtra("screen", view.screen).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (beside != null) me.putExtra("beside", beside);
        finishAndRemoveTask();
        getApplicationContext().startActivity(me, in(mode));
    }

    // ---- backup file, through the system's own file picker ----

    private static final int SAVE = 2, OPEN = 3;

    void backup() {
        String day = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date());
        pick(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip")
                .putExtra(Intent.EXTRA_TITLE, "mykiasuev-backup-" + day + ".zip"), SAVE);
    }

    void restore() { pick(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*"), OPEN); }

    private void pick(Intent i, int code) {
        try {
            startActivityForResult(i.addCategory(Intent.CATEGORY_OPENABLE), code);
        } catch (ActivityNotFoundException e) {
            say("Not possible on this device", "It has no file picker.");
        }
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        final History h = History.get(this);
        new Thread(() -> {
            String title, text;
            try {
                if (code == SAVE) {
                    try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) { h.backup(out); }
                    title = "Backup saved";
                    text = "It holds the graph data only: no location, upload address or phones.";
                } else {
                    int n;
                    try (InputStream in = getContentResolver().openInputStream(uri)) { n = h.restore(in); }
                    int days = Settings.load(this).keepDays, old = h.olderThan(days);
                    h.keep(days);
                    title = "Backup loaded";
                    text = n == 0 ? "Everything in it was already here." : n - old + " records added."
                            + (old > 0 ? " " + old + " were older than " + days + " days and left out." : "");
                }
            } catch (IOException | RuntimeException e) {
                title = code == SAVE ? "Backup not saved" : "Backup not loaded";
                text = String.valueOf(e.getMessage());
            }
            final String a = title, b = text;
            ObdService.log(a + ": " + b);
            ui.post(() -> { if (!isFinishing()) say(a, b); });
        }, "backup").start();
    }

    private void say(String title, String text) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(text).setPositiveButton("OK", null).show();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("screen", view.screen);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        startForegroundService(new Intent(this, ObdService.class));
    }

    @Override
    protected void onResume() {
        super.onResume();
        Updater.returned();
        ui.post(tick);
    }

    @Override
    protected void onPause() {
        ui.removeCallbacks(tick);
        super.onPause();
    }
}
