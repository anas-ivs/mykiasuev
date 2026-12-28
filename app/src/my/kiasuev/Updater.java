package my.kiasuev;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.SystemClock;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * Fetches a new version of this app from its page on GitHub, only when the owner asks for it.
 * Android shows its own install question, and refuses a file that is not signed with the same key as this app.
 */
final class Updater {
    static final int IDLE = 0, CHECKING = 1, CURRENT = 2, READY = 3, LOADING = 4, INSTALLING = 5, FAILED = 6;
    static volatile int state = IDLE;
    static volatile String error = "", name = "", notes = "";
    static volatile int percent;

    private static volatile int code;
    private static volatile long size;
    private static volatile String hash = "", from = "";

    private static final long LARGEST = 60_000_000;

    /** The newest public release. GitHub passes this on to the files of that release. */
    static final String SOURCE = "https://github.com/anas-ivs/mykiasuev/releases/latest/download";
    private static final String RELEASE = "https://github.com/anas-ivs/mykiasuev/releases/download/v";
    /** Replaced only by the test on a PC. */
    static String source = SOURCE;

    /** The install Android was last given, and when. Word about an older one is ignored. */
    private static volatile int session = -1;
    private static volatile long handed;

    /** Android's question can be dismissed, or never appear, without any word back. The owner can then ask again. */
    static boolean waiting() { return state == INSTALLING && handed > 0 && SystemClock.elapsedRealtime() - handed > 4000; }

    static void again(Activity a) {
        if (!waiting()) return;
        session = -1;
        PackageInstaller in = a.getPackageManager().getPackageInstaller();
        for (PackageInstaller.SessionInfo i : in.getMySessions()) {
            try {
                in.abandonSession(i.getSessionId());
            } catch (RuntimeException gone) { /* already finished */ }
        }
        state = READY;
        install(a);
    }

    static boolean busy() { return state == CHECKING || state == LOADING || state == INSTALLING; }

    static String installed(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    static void check(Context context) {
        final Context c = context.getApplicationContext();
        final String base = source;
        if (busy()) return;
        state = CHECKING;
        run(c, () -> {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            read(base + "/version.json", 20_000, out, false);
            int newCode;
            try {
                JSONObject j = new JSONObject(out.toString("UTF-8"));
                newCode = j.getInt("code");
                name = j.getString("name");
                notes = j.optString("notes");
                size = j.getLong("size");
                hash = j.getString("sha256");
            } catch (org.json.JSONException e) {
                throw new IOException("GitHub did not give a readable answer. Try again later");
            }
            if (size <= 0 || size > LARGEST) throw new IOException("The update has a wrong size");
            code = newCode;
            if (!name.matches("[0-9A-Za-z.-]{1,20}")) throw new IOException("GitHub did not give a readable answer. Try again later");
            // The file of this very release: "latest" can move on between Check and Update.
            from = base.equals(SOURCE) ? RELEASE + name : base;
            state = newCode > current(c) ? READY : CURRENT;
        });
    }

    static void install(Activity a) {
        if (state != READY) return;
        if (!a.getPackageManager().canRequestPackageInstalls()) {
            a.startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + a.getPackageName())));
            return;
        }
        final Context c = a.getApplicationContext();
        percent = 0;
        state = LOADING;
        run(c, () -> {
            File f = new File(c.getCacheDir(), "update.apk");
            try {
                try (OutputStream out = new FileOutputStream(f)) { read(from + "/mykiasuev.apk", size, out, true); }
                if (f.length() != size || !hash.equalsIgnoreCase(sha256(f))) throw new IOException("The download was not complete. Check again");
                PackageInfo p = c.getPackageManager().getPackageArchiveInfo(f.getPath(), 0);
                if (p == null || !c.getPackageName().equals(p.packageName) || p.versionCode != code) throw new IOException("That file is not this app");
                handed = 0;
                state = INSTALLING;
                hand(c, f);
                handed = SystemClock.elapsedRealtime();
            } finally {
                f.delete();
            }
        });
    }

    /** Copies the file into Android's installer, which then asks the owner. */
    private static void hand(Context c, File f) throws IOException {
        PackageInstaller in = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams q = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        q.setAppPackageName(c.getPackageName());
        int id = in.createSession(q);
        session = id;
        try (PackageInstaller.Session s = in.openSession(id)) {
            try (InputStream i = new FileInputStream(f); OutputStream o = s.openWrite("app", 0, f.length())) {
                byte[] b = new byte[65536];
                for (int n; (n = i.read(b)) > 0; ) o.write(b, 0, n);
                s.fsync(o);
            }
            s.commit(PendingIntent.getBroadcast(c, id, new Intent(c, Result.class), PendingIntent.FLAG_UPDATE_CURRENT
                    | (android.os.Build.VERSION.SDK_INT >= 31 ? 0x02000000 : 0)).getIntentSender());
        }
    }

    private static int current(Context c) throws IOException {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode;
        } catch (PackageManager.NameNotFoundException e) {
            throw new IOException(e);
        }
    }

    private interface Job { void run() throws IOException; }

    private static void run(Context c, Job job) {
        new Thread(() -> {
            try {
                job.run();
            } catch (IOException | RuntimeException e) {
                boolean net = e instanceof java.net.SocketException || e instanceof javax.net.ssl.SSLException || e instanceof java.net.SocketTimeoutException
                        || e instanceof java.net.UnknownHostException;
                error = net ? "GitHub did not answer. Is there internet?" : String.valueOf(e.getMessage());
                ObdService.log("update: " + e);
                state = FAILED;
            }
        }, "updater").start();
    }

    private static void read(String url, long most, OutputStream out, boolean show) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        try {
            h.setConnectTimeout(8000);
            h.setReadTimeout(20000);
            h.setUseCaches(false);
            int answer = h.getResponseCode();
            if (answer == 404) throw new IOException("No public release found yet");
            if (answer != 200) throw new IOException("GitHub answered with error " + answer);
            try (InputStream in = h.getInputStream()) {
                byte[] b = new byte[32768];
                long got = 0;
                for (int n; (n = in.read(b)) > 0; ) {
                    got += n;
                    if (got > most) throw new IOException("The answer was larger than expected");
                    out.write(b, 0, n);
                    if (show) percent = (int) (got * 100 / most);
                }
            }
        } finally {
            h.disconnect();
        }
    }

    private static String sha256(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            byte[] b = new byte[65536];
            for (int n; (n = in.read(b)) > 0; ) d.update(b, 0, n);
            StringBuilder s = new StringBuilder();
            for (byte x : d.digest()) s.append(String.format(Locale.ROOT, "%02x", x & 0xff));
            return s.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    /** Hears from Android's installer, and opens the app again once it has been replaced. */
    public static final class Result extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent i) {
            if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(i.getAction())) {
                try {
                    c.startActivity(new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (RuntimeException e) {
                    ObdService.log("could not open the screen after the update: " + e.getMessage());
                }
                return;
            }
            int s = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != session) return;
            ObdService.log("update: Android answered " + s);
            if (s == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent ask = i.getParcelableExtra(Intent.EXTRA_INTENT);
                if (ask != null) MainActivity.open(c, ask);
            } else if (s == PackageInstaller.STATUS_FAILURE_ABORTED) {
                state = READY;
            } else if (s != PackageInstaller.STATUS_SUCCESS) {
                error = s == PackageInstaller.STATUS_FAILURE_CONFLICT || s == PackageInstaller.STATUS_FAILURE_INVALID
                        ? "Android refused it: not signed by the same maker" : "Android could not install it";
                ObdService.log("update: " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
                state = FAILED;
            }
        }
    }
}
