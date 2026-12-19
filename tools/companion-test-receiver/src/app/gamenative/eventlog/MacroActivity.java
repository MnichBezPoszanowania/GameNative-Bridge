package app.gamenative.eventlog;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.util.Log;

/**
 * Sends one gamepad macro to GameNative's CompanionInputService and logs every reply (tag GNEventLog).
 * adb: am start -n app.gamenative.eventlog/.MacroActivity --es target app.gamenative.bridge --es json '{"id":"t1","steps":[{"tap":"A"}]}'
 *      (--ei what 3 for STATUS, 2 for CANCEL)
 */
public class MacroActivity extends Activity {
    private Messenger service;
    private final Messenger replies = new Messenger(new Handler(Looper.getMainLooper()) {
        @Override public void handleMessage(Message m) {
            Bundle b = m.getData();
            Log.i("GNEventLog", "input reply id=" + b.getString("id") + " status=" + b.getString("status")
                    + (b.getString("error") != null ? " error=" + b.getString("error") : ""));
        }
    });
    private final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName n, IBinder binder) {
            service = new Messenger(binder);
            Intent i = getIntent();
            Message m = Message.obtain(null, i.getIntExtra("what", 1));
            Bundle b = new Bundle();
            b.putString("json", i.getStringExtra("json"));
            m.setData(b);
            m.replyTo = replies;
            try { service.send(m); Log.i("GNEventLog", "input sent " + i.getStringExtra("json")); }
            catch (Exception e) { Log.w("GNEventLog", "send failed", e); }
        }
        @Override public void onServiceDisconnected(ComponentName n) { service = null; }
    };

    @Override protected void onCreate(Bundle s) {
        super.onCreate(s);
        String target = getIntent().getStringExtra("target");
        if (target == null) target = "app.gamenative.bridge";
        Intent i = new Intent().setComponent(new ComponentName(target, "app.gamenative.companion.CompanionInputService"));
        boolean ok = bindService(i, conn, Context.BIND_AUTO_CREATE);
        Log.i("GNEventLog", "bind " + target + " -> " + ok);
        moveTaskToBack(true);
    }

    @Override protected void onDestroy() {
        try { unbindService(conn); } catch (Exception ignored) {}
        super.onDestroy();
    }
}
