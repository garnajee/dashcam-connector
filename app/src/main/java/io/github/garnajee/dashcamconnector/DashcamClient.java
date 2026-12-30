package io.github.garnajee.dashcamconnector;

import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;
import org.xml.sax.ext.DefaultHandler2;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;

/** Local HTTP interface shared by camera controls, the catalogue and the players. */
public final class DashcamClient {
    private static final long MAX_XML_BYTES = 32L * 1024 * 1024;
    private static final int PAGE_SIZE = 20;
    private static final String ONEED = "/cgi-bin/Config.cgi?";
    private static final String FIRMWARE = "Camera.menu.FWVersion";
    private static final int DOWNLOAD_BLOCK_BYTES = 128 * 1024;
    private static final long DOWNLOAD_WRITE_INTERVAL_NANOS = 150_000_000L;
    private static final int MAX_DOWNLOAD_ATTEMPTS = 3;
    private static final Pattern STRONG_ETAG = Pattern.compile("\"[\\x21\\x23-\\x7E\\x80-\\xFF]*\"");
    private static final Pattern CONTENT_RANGE = Pattern.compile("bytes ([0-9]+)-([0-9]+)/([0-9]+)", Pattern.CASE_INSENSITIVE);

    public enum Profile {
        V2_PRO("192.168.1.254"), V2_MINI("192.168.1.1"), VD1_PRO_4K("192.168.1.254");
        public final String defaultHost;
        Profile(String host) { defaultHost = host; }
        boolean hasCameraSettings() { return this != V2_MINI; }

        static Profile suggestedForSsid(String ssid, Profile fallback) {
            String name = ssid.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
            if (name.startsWith("vd1pro4k") || name.startsWith("baseusvd1pro4k")) return VD1_PRO_4K;
            if (name.contains("v2mini")) return V2_MINI;
            if (name.contains("v2pro")) return V2_PRO;
            return fallback;
        }
    }

    public enum Channel { FRONT, REAR, CABIN }
    public enum Kind {
        NORMAL("Normal"), EVENT("Event"), PHOTO("Photo");
        final String property;
        Kind(String property) { this.property = property; }
    }

    public enum CameraSetting {
        VIDEO_QUALITY(2002, 2), LOOP_DURATION(2003, 2), MICROPHONE(2007, 1);
        final int command;
        final int maximum;
        CameraSetting(int command, int maximum) {
            this.command = command;
            this.maximum = maximum;
        }
    }

    public enum WifiPasswordResult { ACKNOWLEDGED, RESTART_UNCONFIRMED, CHANGE_UNCONFIRMED }

    public record Recording(String path, String name, long sizeBytes, String time, Kind kind, Channel channel) {
        public Recording(String path, String name, long sizeBytes, String time) {
            this(path, name, sizeBytes, time, null, null);
        }
    }
    public interface ConnectionFactory { HttpURLConnection open(URL url) throws IOException; }
    public interface ProgressListener { void onProgress(long received, long total); }
    interface Trace { void record(String category, String details); }

    public static final class CameraException extends IOException {
        private final String code;
        private final String command;
        private final Integer status;
        CameraException(String code) { this(code, null); }
        CameraException(String code, Throwable cause) { this(code, cause, null, null); }
        CameraException(String code, Throwable cause, String command, Integer status) {
            super(code, cause);
            this.code = code;
            this.command = command;
            this.status = status;
        }
        public String code() { return code; }
        String command() { return command; }
        Integer status() { return status; }
    }

    private final Profile profile;
    private final URI origin;
    private final int timeout;
    private final ConnectionFactory connections;
    private final BooleanSupplier cancelled;
    private final Trace trace;
    private boolean videoRestorePending;

    public DashcamClient(Profile profile, String authority, int timeoutMilliseconds, ConnectionFactory create)
            throws CameraException {
        this(profile, authority, timeoutMilliseconds, create, () -> false);
    }

    DashcamClient(Profile profile, String authority, int timeoutMilliseconds, ConnectionFactory create,
                  BooleanSupplier cancelled) throws CameraException {
        this(profile, authority, timeoutMilliseconds, create, cancelled, (category, details) -> {});
    }

    DashcamClient(Profile profile, String authority, int timeoutMilliseconds, ConnectionFactory create,
                  BooleanSupplier cancelled, Trace trace) throws CameraException {
        this.trace = trace;
        this.profile = profile;
        timeout = timeoutMilliseconds;
        connections = create;
        this.cancelled = cancelled;
        String host = authority == null || authority.trim().isEmpty() ? profile.defaultHost : authority.trim();
        try {
            origin = new URI("http://" + host);
            int port = origin.getPort();
            if (origin.getHost() == null || origin.getUserInfo() != null || !origin.getPath().isEmpty()
                    || origin.getQuery() != null || origin.getFragment() != null || host.endsWith(":")
                    || port == 0 || port > 65535) {
                throw new CameraException("invalid_host");
            }
        } catch (URISyntaxException exception) {
            throw new CameraException("invalid_host", exception);
        }
        if (timeout <= 0) throw new CameraException("network_error");
    }

