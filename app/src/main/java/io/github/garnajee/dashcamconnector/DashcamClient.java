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
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;

import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;

/** Read-only HTTP interface shared by the catalog, downloader and live screen. */
public final class DashcamClient {
    private static final long MAX_XML_BYTES = 32L * 1024 * 1024;
    private static final int PAGE_SIZE = 20;
    private static final String ONEED = "/cgi-bin/Config.cgi?";
    private static final String FIRMWARE = "Camera.menu.FWVersion";

    public enum Profile {
        V2_PRO("192.168.1.254"), V2_MINI("192.168.1.1");
        public final String defaultHost;
        Profile(String host) { defaultHost = host; }
    }

    public enum Channel { FRONT, REAR }
    public enum Kind {
        NORMAL("Normal"), EVENT("Event"), PHOTO("Photo");
        final String property;
        Kind(String property) { this.property = property; }
    }

    public record Recording(String path, String name, long sizeBytes, String time) {}
    public interface ConnectionFactory { HttpURLConnection open(URL url) throws IOException; }
    public interface ProgressListener { void onProgress(long received, long total); }

    public static final class CameraException extends IOException {
        private final String code;
        CameraException(String code) { this(code, null); }
        CameraException(String code, Throwable cause) { super(code, cause); this.code = code; }
        public String code() { return code; }
    }

    private final Profile profile;
    private final URI origin;
    private final int timeout;
    private final ConnectionFactory connections;
    private final BooleanSupplier cancelled;

    public DashcamClient(Profile profile, String authority, int timeoutMilliseconds, ConnectionFactory create)
            throws CameraException {
        this(profile, authority, timeoutMilliseconds, create, () -> false);
    }

    DashcamClient(Profile profile, String authority, int timeoutMilliseconds, ConnectionFactory create,
                  BooleanSupplier cancelled) throws CameraException {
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
        Catalog xml = xml("/?custom=1&cmd=2019", XmlMode.CONTROL);
        if (xml.status != null && !xml.status.equals("0")) throw new CameraException("camera_status");
        try {
            URI address = new URI(xml.live == null ? "" : xml.live);
            if (!"rtsp".equalsIgnoreCase(address.getScheme()) || address.getHost() == null
                    || address.getPort() == 0 || address.getPort() > 65535) {
                throw new CameraException("invalid_response");
            }
            return address;
        } catch (URISyntaxException exception) {
            throw new CameraException("invalid_response", exception);
        }
    }

    private String firmware() throws IOException {
        byte[] response = request(ONEED + "action=get&property=" + FIRMWARE, 64 * 1024, input -> {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] block = new byte[4096];
            int n;
            while ((n = input.read(block)) != -1) buffer.write(block, 0, n);
            return buffer.toByteArray();
        });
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

