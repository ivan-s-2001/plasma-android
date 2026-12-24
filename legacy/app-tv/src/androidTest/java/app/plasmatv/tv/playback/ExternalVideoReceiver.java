package app.plasmatv.tv.playback;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Bundle;
import android.widget.TextView;

/** Runs in the test APK's own process, which has only the framework classes. */
public class ExternalVideoReceiver extends Activity {
    private PendingIntent callback;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent intent = getIntent();
        TextView marker = new TextView(this);
        String url = intent.getDataString();
        if (!Intent.ACTION_VIEW.equals(intent.getAction()) || !"video/x-matroska".equals(intent.getType()) || url == null) {
            marker.setText("Unexpected video intent");
        } else if (url.endsWith("/plus.mkv")) {
            Bundle playlist = intent.getBundleExtra("playlist");
            Bundle item = (Bundle) playlist.getParcelableArray("items")[0];
            callback = playlist.getParcelable("result_callback");
            marker.setText("Just+ start " + item.getLong("position_ms", -1));
        } else if (url.endsWith("/vlc.mkv")) {
            marker.setText("VLC start " + intent.getLongExtra("position", -1));
            setResult(RESULT_OK, new Intent("org.videolan.vlc.player.result")
                    .putExtra("extra_uri", url)
                    .putExtra("extra_position", 120000L)
                    .putExtra("extra_duration", 600000L));
        } else if (intent.hasExtra("startfrom")) {
            int start = intent.getIntExtra("startfrom", -1);
            marker.setText("Resume at " + start);
            if (start == 115000) {
                setResult(RESULT_FIRST_USER);
            } else {
                setResult(RESULT_CANCELED, new Intent("net.gtvbox.videoplayer.result")
                        .putExtra("position", 120000)
                        .putExtra("duration", 600000));
            }
        } else {
            marker.setText("MKV received");
        }
        setContentView(marker);
    }

    @Override
    public void finish() {
        if (callback != null) {
            try {
                callback.send(this, 0, new Intent().putExtra("uri", getIntent().getDataString())
                        .putExtra("index", 0)
                        .putExtra("position_ms", 120000L)
                        .putExtra("duration_ms", 600000L)
                        .putExtra("end_by", "user"));
            } catch (PendingIntent.CanceledException error) {
                throw new AssertionError(error);
            }
        }
        super.finish();
    }
}
