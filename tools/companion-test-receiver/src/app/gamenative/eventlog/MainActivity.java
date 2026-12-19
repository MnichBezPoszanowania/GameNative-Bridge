package app.gamenative.eventlog;

import android.app.Activity;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.widget.ScrollView;
import android.widget.TextView;

/** Shows GameNative's /state and the buffered events from the ContentProvider (both builds). */
public class MainActivity extends Activity {
    @Override
    protected void onResume() {
        super.onResume();
        StringBuilder sb = new StringBuilder();
        for (String auth : new String[]{"app.gamenative.bridge.companion", "app.gamenative.companion"}) {
            sb.append("== ").append(auth).append('\n');
            for (String path : new String[]{"state", "events?after=0"}) {
                try (Cursor c = getContentResolver().query(Uri.parse("content://" + auth + "/" + path), null, null, null, null)) {
                    if (c == null) { sb.append(path).append(": no provider\n"); continue; }
                    while (c.moveToNext()) sb.append(c.getLong(0)).append(' ').append(c.getString(1)).append('\n');
                } catch (Exception e) {
                    sb.append(path).append(": ").append(e).append('\n');
                }
            }
        }
        Log.i("GNEventLog", sb.toString());
        TextView tv = new TextView(this);
        tv.setTextIsSelectable(true);
        tv.setText(sb);
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        setContentView(sv);
    }
}
