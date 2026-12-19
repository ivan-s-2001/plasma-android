package app.plasmatv.proto.flutter;

import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import androidx.annotation.NonNull;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import io.flutter.embedding.android.FlutterActivity;
import io.flutter.embedding.android.RenderMode;
import io.flutter.embedding.android.TransparencyMode;
import io.flutter.embedding.engine.FlutterEngine;
import io.flutter.plugin.common.MethodCall;
import io.flutter.plugin.common.MethodChannel;

public final class MainActivity extends FlutterActivity {
    private static final String TAG = "UIPROTO";
    private static final String CHANNEL = "app.plasmatv.proto.flutter/host";

    private SurfaceView videoSurface;
    private ExoPlayer player;
    private MethodChannel channel;

    @NonNull
    @Override
    public RenderMode getRenderMode() {
        return RenderMode.surface;
    }

    @NonNull
    @Override
    public TransparencyMode getTransparencyMode() {
        return TransparencyMode.transparent;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        FrameLayout content = findViewById(android.R.id.content);
        videoSurface = new SurfaceView(this);
        videoSurface.setFocusable(false);
        videoSurface.setVisibility(View.GONE);
        // Flutter's transparent FlutterSurfaceView is above the window.
        // The player surface remains behind the window and below the Flutter view.
        content.addView(videoSurface, 0, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    @Override
    public void configureFlutterEngine(@NonNull FlutterEngine engine) {
        super.configureFlutterEngine(engine);
        channel = new MethodChannel(engine.getDartExecutor().getBinaryMessenger(), CHANNEL);
        channel.setMethodCallHandler(this::handle);
    }

    private void handle(MethodCall call, MethodChannel.Result result) {
        switch (call.method) {
            case "baseUrl" -> result.success(getIntent().getStringExtra("baseUrl"));
            case "mark" -> {
                Log.i(TAG, (String) call.arguments);
                result.success(null);
            }
            case "play" -> {
                try {
                    play(Uri.parse(call.arguments()));
                    result.success(null);
                } catch (RuntimeException e) {
                    stop();
                    result.error("playback", e.getClass().getSimpleName(), null);
                }
            }
            case "pause" -> {
                if (player != null) player.pause();
                result.success(null);
            }
            case "seekBy" -> {
                if (player != null) {
                    long offset = ((Number) call.arguments).longValue();
                    long end = player.getDuration();
                    long target = Math.max(0, player.getCurrentPosition() + offset);
                    player.seekTo(end == C.TIME_UNSET ? target : Math.min(end, target));
                }
                result.success(null);
            }
            case "stop" -> {
                stop();
                result.success(null);
            }
            case "position" -> result.success(player == null ? 0L : player.getCurrentPosition());
            case "duration" -> {
                long duration = player == null ? C.TIME_UNSET : player.getDuration();
                result.success(duration == C.TIME_UNSET ? 0L : duration);
            }
            default -> result.notImplemented();
        }
    }

    private void play(Uri video) {
        if (player == null) {
            player = new ExoPlayer.Builder(this).build();
            player.setVideoSurfaceView(videoSurface);
            player.addListener(new Player.Listener() {
                @Override
                public void onRenderedFirstFrame() {
                    channel.invokeMethod("firstFrame", null);
                }

                @Override
                public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) {
                    channel.invokeMethod("playbackState", playWhenReady);
                }

                @Override
                public void onPlaybackStateChanged(int state) {
                    if (state == Player.STATE_ENDED) {
                        channel.invokeMethod("playbackState", false);
                    }
                }

                @Override
                public void onPlayerError(@NonNull PlaybackException error) {
                    Log.e(TAG, "Media3 " + error.getErrorCodeName(), error);
                    channel.invokeMethod("playbackError", error.getErrorCodeName());
                }
            });
            videoSurface.setVisibility(View.VISIBLE);
            player.setMediaItem(MediaItem.fromUri(video));
            player.prepare();
        }
        if (player.getPlaybackState() == Player.STATE_ENDED) {
            player.seekToDefaultPosition();
            channel.invokeMethod("playbackState", true);
        }
        player.play();
    }

    private void stop() {
        if (player != null) {
            player.clearVideoSurfaceView(videoSurface);
            player.release();
            player = null;
        }
        if (videoSurface != null) videoSurface.setVisibility(View.GONE);
    }

    @Override
    protected void onStop() {
        if (player != null) player.pause();
        super.onStop();
    }

    @Override
    public void cleanUpFlutterEngine(@NonNull FlutterEngine engine) {
        stop();
        channel.setMethodCallHandler(null);
        super.cleanUpFlutterEngine(engine);
    }
}