    public URI streamUrl(Channel channel) throws IOException {
        if (profile == Profile.V2_MINI) {
            String version = firmware();
            String[] parts = version.split("[@|$]", -1);
            String flags = parts[parts.length - 1];
            if (flags.length() > 26 && flags.charAt(26) != '0') {
                throw new CameraException("unsupported_stream");
            }
            String path = channel == Channel.REAR ? "/liveRTSP/av5" : "/liveRTSP/av4";
            try {
                return new URI("rtsp", null, origin.getHost(), -1, path, null, null);
            } catch (URISyntaxException exception) {
                throw new CameraException("invalid_response", exception);
            }
        }
        if (profile == Profile.VD1_PRO_4K) {
            prepareLiveCommand("/?custom=1&cmd=3001&par=1");
            awaitVd1ModeChange(500);
            prepareLiveCommand("/?custom=1&cmd=2015&par=1");
        }
        String path = "/?custom=1&cmd=2019";
        Catalog xml = xml(path, XmlMode.CONTROL);
        verifyCameraStatus(path, xml.status, false);
        try {
            URI address = new URI(xml.live == null ? "" : xml.live);
            boolean cameraHost = origin.getHost().equalsIgnoreCase(address.getHost());
            trace.record("stream", "link=" + (xml.live != null && !xml.live.isBlank()) + " addressMatch=" + cameraHost);
            if (!"rtsp".equalsIgnoreCase(address.getScheme()) || !cameraHost
                    || address.getRawUserInfo() != null || address.getRawFragment() != null
                    || address.getRawAuthority().endsWith(":") || address.getPort() == 0 || address.getPort() > 65535) {
                throw new CameraException("invalid_response");
            }
            trace.record("stream", "result=resolved port=" + (address.getPort() < 0 ? 554 : address.getPort()));
            return address;
        } catch (URISyntaxException exception) {
            trace.record("stream", "result=invalid_uri");
            throw new CameraException("invalid_response", exception);
        }
    }

    private void prepareLiveCommand(String path) throws IOException {
        try {
            proWrite(path);
        } catch (CameraException exception) {
            // The camera can already be in this mode. Stream discovery is a separate read.
            if (!exception.code().equals("camera_status") || Integer.valueOf(-22).equals(exception.status())) {
                throw exception;
            }
            trace.record("stream", "command=" + commandName(path) + " result=mode_or_stream_declined");
        }
    }

    private void awaitVd1ModeChange(long millis) throws InterruptedIOException {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
        checkCancellation();
    }

    private String firmware() throws IOException {
        byte[] response = shortResponse(ONEED + "action=get&property=" + FIRMWARE);
        String text = new String(response, StandardCharsets.UTF_8).replaceFirst("^\uFEFF", "").trim();
        if (text.startsWith("<") || (response.length >= 2 && (response[0] == (byte) 0xff || response[0] == (byte) 0xfe))) {
            Catalog xml = parse(new ByteArrayInputStream(response), XmlMode.CONTROL);
            if (xml.firmware != null && !xml.firmware.isEmpty()) return xml.firmware;
            if (xml.rootText != null && !xml.rootText.isEmpty()) return xml.rootText;
        } else {
            for (String line : text.split("\\R")) {
                int separator = line.indexOf('=');
                if (separator > 0 && line.substring(0, separator).trim().equalsIgnoreCase(FIRMWARE)) {
                    String value = line.substring(separator + 1).trim();
                    if (!value.isEmpty()) return value;
                }
            }
        }
        throw new CameraException("invalid_response");
    }

