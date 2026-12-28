package io.github.garnajee.dashcamconnector;

import android.app.Activity;
import android.graphics.Color;
import android.net.Network;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.OptIn;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.rtsp.RtspMediaSource;
import androidx.media3.ui.PlayerView;

@OptIn(markerClass = UnstableApi.class)
public final class LiveActivity extends Activity {
    static final String EXTRA_URL = "camera_url";
    static final String EXTRA_LANGUAGE = "language";
    static final String EXTRA_NETWORK = "camera_network";

    private Strings strings;
    private Uri source;
    private Network network;
    private PlayerView surface;
    private ExoPlayer player;
    private TextView status;
    private Button toggle;
    private Button retry;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        strings = new Strings(this, getIntent().getStringExtra(EXTRA_LANGUAGE));
        String url = getIntent().getStringExtra(EXTRA_URL);
        if (url != null) source = Uri.parse(url);
        network = playbackNetwork();
        getWindow().getDecorView().setSystemUiVisibility(0);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xff101c31);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            } else {
                view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        root.addView(text("live_title", 20), new LinearLayout.LayoutParams(-1, -2));
        FrameLayout screen = new FrameLayout(this);
        screen.setBackgroundColor(Color.BLACK);
        surface = new PlayerView(this);
        surface.setUseController(false);
        screen.addView(surface, new FrameLayout.LayoutParams(-1, -1));
        status = text("live_connecting", 15);
        status.setGravity(Gravity.CENTER);
        status.setBackgroundColor(0xac101c31);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        screen.addView(status, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        root.addView(screen, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout buttons = new LinearLayout(this);
        buttons.setPadding(12, 4, 12, 4);
        toggle = button("live_pause", () -> {
            if (player == null) return;
            if (player.getPlayWhenReady()) player.pause();
            else player.play();
        });
        retry = button("live_retry", this::startPlayback);
        Button close = button("live_close", this::finish);
        buttons.addView(toggle, new LinearLayout.LayoutParams(0, -2, 1));
        buttons.addView(retry, new LinearLayout.LayoutParams(0, -2, 1));
        buttons.addView(close, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(buttons);
        setContentView(root);
        root.requestApplyInsets();
    }

    @SuppressWarnings("deprecation")
    private Network playbackNetwork() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return getIntent().getParcelableExtra(EXTRA_NETWORK, Network.class);
        }
        return getIntent().getParcelableExtra(EXTRA_NETWORK);
    }

    @Override protected void onStart() {
        super.onStart();
        startPlayback();
    }

    @Override protected void onStop() {
        release();
        super.onStop();
    }

    private void startPlayback() {
        release();
        if (source == null || !"rtsp".equalsIgnoreCase(source.getScheme()) || network == null) {
            error();
            return;
        }
        status.setText(strings.text("live_connecting"));
        status.setVisibility(View.VISIBLE);
        toggle.setEnabled(true);
        toggle.setText(strings.text("live_pause"));
        retry.setVisibility(View.GONE);
        player = new ExoPlayer.Builder(this).build();
        surface.setPlayer(player);
        player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY) status.setVisibility(View.GONE);
                else if (state == Player.STATE_BUFFERING) status.setVisibility(View.VISIBLE);
                else if (state == Player.STATE_ENDED) error();
            }
            @Override public void onPlayWhenReadyChanged(boolean playing, int reason) {
                toggle.setText(strings.text(playing ? "live_pause" : "live_play"));
            }
            @Override public void onPlayerError(PlaybackException exception) {
                error();
            }
        });
        RtspMediaSource media = new RtspMediaSource.Factory().setSocketFactory(network.getSocketFactory())
                .setForceUseRtpTcp(true).setTimeoutMs(8000).createMediaSource(MediaItem.fromUri(source));
        player.setMediaSource(media);
        player.prepare();
        player.play();
    }

    private void error() {
        toggle.setEnabled(false);
        retry.setVisibility(View.VISIBLE);
        status.setText(strings.text("live_error"));
        status.setVisibility(View.VISIBLE);
    }

    private void release() {
        if (player == null) return;
        surface.setPlayer(null);
        player.release();
        player = null;
    }

    private TextView text(String key, int size) {
        TextView view = new TextView(this);
        view.setText(strings.text(key));
        view.setTextColor(Color.WHITE);
        view.setTextSize(size);
        int padding = Math.round(14 * getResources().getDisplayMetrics().density);
        view.setPadding(padding, padding, padding, padding);
        return view;
    }

    private Button button(String key, Runnable action) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(strings.text(key));
        button.setOnClickListener(view -> action.run());
        return button;
    }
}