    public List<Recording> listRecordings(Channel channel, Kind kind) throws IOException {
        Map<String, Recording> entries = new LinkedHashMap<>();
        if (profile == Profile.V2_PRO) {
            for (Recording item : xml("/?custom=1&cmd=3015", XmlMode.PRO).recordings) entries.putIfAbsent(item.path(), item);
            return new ArrayList<>(entries.values());
        }
        String action = channel == Channel.REAR ? "reardir" : "dir";
        String property = kind == null ? Kind.NORMAL.property : kind.property;
        int index = 0;
        while (true) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            Catalog page = xml(ONEED + "action=" + action + "&property=" + property
                    + "&format=all&from=" + index + "&count=" + PAGE_SIZE, XmlMode.MINI);
            int previous = entries.size();
            int count = page.recordings.size();
            for (Recording item : page.recordings) entries.putIfAbsent(item.path(), item);
            if (count > 0 && entries.size() == previous) throw new CameraException("invalid_response");
            index += count;
            if ((page.total >= 0 && index >= page.total) || (page.total < 0 && count < PAGE_SIZE)) {
                if (index == 0 && !page.totalPresent) throw new CameraException("invalid_response");
                return new ArrayList<>(entries.values());
            }
            if (count == 0) throw new CameraException("invalid_response");
        }
    }

    public void download(Recording item, OutputStream output, ProgressListener progress, BooleanSupplier cancelled)
            throws IOException {
        if (cancelled.getAsBoolean()) throw new InterruptedIOException();
        String path = item.path();
        if (profile == Profile.V2_MINI) {
            try {
                path = URLDecoder.decode(path.replace("+", "%2B").replaceAll("%(?![0-9A-Fa-f]{2})", "%25"), "UTF-8");
            } catch (IllegalArgumentException exception) {
                throw new CameraException("invalid_path", exception);
            }
        }
        String requestPath;
        try {
            requestPath = new URI(null, null, "/" + recordingPath(path), null).toASCIIString();
        } catch (URISyntaxException exception) {
            throw new CameraException("invalid_path", exception);
        }
        HttpURLConnection connection = open(requestPath);
        try {
            verifyStatus(connection);
            String contentType = connection.getContentType();
            if (contentType != null && contentType.toLowerCase(Locale.ROOT).matches("(text/html|text/xml|application/xml)(;.*)?")) {
                throw new CameraException("invalid_response");
            }
            long total = connection.getContentLengthLong();
            long expected = total >= 0 ? total : item.sizeBytes();
            long received = 0;
            byte[] buffer = new byte[128 * 1024];
            try (InputStream input = connection.getInputStream()) {
                while (!cancelled.getAsBoolean() && !Thread.currentThread().isInterrupted()) {
                    int n = input.read(buffer);
                    if (n == -1) break;
                    output.write(buffer, 0, n);
                    received += n;
                    progress.onProgress(received, expected);
                }
            }
            if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            if (received == 0 || (total >= 0 && received != total)) throw new CameraException("incomplete_download");
        } finally {
            connection.disconnect();
        }
    }

    private HttpURLConnection open(String path) throws IOException {
        checkCancellation();
        HttpURLConnection connection = connections.open(origin.resolve(path).toURL());
        connection.setRequestMethod("GET");
        connection.setConnectTimeout(timeout);
        connection.setReadTimeout(timeout);
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setRequestProperty("Accept-Encoding", "identity");
        return connection;
    }

    private static void verifyStatus(HttpURLConnection connection) throws IOException {
        if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) throw new CameraException("http_error");
    }

    private interface Body<T> { T read(InputStream input) throws IOException; }

    private <T> T request(String path, long limit, Body<T> consumer) throws IOException {
        HttpURLConnection connection = open(path);
        try {
            verifyStatus(connection);
            if (connection.getContentLengthLong() > limit) throw new CameraException("invalid_response");
            try (InputStream input = new BoundedInput(connection.getInputStream(), limit, cancelled)) {
                return consumer.read(input);
            }
        } finally {
            connection.disconnect();
        }
    }

    private void checkCancellation() throws InterruptedIOException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    }

    private Catalog xml(String path, XmlMode mode) throws IOException {
        return request(path, MAX_XML_BYTES, input -> parse(input, mode));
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

    private enum XmlMode { CONTROL, PRO, MINI }

    private static final class Catalog extends DefaultHandler2 {
        final XmlMode mode;
        final List<Recording> recordings = new ArrayList<>();
        String live;
        String status;
        String firmware;
        String rootText;
        int total = -1;
        boolean totalPresent;
        int depth;
        int fieldDepth;
        StringBuilder text;
        String path;
        String name;
        String time = "";
        long size = -1;
        boolean rootHasChildren;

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
            if (depth == 2) rootHasChildren = true;
            boolean field = switch (mode) {
                case CONTROL -> depth == 1 || local.equals("Status") || local.equals("MovieLiveViewLink")
                        || local.toLowerCase(Locale.ROOT).endsWith("fwversion");
                case PRO -> local.equals("Name") || local.equals("FilePath") || local.equals("FileSize") || local.equals("Time");
                case MINI -> (depth == 2 && local.equals("amount"))
                        || (depth == 3 && (local.equals("name") || local.equals("size") || local.equals("time")));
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
                        if (local.equals("MovieLiveViewLink")) live = value;
                        if (local.toLowerCase(Locale.ROOT).endsWith("fwversion")) firmware = value;
                        if (depth == 1 && !rootHasChildren) rootText = value;
                    } else {
                        setRecordingField(local, value);
                    }
                }
                if ((mode == XmlMode.PRO && local.equals("File"))
                        || (mode == XmlMode.MINI && depth == 2 && local.equals("file"))) {
                    completeRecording();
                }
                if (depth == 1 && mode == XmlMode.PRO) completeRecording();
                depth--;
            } catch (CameraException | NumberFormatException exception) {
                throw new SAXException(exception);
            }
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
                recordings.add(new Recording(normalized, display, size, time));
            } else if (mode == XmlMode.MINI) {
                throw new CameraException("invalid_response");
            }
            path = null;
            name = null;
            size = -1;
            time = "";
        }
    }
}