    private byte[] shortResponse(String path) throws IOException {
        return request(path, 64 * 1024, input -> {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] block = new byte[4096];
            int n;
            while ((n = input.read(block)) != -1) buffer.write(block, 0, n);
            return buffer.toByteArray();
        });
    }

    public void capturePhoto() throws IOException {
        if (profile != Profile.V2_MINI) {
            proWrite("/?custom=1&cmd=2017");
        } else {
            miniWrite(ONEED + "action=set&property=Video&value=capture");
        }
    }

    private void proWrite(String path) throws IOException {
        verifyCameraStatus(path, xml(path, XmlMode.CONTROL).status, true);
    }

    private void miniWrite(String path) throws IOException {
        if (!new String(shortResponse(path), StandardCharsets.UTF_8).contains("OK")) {
            throw new CameraException("camera_status");
        }
    }

    public Map<CameraSetting, Integer> cameraSettings() throws IOException {
        if (!profile.hasCameraSettings()) throw new CameraException("unsupported_camera_setting");
        String path = "/?custom=1&cmd=3014";
        Catalog result = xml(path, XmlMode.SETTINGS);
        verifyCameraStatus(path, result.status, false);
        return result.settings;
    }

    public void setCameraSetting(CameraSetting setting, int value) throws IOException {
        if (!profile.hasCameraSettings() || value < 0 || value > setting.maximum) {
            throw new CameraException("unsupported_camera_setting");
        }
        proWrite("/?custom=1&cmd=" + setting.command + "&par=" + value);
    }

    static boolean validWifiPassword(String password) {
        return password != null && password.matches("(?=.*[A-Za-z])(?=.*[0-9])[A-Za-z0-9]{8}");
    }

    public WifiPasswordResult changeWifiPassword(String password) throws IOException {
        if (!validWifiPassword(password)) throw new CameraException("wifi_password_rules");

        try {
            if (profile != Profile.V2_MINI) proWrite("/?custom=1&cmd=3004&str=" + password);
            else miniWrite(ONEED + "action=set&property=Net.WIFI_AP.CryptoKey&value=" + password);
        } catch (CameraException exception) {
            if (exception.code().equals("camera_status")) throw exception;
            return WifiPasswordResult.CHANGE_UNCONFIRMED;
        } catch (IOException exception) {
            return WifiPasswordResult.CHANGE_UNCONFIRMED;
        }

        // The VD1's SDK waits for its own Wi-Fi restart after 3004 when the firmware performs one.
        if (profile == Profile.VD1_PRO_4K) return WifiPasswordResult.ACKNOWLEDGED;

        try {
            if (profile == Profile.V2_PRO) {
                proWrite("/?custom=1&cmd=3018");
            } else {
                // ONeed sends the complete apply instruction as one encoded property value.
                miniWrite(ONEED + "action=set&property=Net.Dev.1.Type%26value%3DAP%26property%3DNet%26value%3Dreset");
            }
            return WifiPasswordResult.ACKNOWLEDGED;
        } catch (IOException exception) {
            return WifiPasswordResult.RESTART_UNCONFIRMED;
        }
    }

    public List<Recording> listRecordings(Channel channel, Kind kind) throws IOException {
        Map<String, Recording> entries = new LinkedHashMap<>();
        if (profile != Profile.V2_MINI) {
            XmlMode catalogue = profile == Profile.VD1_PRO_4K ? XmlMode.VD1 : XmlMode.PRO;
            String path = "/?custom=1&cmd=3015";
            Catalog result = xml(path, catalogue);
            verifyCameraStatus(path, result.status, false);
            for (Recording item : result.recordings) {
                if ((channel == null || item.channel() == channel) && (kind == null || item.kind() == kind)) {
                    entries.putIfAbsent(item.path(), item);
                }
            }
            return new ArrayList<>(entries.values());
        }
        Channel selected = channel == Channel.REAR ? Channel.REAR : Channel.FRONT;
        Kind category = kind == null ? Kind.NORMAL : kind;
        String action = selected == Channel.REAR ? "reardir" : "dir";
        int index = 0;
        while (true) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            Catalog page = xml(ONEED + "action=" + action + "&property=" + category.property
                    + "&format=all&from=" + index + "&count=" + PAGE_SIZE, XmlMode.MINI);
            int previous = entries.size();
            int count = page.recordings.size();
            for (Recording item : page.recordings) {
                entries.putIfAbsent(item.path(), new Recording(item.path(), item.name(), item.sizeBytes(), item.time(), category, selected));
            }
            if (count > 0 && entries.size() == previous) throw new CameraException("invalid_response");
            index += count;
            if ((page.total >= 0 && index >= page.total) || (page.total < 0 && count < PAGE_SIZE)) {
                if (index == 0 && !page.totalPresent) throw new CameraException("invalid_response");
                return new ArrayList<>(entries.values());
            }
            if (count == 0) throw new CameraException("invalid_response");
        }
    }

    List<Recording> listRecordingsInPlaybackMode(Channel channel, Kind kind) throws IOException {
        return withVd1PlaybackMode(() -> listRecordings(channel, kind));
    }

    <T> T withVd1PlaybackMode(PlaybackWork<T> action) throws IOException {
        Throwable failure = null;
        try {
            beginVd1PlaybackMode();
            return action.run();
        } catch (IOException | RuntimeException exception) {
            failure = exception;
            throw exception;
        } finally {
            try {
                endVd1PlaybackMode();
            } catch (IOException exception) {
                if (failure != null) exception.addSuppressed(failure);
                throw exception;
            }
        }
    }

    interface PlaybackWork<T> { T run() throws IOException; }

    void beginVd1PlaybackMode() throws IOException {
        if (profile != Profile.VD1_PRO_4K) throw new CameraException("invalid_response");
        prepareLiveCommand("/?custom=1&cmd=2015&par=0");
        checkCancellation();
        videoRestorePending = true;
        try {
            proWrite("/?custom=1&cmd=3001&par=2");
        } catch (CameraException exception) {
            if (exception.code().equals("camera_status")) videoRestorePending = false;
            throw exception;
        }
        awaitVd1ModeChange(800);
    }

    void endVd1PlaybackMode() throws IOException {
        if (!videoRestorePending) return;
        videoRestorePending = false;
        // Restore the camera even if this activity's transfer was cancelled or interrupted.
        boolean interrupted = Thread.interrupted();
        try {
            new DashcamClient(profile, origin.getRawAuthority(), Math.min(timeout, 8000), connections, () -> false, trace)
                    .proWrite("/?custom=1&cmd=3001&par=1");
            trace.record("camera_mode", "mode=video result=restored");
        } catch (IOException exception) {
            trace.record("camera_mode", "mode=video result=restore_failed causes=" + causeTypes(exception));
            throw new CameraException("camera_mode_restore_failed", exception);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    void verifyVd1Identity() throws IOException {
        String path = "/?custom=1&cmd=8025";
        DashcamClient quick = new DashcamClient(profile, origin.getRawAuthority(), Math.min(timeout, 1800),
                connections, cancelled, trace);
        Catalog result = quick.xml(path, XmlMode.CONTROL);
        verifyCameraStatus(path, result.status, true);
        if (!"Function".equals(result.root) || !result.deviceIdentifierPresent
                || (result.echoedCommand != null && !"8025".equals(result.echoedCommand))) {
            throw new CameraException("invalid_response", null, "8025", null);
        }
    }

    String authority() {
        return origin.getRawAuthority();
    }

    void sendVd1Heartbeat() throws InterruptedIOException {
        if (profile != Profile.VD1_PRO_4K) return;
        try {
            DashcamClient quick = new DashcamClient(profile, origin.getRawAuthority(), Math.min(timeout, 4000),
                    connections, cancelled, trace);
            quick.checkVd1LinkCommand("/?custom=1&cmd=3016");
        } catch (CameraException impossible) {
            trace.record("camera_mode", "result=invalid_origin");
        }
    }

    private void checkVd1LinkCommand(String path) throws InterruptedIOException {
        try {
            verifyCameraStatus(path, xml(path, XmlMode.CONTROL).status, false);
        } catch (IOException exception) {
            checkCancellation();
            trace.record("camera_mode", "command=" + commandName(path) + " result=" + failureCode(exception));
        }
    }

    public URI recordingUri(Recording item) throws CameraException {
        if (item == null || item.path() == null) throw new CameraException("invalid_path");
        String path = item.path();
        if (profile == Profile.V2_MINI) {
            try {
                path = URLDecoder.decode(path.replace("+", "%2B").replaceAll("%(?![0-9A-Fa-f]{2})", "%25"), "UTF-8");
            } catch (IllegalArgumentException | UnsupportedEncodingException exception) {
                throw new CameraException("invalid_path", exception);
            }
        }
        try {
            URI resolved = origin.resolve(new URI(null, null, "/" + recordingPath(path), null));
            return URI.create(resolved.toASCIIString());
        } catch (URISyntaxException exception) {
            throw new CameraException("invalid_path", exception);
        }
    }

    /**
     * Writes the recording to a caller-owned stream. If the transfer fails, the caller
     * should discard any bytes already written.
     */
    public void download(Recording item, OutputStream output, ProgressListener progress, BooleanSupplier cancelled)
            throws IOException {
        checkDownloadCancellation(cancelled);
        URI address = recordingUri(item);
        byte[] buffer = new byte[DOWNLOAD_BLOCK_BYTES];
        DownloadState state = new DownloadState();
        int attempt = 1;
        while (true) {
            checkDownloadCancellation(cancelled);
            try {
                transfer(address, item.sizeBytes(), output, progress, cancelled, buffer, state);
                return;
            } catch (RetryableDownload failure) {
                checkDownloadCancellation(cancelled);
                trace.record("download", "attempt=" + attempt + " bytes=" + state.received
                        + " result=" + failureCode(failure.error) + " causes=" + causeTypes(failure.error));
                if (attempt == MAX_DOWNLOAD_ATTEMPTS || (state.received > 0 && state.etag == null)) {
                    throw failure.error;
                }
                attempt++;
            }
        }
    }

    private void transfer(URI address, long catalogSize, OutputStream output, ProgressListener progress,
                          BooleanSupplier cancelled, byte[] buffer, DownloadState state) throws IOException {
        boolean resuming = state.received > 0;
        long start = System.nanoTime();
        HttpURLConnection connection;
        try {
            connection = open(address);
        } catch (IOException error) {
            throw retryableNetworkFailure(error, state.received);
        }
        try {
            if (resuming) {
                connection.setRequestProperty("Range", "bytes=" + state.received + "-");
                connection.setRequestProperty("If-Range", state.etag);
            }
            int status;
            try {
                status = connection.getResponseCode();
            } catch (IOException error) {
                throw retryableNetworkFailure(error, state.received);
            }
            checkDownloadCancellation(cancelled);
            trace.record("download", "http_status=" + status + " range=" + resuming + " length="
                    + connection.getContentLengthLong() + " elapsedMs=" + elapsedMs(start));
            if (status == 408 || status == 429 || status == 500 || status == 502 || status == 503 || status == 504) {
                throw new RetryableDownload(new CameraException("http_error"));
            }
            if (!resuming && status != HttpURLConnection.HTTP_OK) throw new CameraException("http_error");

            long length = connection.getContentLengthLong();
            if (resuming) {
                state.total = verifyRange(connection, status, length, state);
            } else {
                if (connection.getHeaderField("Content-Range") != null) throw new CameraException("invalid_response");
                state.total = length;
                state.etag = strongEtag(connection);
            }
            String encoding = connection.getContentEncoding();
            if (encoding != null && !encoding.trim().equalsIgnoreCase("identity")) {
                throw new CameraException("invalid_response");
            }
            String contentType = connection.getContentType();
            if (contentType != null) {
                String mediaType = contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
                if (mediaType.equals("text/html") || mediaType.equals("text/xml")
                        || mediaType.equals("application/xml") || mediaType.equals("multipart/byteranges")) {
                    throw new CameraException("invalid_response");
                }
            }

            long progressTotal = state.total >= 0 ? state.total : catalogSize;
            try (InputStream input = openBody(connection, state.received)) {
                copyMedia(input, output, progress, cancelled, buffer, state, progressTotal);
            }
            checkDownloadCancellation(cancelled);
            if (state.received == 0 || (state.total >= 0 && state.received != state.total)) {
                throw new RetryableDownload(new CameraException("incomplete_download"));
            }
            trace.record("download", "result=success bytes=" + state.received + " elapsedMs=" + elapsedMs(start));
        } finally {
            connection.disconnect();
        }
    }

    private void copyMedia(InputStream input, OutputStream output, ProgressListener progress,
                           BooleanSupplier cancelled, byte[] buffer, DownloadState state, long progressTotal)
            throws IOException {
        int buffered = 0;
        long lastWrite = System.nanoTime();
        while (state.total < 0 || state.received < state.total) {
            checkDownloadCancellation(cancelled);
            int n;
            try {
                n = input.read(buffer, buffered, buffer.length - buffered);
            } catch (IOException error) {
                checkDownloadCancellation(cancelled);
                writeMediaBlock(output, progress, buffer, buffered, state, progressTotal);
                throw retryableNetworkFailure(error, state.received);
            }
            checkDownloadCancellation(cancelled);
            if (n < 0) {
                writeMediaBlock(output, progress, buffer, buffered, state, progressTotal);
                break;
            }
            buffered += n;
            long remaining = state.total - state.received;
            if (state.total >= 0 && buffered > remaining) throw new CameraException("incomplete_download");
            long now = System.nanoTime();
            if (state.received == 0 || buffered == buffer.length || buffered == remaining
                    || now - lastWrite >= DOWNLOAD_WRITE_INTERVAL_NANOS) {
                writeMediaBlock(output, progress, buffer, buffered, state, progressTotal);
                buffered = 0;
                lastWrite = now;
            }
        }
    }

    private static void writeMediaBlock(OutputStream output, ProgressListener progress, byte[] buffer,
                                        int size, DownloadState state, long progressTotal) throws IOException {
        if (size == 0) return;
        output.write(buffer, 0, size);
        state.received += size;
        progress.onProgress(state.received, progressTotal);
    }

    private static InputStream openBody(HttpURLConnection connection, long received) throws RetryableDownload {
        try {
            return connection.getInputStream();
        } catch (IOException error) {
            throw retryableNetworkFailure(error, received);
        }
    }

    private static RetryableDownload retryableNetworkFailure(IOException error, long received) {
        return new RetryableDownload(new CameraException(received == 0 ? "network_error" : "incomplete_download", error));
    }

    private static String strongEtag(HttpURLConnection connection) {
        String header = connection.getHeaderField("ETag");
        return header != null && STRONG_ETAG.matcher(header).matches() ? header : null;
    }

    private static long verifyRange(HttpURLConnection connection, int status, long length, DownloadState state)
            throws CameraException {
        if (status != HttpURLConnection.HTTP_PARTIAL || !state.etag.equals(strongEtag(connection))) {
            throw new CameraException("incomplete_download");
        }
        String header = connection.getHeaderField("Content-Range");
        if (header == null) throw new CameraException("incomplete_download");
        Matcher match = CONTENT_RANGE.matcher(header);
        if (!match.matches()) throw new CameraException("incomplete_download");
        try {
            long first = Long.parseLong(match.group(1));
            long last = Long.parseLong(match.group(2));
            long total = Long.parseLong(match.group(3));
            if (first != state.received || last < first || last != total - 1
                    || (state.total >= 0 && total != state.total)
                    || (length >= 0 && length != total - first)) {
                throw new CameraException("incomplete_download");
            }
            return total;
        } catch (NumberFormatException error) {
            throw new CameraException("incomplete_download", error);
        }
    }

    private static final class DownloadState {
        long received;
        long total = -1;
        String etag;
    }

    private static final class RetryableDownload extends IOException {
        final CameraException error;
        RetryableDownload(CameraException error) { super(error); this.error = error; }
    }

    private HttpURLConnection open(String path) throws IOException {
        return open(origin.resolve(path));
    }

    private HttpURLConnection open(URI address) throws IOException {
        checkCancellation();
        HttpURLConnection connection = connections.open(address.toURL());
        connection.setRequestMethod("GET");
        connection.setConnectTimeout(timeout);
        connection.setReadTimeout(timeout);
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setRequestProperty("Accept-Encoding", "identity");
        String query = address.getRawQuery();
        if (profile == Profile.VD1_PRO_4K && query != null && query.startsWith("custom=1&cmd=")) {
            connection.setRequestProperty("Accept-Language", "zh-CN");
        }
        return connection;
    }

    private interface Body<T> { T read(InputStream input) throws IOException; }

    private <T> T request(String path, long limit, Body<T> consumer) throws IOException {
        String command = commandName(path);
        long start = System.nanoTime();
        HttpURLConnection connection = null;
        trace.record("http", "command=" + command + " phase=start");
        try {
            connection = open(path);
            int status = connection.getResponseCode();
            long length = connection.getContentLengthLong();
            trace.record("http", "command=" + command + " http_status=" + status
                    + " responseType=" + responseType(connection.getContentType())
                    + " length=" + length + " elapsedMs=" + elapsedMs(start));
            if (status >= 300 && status < 400) {
                trace.record("http", "command=" + command + " redirect=" + redirectKind(connection.getHeaderField("Location")));
            }
            if (status != HttpURLConnection.HTTP_OK) throw new CameraException("http_error", null, command, status);
            if (length > limit) throw new CameraException("invalid_response");
            try (InputStream input = new BoundedInput(connection.getInputStream(), limit, cancelled)) {
                return consumer.read(input);
            }
        } catch (IOException exception) {
            trace.record("http", "command=" + command + " result=" + failureCode(exception)
                    + " causes=" + causeTypes(exception) + " elapsedMs=" + elapsedMs(start));
            throw exception;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private void checkCancellation() throws InterruptedIOException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    }

    private void checkDownloadCancellation(BooleanSupplier cancelled) throws InterruptedIOException {
        checkCancellation();
        if (cancelled.getAsBoolean()) throw new InterruptedIOException();
    }

    private Catalog xml(String path, XmlMode mode) throws IOException {
        Catalog result = request(path, MAX_XML_BYTES, input -> parse(input, mode));
        String status = safeStatus(result.status);
        String statusField = status.equals("missing") || status.equals("invalid") ? " declaredStatus=" : " camera_status=";
        trace.record("xml", "command=" + commandName(path) + " xmlRoot=" + result.root
                + statusField + status + " count=" + result.recordings.size()
                + " link=" + (result.live != null && !result.live.isBlank())
                + ("8025".equals(commandName(path)) ? " deviceIdPresent=" + result.deviceIdentifierPresent : ""));
        return result;
    }

    private String redirectKind(String location) {
        if (location == null || location.isBlank()) return "missing";
        try {
            URI target = new URI(location.trim());
            if (target.getHost() != null) {
                return origin.getHost().equalsIgnoreCase(target.getHost()) ? "same_host" : "other_host";
            }
            return target.isAbsolute() || target.getRawAuthority() != null ? "invalid" : "relative";
        } catch (URISyntaxException exception) {
            return "invalid";
        }
    }

    private static String responseType(String contentType) {
        if (contentType == null) return "missing";
        String mediaType = contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        return switch (mediaType) {
            case "text/xml", "application/xml" -> "xml";
            case "text/html" -> "html";
            case "application/json" -> "json";
            case "text/plain" -> "text";
            default -> "other";
        };
    }

    private void verifyCameraStatus(String path, String value, boolean required) throws CameraException {
        if (value == null && !required) return;
        String command = commandName(path);
        String status = safeStatus(value);
        if (status.equals("missing") || status.equals("invalid")) {
            throw new CameraException("invalid_response", null, command, null);
        }
        int numeric = Integer.parseInt(status);
        if (numeric != 0) throw new CameraException("camera_status", null, command, numeric);
    }

    private static String safeStatus(String value) {
        if (value == null) return "missing";
        try {
            return Integer.toString(Integer.parseInt(value));
        } catch (NumberFormatException exception) {
            return "invalid";
        }
    }

    private static String commandName(String path) {
        if (path.startsWith(ONEED)) return "oneed";
        String prefix = "/?custom=1&cmd=";
        if (!path.startsWith(prefix)) return "other";
        int end = path.indexOf('&', prefix.length());
        String command = path.substring(prefix.length(), end == -1 ? path.length() : end);
        return command.matches("[0-9]{4}") ? command : "other";
    }

    static String failureCode(Throwable error) {
        return error instanceof CameraException problem ? problem.code() : error.getClass().getSimpleName();
    }

    static String causeTypes(Throwable error) {
        StringBuilder types = new StringBuilder();
        for (int i = 0; i < 5 && error != null; i++, error = error.getCause()) {
            if (i > 0) types.append('.');
            types.append(error.getClass().getSimpleName());
        }
        return types.toString();
    }

    private static long elapsedMs(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }

    private static Catalog parse(InputStream input, XmlMode mode) throws IOException {
        Catalog catalog = new Catalog(mode);
        try {
            SAXParserFactory factory = SAXParserFactory.newInstance();
            factory.setNamespaceAware(true);
            XMLReader reader = factory.newSAXParser().getXMLReader();
            reader.setContentHandler(catalog);
            reader.setErrorHandler(catalog);
            reader.setEntityResolver(catalog);
            reader.setProperty("http://xml.org/sax/properties/lexical-handler", catalog);
            reader.parse(new InputSource(input));
            return catalog;
        } catch (ParserConfigurationException | SAXException exception) {
            if (exception.getCause() instanceof CameraException problem) throw problem;
            throw new CameraException("invalid_response", exception);
        }
    }

    private static String recordingPath(String value) throws CameraException {
        String path = value.replace('\\', '/').replaceFirst("^[A-Za-z]:", "").replaceFirst("^/", "");
        for (String part : path.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..") || part.indexOf(':') >= 0
                    || part.codePoints().anyMatch(c -> Character.isISOControl(c) || c == 0x2028 || c == 0x2029)) {
                throw new CameraException("invalid_path");
            }
        }
        return path;
    }

    private static final class BoundedInput extends FilterInputStream {
        long remaining;
        final BooleanSupplier cancelled;

        BoundedInput(InputStream input, long limit, BooleanSupplier cancelled) {
            super(input);
            remaining = limit;
            this.cancelled = cancelled;
        }

        private int account(int read) throws IOException {
            if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            if (read > 0) {
                remaining -= read;
                if (remaining < 0) throw new CameraException("invalid_response");
            }
            return read;
        }

        @Override public int read() throws IOException {
            int value = in.read();
            account(value < 0 ? 0 : 1);
            return value;
        }

        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            return account(in.read(buffer, offset, (int) Math.min(length, remaining + 1)));
        }
    }

    private enum XmlMode { CONTROL, PRO, VD1, MINI, SETTINGS }

    private static final class Catalog extends DefaultHandler2 {
        final XmlMode mode;
        final List<Recording> recordings = new ArrayList<>();
        final Map<CameraSetting, Integer> settings = new EnumMap<>(CameraSetting.class);
        String live;
        String status;
        String firmware;
        String settingCommand;
        String settingValue;
        String rootText;
        String root;
        String echoedCommand;
        int total = -1;
        boolean totalPresent;
        int depth;
        int fieldDepth;
        StringBuilder text;
        String path;
        String name;
        String time = "";
        long size = -1;
        Kind kind;
        Channel channel;
        boolean rootHasChildren;
        boolean deviceIdentifierPresent;

        Catalog(XmlMode mode) { this.mode = mode; }

        @Override public void startDTD(String name, String publicId, String systemId) throws SAXException {
            throw new SAXException("DTD disabled");
        }

        @Override public InputSource resolveEntity(String publicId, String systemId) throws SAXException {
            throw new SAXException("External entities disabled");
        }

        @Override public InputSource resolveEntity(String name, String publicId, String baseURI, String systemId)
                throws SAXException {
            throw new SAXException("External entities disabled");
        }

        @Override public void startElement(String uri, String local, String qualified, org.xml.sax.Attributes attributes)
                throws SAXException {
            if (++depth > 64) throw new SAXException("XML nesting limit");
            if (depth == 1) {
                root = switch (local) {
                    case "Function", "FileList", "LISTALL", "Response", "MovieLiveViewLink" -> local;
                    default -> "other";
                };
            }
            if (depth == 2) rootHasChildren = true;
            boolean field = switch (mode) {
                case CONTROL -> depth == 1 || local.equals("Status") || local.equals("MovieLiveViewLink")
                        || (depth == 2 && (local.equals("Sn") || local.equals("Cmd")))
                        || local.toLowerCase(Locale.ROOT).endsWith("fwversion");
                case PRO, VD1 -> (depth == 2 && local.equals("Status"))
                        || local.equals("Name") || local.equals("FilePath") || local.equals("FileSize")
                        || local.equals("Time") || local.equals("FileFlag") || local.equals("FileType");
                case MINI -> (depth == 2 && local.equals("amount"))
                        || (depth == 3 && (local.equals("name") || local.equals("size") || local.equals("time")));
                case SETTINGS -> local.equals("Cmd") || local.equals("Status");
            };
            if (field) {
                fieldDepth = depth;
                text = new StringBuilder();
            }
        }

        @Override public void characters(char[] buffer, int offset, int length) throws SAXException {
            if (text != null && fieldDepth == depth) {
                if (text.length() + length > 16384) throw new SAXException("XML field size limit");
                text.append(buffer, offset, length);
            }
        }

        @Override public void endElement(String uri, String local, String qualified) throws SAXException {
            try {
                if (text != null && fieldDepth == depth) {
                    String value = text.toString().trim();
                    text = null;
                    if (mode == XmlMode.CONTROL) {
                        if (local.equals("Status")) status = value;
                        if (local.equals("Cmd") && depth == 2) echoedCommand = value;
                        if (local.equals("Sn") && depth == 2) deviceIdentifierPresent = !value.isBlank();
                        if (local.equals("MovieLiveViewLink")) live = value;
                        if (local.toLowerCase(Locale.ROOT).endsWith("fwversion")) firmware = value;
                        if (depth == 1 && !rootHasChildren) rootText = value;
                    } else if (mode == XmlMode.SETTINGS) {
                        if (local.equals("Cmd")) settingCommand = value;
                        if (local.equals("Status")) settingValue = value;
                    } else {
                        if (local.equals("Status")) status = value;
                        else setRecordingField(local, value);
                    }
                }
                if (((mode == XmlMode.PRO || mode == XmlMode.VD1) && local.equals("File"))
                        || (mode == XmlMode.MINI && depth == 2 && local.equals("file"))) {
                    completeRecording();
                }
                if (depth == 1 && (mode == XmlMode.PRO || mode == XmlMode.VD1)) completeRecording();
                if (mode == XmlMode.SETTINGS && local.equals("Function")) completeSetting();
                depth--;
            } catch (CameraException | NumberFormatException exception) {
                throw new SAXException(exception);
            }
        }

        private void completeSetting() {
            if ("3014".equals(settingCommand)) status = settingValue;
            if (settingCommand != null && settingValue != null) {
                for (CameraSetting setting : CameraSetting.values()) {
                    if (!settingCommand.equals(Integer.toString(setting.command))) continue;
                    try {
                        int value = Integer.parseInt(settingValue);
                        if (value >= 0 && value <= setting.maximum) settings.put(setting, value);
                    } catch (NumberFormatException ignored) {
                        // This firmware did not report a numeric option for that setting.
                    }
                    break;
                }
            }
            settingCommand = null;
            settingValue = null;
        }

        private void setRecordingField(String field, String value) throws CameraException {
            switch (field) {
                case "Name" -> {
                    if (path != null && name != null) completeRecording();
                    name = value;
                }
                case "FilePath" -> {
                    if (path != null) completeRecording();
                    path = value;
                }
                case "name" -> path = value;
                case "FileSize", "size" -> {
                    try { size = Long.parseLong(value); } catch (NumberFormatException ignored) { size = -1; }
                }
                case "Time", "time" -> time = value;
                case "FileFlag" -> kind = switch (value) {
                    case "0" -> Kind.NORMAL;
                    case "1" -> Kind.EVENT;
                    case "2" -> Kind.PHOTO;
                    default -> null;
                };
                case "FileType" -> {
                    if (mode == XmlMode.VD1) {
                        try { channel = Integer.parseInt(value) == 0 ? Channel.FRONT : Channel.REAR; }
                        catch (NumberFormatException ignored) { channel = null; }
                    } else {
                        channel = switch (value) {
                            case "0" -> Channel.FRONT;
                            case "1" -> Channel.CABIN;
                            case "2" -> Channel.REAR;
                            default -> null;
                        };
                    }
                }
                case "amount" -> {
                    total = Integer.parseInt(value);
                    totalPresent = true;
                }
                default -> { }
            }
        }

        private void completeRecording() throws CameraException {
            if (path != null && !path.isEmpty()) {
                String normalized = recordingPath(path);
                String display = name == null || name.isEmpty() ? normalized.substring(normalized.lastIndexOf('/') + 1) : name;
                if (mode == XmlMode.VD1) kind = vd1Kind(normalized);
                recordings.add(new Recording(normalized, display, size, time, kind, channel));
            } else if (mode == XmlMode.MINI) {
                throw new CameraException("invalid_response");
            }
            path = null;
            name = null;
            size = -1;
            time = "";
            kind = null;
            channel = null;
        }

        private Kind vd1Kind(String path) {
            String relative = "/" + path.toLowerCase(Locale.ROOT);
            if (relative.contains("/baseus/movie/")) return Kind.NORMAL;
            if (relative.contains("/baseus/emr/")) return Kind.EVENT;
            if (relative.contains("/baseus/photo/")) return Kind.PHOTO;
            return null;
        }
    }
}
