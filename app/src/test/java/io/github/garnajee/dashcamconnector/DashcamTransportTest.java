package io.github.garnajee.dashcamconnector;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public final class DashcamTransportTest {
    private static final String VALIDATOR = "\"recording-version\"";
    private static final DashcamClient.Recording ITEM = new DashcamClient.Recording("DCIM/clip.mp4", "clip.mp4", 8, "");

    @Test public void recordingUriAndDownloadShareTheEncodedPath() throws Exception {
        Transport transport = new Transport(response(200, 8, null, null, "12345678"));
        DashcamClient mini = transport.client(DashcamClient.Profile.V2_MINI);
        var item = new DashcamClient.Recording("A:\\SD\\Cam%20%C3%A9+1.mp4", "", 8, "");

        URI uri = mini.recordingUri(item);
        assertEquals("http://192.168.9.4:8080/SD/Cam%20%C3%A9+1.mp4", uri.toASCIIString());
        assertTrue(transport.requests.isEmpty());
        mini.download(item, new ByteArrayOutputStream(), (received, total) -> {}, () -> false);
        assertEquals(uri.toASCIIString(), transport.requests.get(0).getURL().toString());

        var unsafe = new DashcamClient.Recording("SD/%2e%2e/cam.mp4", "", 8, "");
        assertEquals("invalid_path", assertThrows(DashcamClient.CameraException.class, () -> mini.recordingUri(unsafe)).code());
        assertEquals(1, transport.requests.size());
    }

    @Test public void resumesEofWithMatchingStrongValidatorAndRange() throws Exception {
        Transport transport = new Transport(response(200, 8, VALIDATOR, null, "123"),
                response(206, 5, VALIDATOR, "bytes 3-7/8", "45678"));
        DashcamClient client = transport.client(DashcamClient.Profile.V2_PRO);
        var output = new ByteArrayOutputStream() {
            @Override public void close() { fail("The download closed the caller's output stream"); }
        };
        List<Long> received = new ArrayList<>();

        client.download(ITEM, output, (bytes, total) -> {
            assertEquals(8, total);
            received.add(bytes);
        }, () -> false);

        assertEquals("12345678", output.toString(StandardCharsets.UTF_8));
        assertEquals(List.of(3L, 8L), received);
        assertEquals(2, transport.requests.size());
        assertNull(transport.requests.get(0).getRequestProperty("Range"));
        assertNull(transport.requests.get(0).getRequestProperty("If-Range"));
        assertEquals("bytes=3-", transport.requests.get(1).getRequestProperty("Range"));
        assertEquals(VALIDATOR, transport.requests.get(1).getRequestProperty("If-Range"));
        assertTrue(transport.requests.stream().allMatch(connection -> connection.disconnected));
    }

    @Test public void resumesTimedOutReadsAndLearnsTheTotalFromContentRange() throws Exception {
        Response first = new Response(200, -1, VALIDATOR, null, "123", true, 1);
        Transport transport = new Transport(first, response(206, -1, VALIDATOR, "bytes 3-7/8", "45678"));
        var output = new ByteArrayOutputStream();
        var unknownSize = new DashcamClient.Recording(ITEM.path(), ITEM.name(), -1, "");
        List<Long> progressTotals = new ArrayList<>();

        transport.client(DashcamClient.Profile.V2_PRO)
                .download(unknownSize, output, (received, total) -> progressTotals.add(total), () -> false);

        assertEquals("12345678", output.toString(StandardCharsets.UTF_8));
        assertEquals(Long.valueOf(-1), progressTotals.get(0));
        assertEquals(Long.valueOf(8), progressTotals.get(progressTotals.size() - 1));
        assertEquals("bytes=3-", transport.requests.get(1).getRequestProperty("Range"));
    }

    @Test public void coalescesSmallReadsIntoLargerOutputBlocks() throws Exception {
        String content = "x".repeat(512 * 1024 + 17);
        Response fragmented = new Response(200, content.length(), null, null, content, false, 1024);
        Transport transport = new Transport(fragmented);
        List<Integer> blockSizes = new ArrayList<>();
        var output = new ByteArrayOutputStream() {
            @Override public synchronized void write(byte[] buffer, int offset, int size) {
                blockSizes.add(size);
                super.write(buffer, offset, size);
            }
        };
        List<Long> progress = new ArrayList<>();

        transport.client(DashcamClient.Profile.V2_PRO)
                .download(ITEM, output, (received, total) -> {
                    assertEquals(content.length(), total);
                    progress.add(received);
                }, () -> false);

        assertEquals(content, output.toString(StandardCharsets.UTF_8));
        assertEquals(Long.valueOf(1024), progress.get(0));
        assertEquals(Long.valueOf(content.length()), progress.get(progress.size() - 1));
        assertTrue("Small socket reads should be combined before writing to disk", blockSizes.size() < 32);
    }

    @Test public void rejectsIgnoredRangeAndMismatchBeforeReadingTheResponseBody() throws Exception {
        List<Response> invalid = List.of(
                response(200, 8, VALIDATOR, null, "12345678"),
                response(206, 5, "\"different-file\"", "bytes 3-7/8", "45678"),
                response(206, 5, null, "bytes 3-7/8", "45678"),
                response(206, 5, VALIDATOR, "bytes 2-7/8", "45678"),
                response(206, 5, VALIDATOR, "bytes 3-7/9", "45678"),
                response(206, 4, VALIDATOR, "bytes 3-7/8", "4567"),
                response(206, 5, VALIDATOR, "bytes 3-7/*", "45678"),
                response(416, 0, VALIDATOR, "bytes */8", "")
        );
        for (Response invalidReply : invalid) {
            Transport transport = new Transport(response(200, 8, VALIDATOR, null, "123"), invalidReply);
            var output = new ByteArrayOutputStream();
            assertEquals("incomplete_download", assertThrows(DashcamClient.CameraException.class,
                    () -> transport.client(DashcamClient.Profile.V2_PRO)
                            .download(ITEM, output, (received, total) -> {}, () -> false)).code());
            assertEquals("123", output.toString(StandardCharsets.UTF_8));
            assertEquals(2, transport.requests.size());
            assertFalse(transport.requests.get(1).bodyOpened);
        }
    }

    @Test public void doesNotResumeAPrefixWithoutAStrongValidator() throws Exception {
        for (String etag : new String[]{null, "W/\"weak\"", "malformed"}) {
            Transport transport = new Transport(response(200, 8, etag, null, "123"));
            var output = new ByteArrayOutputStream();
            assertEquals("incomplete_download", assertThrows(DashcamClient.CameraException.class,
                    () -> transport.client(DashcamClient.Profile.V2_PRO)
                            .download(ITEM, output, (received, total) -> {}, () -> false)).code());
            assertEquals("123", output.toString(StandardCharsets.UTF_8));
            assertEquals(1, transport.requests.size());
        }
    }

    @Test public void retriesOnlyWithinBudgetAndCanStartFreshWithNoWrittenBytes() throws Exception {
        Response unavailable = response(503, 0, null, null, "");
        Response empty = response(200, 8, null, null, "");
        Transport recovered = new Transport(unavailable, empty, response(200, 8, null, null, "12345678"));
        var output = new ByteArrayOutputStream();

        recovered.client(DashcamClient.Profile.V2_PRO)
                .download(ITEM, output, (received, total) -> {}, () -> false);
        assertEquals("12345678", output.toString(StandardCharsets.UTF_8));
        assertEquals(3, recovered.requests.size());
        assertTrue(recovered.requests.stream().allMatch(connection -> connection.getRequestProperty("Range") == null));

        Transport exhausted = new Transport(unavailable, unavailable, unavailable);
        assertEquals("http_error", assertThrows(DashcamClient.CameraException.class,
                () -> exhausted.client(DashcamClient.Profile.V2_PRO)
                        .download(ITEM, new ByteArrayOutputStream(), (received, total) -> {}, () -> false)).code());
        assertEquals(3, exhausted.requests.size());
    }

    @Test public void reusesTheLatestConfirmedOffsetAfterASecondTruncation() throws Exception {
        Transport transport = new Transport(response(200, 8, VALIDATOR, null, "123"),
                response(206, 5, VALIDATOR, "bytes 3-7/8", "45"),
                response(206, 3, VALIDATOR, "bytes 5-7/8", "678"));
        var output = new ByteArrayOutputStream();

        transport.client(DashcamClient.Profile.V2_PRO)
                .download(ITEM, output, (received, total) -> {}, () -> false);

        assertEquals("12345678", output.toString(StandardCharsets.UTF_8));
        assertEquals("bytes=5-", transport.requests.get(2).getRequestProperty("Range"));
    }

    @Test public void cancellationAndOutputErrorsAreNotRetried() throws Exception {
        Response first = response(200, 8, VALIDATOR, null, "123");
        Transport cancelled = new Transport(first);
        var cancellation = new AtomicBoolean();
        var output = new ByteArrayOutputStream();
        assertThrows(InterruptedIOException.class,
                () -> cancelled.client(DashcamClient.Profile.V2_PRO)
                        .download(ITEM, output, (received, total) -> cancellation.set(true), cancellation::get));
        assertEquals(1, cancelled.requests.size());
        assertEquals("123", output.toString(StandardCharsets.UTF_8));

        Transport failed = new Transport(first);
        OutputStream failingOutput = new OutputStream() {
            @Override public void write(int value) throws IOException { throw new IOException("Destination failed"); }
        };
        assertEquals("Destination failed", assertThrows(IOException.class,
                () -> failed.client(DashcamClient.Profile.V2_PRO)
                        .download(ITEM, failingOutput, (received, total) -> {}, () -> false)).getMessage());
        assertEquals(1, failed.requests.size());
    }

    private static Response response(int status, long length, String etag, String range, String body) {
        return new Response(status, length, etag, range, body, false, Integer.MAX_VALUE);
    }

    private record Response(int status, long length, String etag, String range, String body,
                            boolean timesOut, int maxRead) { }

    private static final class Transport {
        final Deque<Response> replies;
        final List<FixtureConnection> requests = new ArrayList<>();

        Transport(Response... replies) {
            this.replies = new ArrayDeque<>(List.of(replies));
        }

        DashcamClient client(DashcamClient.Profile profile) throws DashcamClient.CameraException {
            return new DashcamClient(profile, "192.168.9.4:8080", 5000, address -> {
                assertFalse("Unexpected request", replies.isEmpty());
                var connection = new FixtureConnection(address, replies.remove());
                requests.add(connection);
                return connection;
            });
        }
    }

    private static final class FixtureConnection extends HttpURLConnection {
        final Response response;
        boolean bodyOpened;
        boolean disconnected;

        FixtureConnection(URL url, Response response) {
            super(url);
            this.response = response;
        }

        @Override public void connect() { }
        @Override public void disconnect() { disconnected = true; }
        @Override public boolean usingProxy() { return false; }

        @Override public int getResponseCode() {
            assertEquals("GET", getRequestMethod());
            assertEquals("identity", getRequestProperty("Accept-Encoding"));
            assertFalse(getInstanceFollowRedirects());
            return response.status();
        }

        @Override public long getContentLengthLong() { return response.length(); }
        @Override public String getContentType() { return "video/mp4"; }
        @Override public String getHeaderField(String name) {
            return switch (name) {
                case "ETag" -> response.etag();
                case "Content-Range" -> response.range();
                default -> null;
            };
        }

        @Override public InputStream getInputStream() {
            bodyOpened = true;
            var body = new ByteArrayInputStream(response.body().getBytes(StandardCharsets.UTF_8));
            return new InputStream() {
                @Override public int read() throws IOException {
                    return validateRead(body.read());
                }

                @Override public int read(byte[] bytes, int offset, int count) throws IOException {
                    return validateRead(body.read(bytes, offset, Math.min(count, response.maxRead())));
                }

                private int validateRead(int count) throws IOException {
                    if (count < 0 && response.timesOut()) throw new SocketTimeoutException();
                    return count;
                }
            };
        }
    }
}
