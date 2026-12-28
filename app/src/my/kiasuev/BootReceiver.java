package my.kiasuev;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Starts reading the car, and opens the cluster, when the box powers on. */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(i.getAction()) || !Settings.load(c).startOnBoot) return;
        if (Welcome.agreed(Settings.load(c))) c.startForegroundService(new Intent(c, ObdService.class));
        try {
            c.startActivity(new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) {
            ObdService.log("could not open the screen at boot: " + e.getMessage());
        }
    }
}
