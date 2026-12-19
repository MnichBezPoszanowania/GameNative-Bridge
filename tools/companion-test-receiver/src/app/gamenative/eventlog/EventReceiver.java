package app.gamenative.eventlog;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;
import java.io.File;
import java.io.FileWriter;

/** Test receiver for GameNative companion events: logs to logcat (tag GNEventLog) and files/events.jsonl. */
public class EventReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String json = intent.getStringExtra("json");
        Log.i("GNEventLog", "received " + json);
        try {
            File f = new File(context.getExternalFilesDir(null), "events.jsonl");
            FileWriter w = new FileWriter(f, true);
            w.write(json + "\n");
            w.close();
        } catch (Exception e) {
            Log.w("GNEventLog", "write failed", e);
        }
    }
}
