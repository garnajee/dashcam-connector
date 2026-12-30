package io.github.garnajee.dashcamconnector;

import android.app.Activity;
import android.graphics.Color;
import android.net.Network;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.OptIn;
import androidx.media3.common.MediaItem;
import androidx.media3.common.ParserException;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.FileDataSource;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.SeekParameters;
import androidx.media3.exoplayer.rtsp.RtspMediaSource;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;
import androidx.media3.ui.PlayerView;

import java.io.EOFException;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import okhttp3.OkHttpClient;

@OptIn(markerClass = UnstableApi.class)
public final class LiveActivity extends Activity {
    static final String EXTRA_URL = "camera_url";
    static final String EXTRA_LANGUAGE = "language";
    static final String EXTRA_NETWORK = "camera_network";
    static final String EXTRA_RECORDING = "recording";
    static final String EXTRA_TITLE = "recording_title";
    static final String EXTRA_TIMEOUT = "network_timeout";
    static final String EXTRA_VD1_CONTROL_HOST = "vd1_control_host";
    static final String EXTRA_VD1_HEARTBEAT_SENT_AT = "vd1_heartbeat_sent_at";
    static final String EXTRA_SD_PLAYBACK = "sd_playback";
    private static final long HEARTBEAT_INTERVAL_MS = 10_000;
    private static final Pattern RTSP_STATUS = Pattern.compile(
            "(ANNOUNCE|DESCRIBE|GET_PARAMETER|OPTIONS|PAUSE|PLAY|PLAY_NOTIFY|RECORD|REDIRECT|SETUP|SET_PARAMETER|TEARDOWN) ([0-9]{3})");

