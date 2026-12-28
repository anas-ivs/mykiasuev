package my.kiasuev;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

/** An empty window that opens the split and holds the other half until the chosen app arrives there. */
public class HalfActivity extends Activity {
    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        new Handler(Looper.getMainLooper()).postDelayed(this::finishAndRemoveTask, 5000);
    }
}