    private Strings strings;
    private Uri source;
    private Network network;
    private PlayerView surface;
    private ExoPlayer player;
    private TextView status;
    private Button toggle;
    private Button retry;
    private SeekBar seek;
    private TextView durationLabel;
    private OkHttpClient http;
    private boolean recording;
    private boolean local;
    private String controlHost;
    private boolean sdPlayback;
    private ScheduledExecutorService cameraWorker;
    private ScheduledFuture<?> heartbeat;
    private AtomicBoolean heartbeatCancellation;
    private AtomicBoolean liveRefresh;
    private volatile long heartbeatSentAt;
    private DashcamClient sdClient;
    private AtomicBoolean sdRequest;
    private boolean scrubbing;
    private boolean wasPlaying = true;
    private long position;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable clock = new Runnable() {
        @Override public void run() {
            if (player == null || !recording) return;
            updateSeek();
            ui.postDelayed(this, 250);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        DiagnosticsLog.initialize(this);
        strings = new Strings(this, getIntent().getStringExtra(EXTRA_LANGUAGE));
        recording = getIntent().getBooleanExtra(EXTRA_RECORDING, false);
        controlHost = getIntent().getStringExtra(EXTRA_VD1_CONTROL_HOST);
        sdPlayback = controlHost != null && getIntent().getBooleanExtra(EXTRA_SD_PLAYBACK, false);
        heartbeatSentAt = getIntent().getLongExtra(EXTRA_VD1_HEARTBEAT_SENT_AT, 0);
        if (controlHost != null) cameraWorker = Executors.newSingleThreadScheduledExecutor();
        String url = getIntent().getStringExtra(EXTRA_URL);
        if (state != null) {
            position = state.getLong("position");
            wasPlaying = state.getBoolean("playing", true);
            heartbeatSentAt = state.getLong(EXTRA_VD1_HEARTBEAT_SENT_AT, heartbeatSentAt);
            if (!recording) url = state.getString(EXTRA_URL, url);
        }
        if (url != null) source = Uri.parse(url);
        local = recording && source != null && "file".equals(source.getScheme());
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
        TextView heading = text(recording ? "recording_player_title" : "live_title", 20);
        String title = getIntent().getStringExtra(EXTRA_TITLE);
        if (recording && title != null) heading.setText(title);
        heading.setMaxLines(2);
        heading.setAccessibilityHeading(true);
        root.addView(heading, new LinearLayout.LayoutParams(-1, -2));
        FrameLayout screen = new FrameLayout(this);
        screen.setBackgroundColor(Color.BLACK);
        surface = new PlayerView(this);
        surface.setUseController(false);
        screen.addView(surface, new FrameLayout.LayoutParams(-1, -1));
        status = text(recording ? "recording_connecting" : "live_connecting", 15);
        status.setGravity(Gravity.CENTER);
        status.setBackgroundColor(0xac101c31);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        screen.addView(status, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        root.addView(screen, new LinearLayout.LayoutParams(-1, 0, 1));
        if (recording) addTimeline(root);
        LinearLayout buttons = new LinearLayout(this);
        buttons.setPadding(12, 4, 12, 4);
        toggle = button("live_pause", () -> {
            if (player == null) return;
            if (player.getPlayWhenReady()) {
                player.pause();
            } else {
                if (player.getPlaybackState() == Player.STATE_ENDED) player.seekTo(0);
                player.play();
            }
        });
        retry = button("live_retry", this::retryPlayback);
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
        preparePlayback();
        startHeartbeat();
    }

    private void startHeartbeat() {
        Network selected = network;
        if (cameraWorker == null || selected == null || heartbeat != null) return;
        AtomicBoolean request = new AtomicBoolean();
        heartbeatCancellation = request;
        heartbeat = cameraWorker.scheduleAtFixedRate(() -> {
            if (request.get() || (sdPlayback && sdClient == null)) return;
            try {
                sendHeartbeat(cameraClient(selected, request));
            } catch (IOException | SecurityException exception) {
                if (!request.get()) {
                    DiagnosticsLog.record("camera_mode", "command=3016 result=" + DashcamClient.failureCode(exception));
                }
            }
        }, heartbeatDelay(SystemClock.elapsedRealtime(), heartbeatSentAt), HEARTBEAT_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    private static long heartbeatDelay(long now, long sentAt) {
        if (sentAt <= 0 || sentAt > now) return 0;
        return Math.max(0, HEARTBEAT_INTERVAL_MS - (now - sentAt));
    }

    private void sendHeartbeat(DashcamClient client) throws IOException {
        heartbeatSentAt = SystemClock.elapsedRealtime();
        client.sendVd1Heartbeat();
    }

    private void stopHeartbeat() {
        if (heartbeatCancellation != null) {
            heartbeatCancellation.set(true);
            heartbeatCancellation = null;
        }
        if (heartbeat != null) {
            heartbeat.cancel(false);
            heartbeat = null;
        }
    }

    @Override protected void onStop() {
        if (liveRefresh != null) {
            liveRefresh.set(true);
            liveRefresh = null;
        }
        stopHeartbeat();
        rememberPosition();
        release();
        if (sdPlayback) {
            if (sdRequest != null) sdRequest.set(true);
            cameraWorker.execute(this::restoreCameraMode);
        }
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (cameraWorker != null) cameraWorker.shutdown();
        super.onDestroy();
    }

    private void retryPlayback() {
        if (!recording && controlHost != null) {
            refreshVd1Live();
            return;
        }
        if (!local && controlHost == null) network = CameraWifi.get(this).network();
        preparePlayback();
    }

    private void refreshVd1Live() {
        Network selected = network;
        if (selected == null) {
            error();
            return;
        }
        stopHeartbeat();
        release();
        AtomicBoolean request = new AtomicBoolean();
        liveRefresh = request;
        toggle.setEnabled(false);
        retry.setVisibility(View.GONE);
        status.setVisibility(View.VISIBLE);
        status.setText(strings.text("live_connecting"));
        cameraWorker.execute(() -> {
            if (request.get()) return;
            DiagnosticsLog.record("playback", "mode=rtsp phase=refresh");
            try {
                DashcamClient client = cameraClient(selected, request);
                sendHeartbeat(client);
                URI refreshed = client.streamUrl(null);
                runOnUiThread(() -> finishLiveRefresh(request, refreshed, "resolved"));
            } catch (IOException | SecurityException exception) {
                String result = DashcamClient.failureCode(exception);
                runOnUiThread(() -> finishLiveRefresh(request, null, result));
            }
        });
    }

    private void finishLiveRefresh(AtomicBoolean request, URI refreshed, String result) {
        if (request.get() || liveRefresh != request || isFinishing() || isDestroyed()) return;
        liveRefresh = null;
        DiagnosticsLog.record("playback", "mode=rtsp phase=refresh result=" + result);
        startHeartbeat();
        if (refreshed == null) {
            error();
            return;
        }
        source = Uri.parse(refreshed.toASCIIString());
        wasPlaying = true;
        startPlayback();
    }

    private void preparePlayback() {
        if (!sdPlayback) {
            startPlayback();
            return;
        }
        Network selected = network;
        if (selected == null) {
            error();
            return;
        }
        if (sdRequest != null) sdRequest.set(true);
        AtomicBoolean request = new AtomicBoolean();
        sdRequest = request;
        retry.setVisibility(View.GONE);
        status.setVisibility(View.VISIBLE);
        status.setText(strings.text("sd_playback_mode"));
        cameraWorker.execute(() -> {
            String failure = null;
            if (!request.get() && sdClient == null) {
                try {
                    sdClient = cameraClient(selected, request);
                    sdClient.beginVd1PlaybackMode();
                } catch (IOException | SecurityException exception) {
                    failure = DashcamClient.failureCode(exception);
                    restoreCameraMode();
                }
            }
            String result = failure;
            runOnUiThread(() -> {
                if (request.get() || isDestroyed()) return;
                if (result == null) startPlayback();
                else {
                    error();
                    status.setText(strings.text(result.equals("camera_status") ? result : "recording_error"));
                }
            });
        });
    }

    private DashcamClient cameraClient(Network selected, AtomicBoolean request) throws DashcamClient.CameraException {
        return new DashcamClient(DashcamClient.Profile.VD1_PRO_4K, controlHost, playbackTimeout(),
                url -> (HttpURLConnection) selected.openConnection(url, Proxy.NO_PROXY),
                request::get, DiagnosticsLog::record);
    }

    private void restoreCameraMode() {
        if (sdClient == null) return;
        try {
            sdClient.endVd1PlaybackMode();
        } catch (IOException | SecurityException exception) {
            runOnUiThread(() -> Toast.makeText(getApplicationContext(),
                    strings.text("camera_mode_restore_failed"), Toast.LENGTH_LONG).show());
        } finally {
            sdClient = null;
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        rememberPosition();
        state.putLong("position", position);
        state.putBoolean("playing", wasPlaying);
        state.putLong(EXTRA_VD1_HEARTBEAT_SENT_AT, heartbeatSentAt);
        if (!recording && source != null) state.putString(EXTRA_URL, source.toString());
        super.onSaveInstanceState(state);
    }

    private void rememberPosition() {
        if (recording && player != null && player.getPlayerError() == null) {
            position = player.getCurrentPosition();
            wasPlaying = player.getPlayWhenReady();
        }
    }

    private void startPlayback() {
        release();
        long start = SystemClock.elapsedRealtime();
        String mode = local ? "local" : recording ? "http" : "rtsp";
        DiagnosticsLog.record("playback", "mode=" + mode + " phase=start networkPresent=" + (network != null));
        String scheme = recording ? "http" : "rtsp";
        if (source == null || (!local && (!scheme.equalsIgnoreCase(source.getScheme()) || network == null))) {
            DiagnosticsLog.record("playback", "mode=" + mode + " result=invalid_source_or_network");
            error();
            return;
        }
        status.setText(strings.text(recording ? "recording_connecting" : "live_connecting"));
        status.setVisibility(View.VISIBLE);
        toggle.setEnabled(true);
        toggle.setText(strings.text(wasPlaying ? "live_pause" : "live_play"));
        retry.setVisibility(View.GONE);
        DefaultLoadControl buffers = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(recording ? 3000 : 1000, recording ? 12000 : 4000, 250, 750)
                .setTargetBufferBytes((recording ? 24 : 16) * 1024 * 1024)
                .build();
        ExoPlayer playback = new ExoPlayer.Builder(this).setLoadControl(buffers).setUsePlatformDiagnostics(false).build();
        player = playback;
        surface.setPlayer(playback);
        playback.addListener(new Player.Listener() {
            private boolean renderedFrame;

            @Override public void onPlaybackStateChanged(int state) {
                if (player != playback) return;
                DiagnosticsLog.record("playback", "mode=" + mode + " state=" + state
                        + " elapsedMs=" + (SystemClock.elapsedRealtime() - start));
                if (state == Player.STATE_READY) status.setVisibility(View.GONE);
                else if (state == Player.STATE_BUFFERING) {
                    status.setText(strings.text(recording ? "recording_connecting" : "live_connecting"));
                    status.setVisibility(View.VISIBLE);
                } else if (state == Player.STATE_ENDED) {
                    if (recording) {
                        playback.pause();
                    } else {
                        if (!renderedFrame) {
                            DiagnosticsLog.record("playback", "mode=rtsp reason=ended_without_frame elapsedMs="
                                    + (SystemClock.elapsedRealtime() - start));
                        }
                        error();
                    }
                }
            }
            @Override public void onPlayWhenReadyChanged(boolean playing, int reason) {
                if (player != playback) return;
                toggle.setText(strings.text(playing ? "live_pause" : "live_play"));
            }
            @Override public void onPlayerError(PlaybackException exception) {
                if (player != playback) return;
                DiagnosticsLog.record("playback", "mode=" + mode + " code=" + exception.getErrorCodeName()
                        + " causes=" + DashcamClient.causeTypes(exception)
                        + " elapsedMs=" + (SystemClock.elapsedRealtime() - start)
                        + (recording ? "" : rtspFailureDetails(exception)));
                if (recording) position = playback.getCurrentPosition();
                error();
                if (sdPlayback) cameraWorker.execute(LiveActivity.this::restoreCameraMode);
            }
            @Override public void onRenderedFirstFrame() {
                if (player != playback) return;
                renderedFrame = true;
                DiagnosticsLog.record("playback", "mode=" + mode + " phase=first_frame elapsedMs="
                        + (SystemClock.elapsedRealtime() - start));
            }
        });
        MediaItem item = MediaItem.fromUri(source);
        MediaSource media;
        if (local) {
            media = new ProgressiveMediaSource.Factory(FileDataSource::new).createMediaSource(item);
            playback.setSeekParameters(SeekParameters.CLOSEST_SYNC);
        } else if (recording) {
            int timeout = playbackTimeout();
            http = new OkHttpClient.Builder()
                    .proxy(Proxy.NO_PROXY)
                    .socketFactory(network.getSocketFactory())
                    .dns(host -> Arrays.asList(network.getAllByName(host)))
                    .connectTimeout(timeout, TimeUnit.MILLISECONDS)
                    .readTimeout(timeout, TimeUnit.MILLISECONDS)
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .addInterceptor(chain -> {
                        long requestStart = SystemClock.elapsedRealtime();
                        boolean range = chain.request().header("Range") != null;
                        var response = chain.proceed(chain.request());
                        DiagnosticsLog.record("media_http", "status=" + response.code() + " range=" + range
                                + " elapsedMs=" + (SystemClock.elapsedRealtime() - requestStart));
                        return response;
                    })
                    .build();
            media = new ProgressiveMediaSource.Factory(new OkHttpDataSource.Factory(http))
                    .setLoadErrorHandlingPolicy(new DefaultLoadErrorHandlingPolicy(2)).createMediaSource(item);
            playback.setSeekParameters(SeekParameters.CLOSEST_SYNC);
        } else {
            media = new RtspMediaSource.Factory().setSocketFactory(network.getSocketFactory())
                    .setForceUseRtpTcp(true).setTimeoutMs(8000).createMediaSource(item);
        }
        playback.setMediaSource(media, recording ? position : 0);
        playback.prepare();
        playback.setPlayWhenReady(wasPlaying);
        if (recording) ui.post(clock);
    }

    private static String rtspFailureDetails(Throwable failure) {
        String reason = "rtsp_error";
        for (int depth = 0; failure != null && depth < 8; depth++, failure = failure.getCause()) {
            if (failure instanceof RtspMediaSource.RtspPlaybackException) {
                String message = failure.getMessage();
                if ("No fallback data channel factory for TCP retry".equals(message)) {
                    return " reason=no_tcp_fallback";
                }
                // Media3 reports a rejected RTSP response as exactly a method and numeric status.
                if (message != null && message.length() <= 32) {
                    var status = RTSP_STATUS.matcher(message);
                    if (status.matches()) {
                        return " reason=rtsp_status rtsp_method=" + status.group(1) + " rtsp_status=" + status.group(2);
                    }
                }
            } else if (failure instanceof SocketTimeoutException) {
                reason = "socket_timeout";
            } else if (failure instanceof ParserException && !reason.equals("socket_timeout")) {
                reason = "parser_error";
            } else if (reason.equals("rtsp_error")) {
                if (failure instanceof EOFException) reason = "unexpected_eof";
                else if (failure instanceof SocketException) reason = "socket_error";
            }
        }
        return " reason=" + reason;
    }

    private int playbackTimeout() {
        return Math.max(1000, Math.min(60_000, getIntent().getIntExtra(EXTRA_TIMEOUT, 10_000)));
    }

    private void error() {
        toggle.setEnabled(false);
        retry.setVisibility(View.VISIBLE);
        status.setText(strings.text(recording ? "recording_error" : "live_error"));
        status.setVisibility(View.VISIBLE);
    }

    private void release() {
        ui.removeCallbacks(clock);
        ExoPlayer previous = player;
        player = null;
        if (previous != null) {
            surface.setPlayer(null);
            previous.release();
        }
        if (http != null) {
            http.dispatcher().cancelAll();
            http.connectionPool().evictAll();
            http = null;
        }
    }

    private void addTimeline(LinearLayout root) {
        seek = new SeekBar(this);
        seek.setEnabled(false);
        seek.setContentDescription(strings.text("recording_position"));
        root.addView(seek, new LinearLayout.LayoutParams(-1, -2));
        durationLabel = text("recording_position", 12);
        durationLabel.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(durationLabel, new LinearLayout.LayoutParams(-1, -2));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) { scrubbing = true; }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                scrubbing = false;
                if (player != null && player.isCurrentMediaItemSeekable()) player.seekTo(bar.getProgress());
            }
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (fromUser && player != null) {
                    durationLabel.setText(strings.text("recording_time", time(value), time(player.getDuration())));
                    if (!scrubbing && player.isCurrentMediaItemSeekable()) player.seekTo(value);
                }
            }
        });
    }

    private void updateSeek() {
        long length = player.getDuration();
        long current = player.getCurrentPosition();
        boolean seekable = length > 0 && player.isCurrentMediaItemSeekable();
        seek.setEnabled(seekable);
        if (!scrubbing) {
            seek.setMax((int) Math.min(Integer.MAX_VALUE, Math.max(1, length)));
            seek.setProgress((int) Math.min(Integer.MAX_VALUE, current));
            String label = strings.text("recording_time", time(current), time(length));
            if (!label.contentEquals(durationLabel.getText())) durationLabel.setText(label);
        }
    }

    private static String time(long millis) {
        if (millis < 0) return "–:––";
        long seconds = millis / 1000;
        return seconds / 60 + ":" + (seconds % 60 < 10 ? "0" : "") + seconds % 60;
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
