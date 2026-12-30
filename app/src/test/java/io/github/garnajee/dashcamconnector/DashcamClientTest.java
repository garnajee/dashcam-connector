package io.github.garnajee.dashcamconnector;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public final class DashcamClientTest {
    private static final String PRO_CATALOG = "/?custom=1&cmd=3015";
    private static final String PRO_LIVE = "/?custom=1&cmd=2019";
    private static final String VD1_RECORD_MODE = "/?custom=1&cmd=3001&par=1";
    private static final String VD1_PLAYBACK_MODE = "/?custom=1&cmd=3001&par=2";
    private static final String VD1_ENABLE_RTSP = "/?custom=1&cmd=2015&par=1";
    private static final String VD1_DISABLE_RTSP = "/?custom=1&cmd=2015&par=0";
    private static final String MINI_DIR = "/cgi-bin/Config.cgi?action=reardir&property=Event&format=all&from=";
    private static final String MINI_FIRMWARE = "/cgi-bin/Config.cgi?action=get&property=Camera.menu.FWVersion";
    private final Map<String, Response> responses = new HashMap<>();
    private final List<String> queries = new ArrayList<>();

    private record Response(int status, String body, long length) { }

    private DashcamClient client(DashcamClient.Profile model) throws IOException {
        return new DashcamClient(model, "192.168.9.4:8080", 5000, address -> {
            queries.add(address.getFile());
            assertEquals("192.168.9.4", address.getHost());
            assertEquals(8080, address.getPort());
            return new FixtureConnection(address, responses.getOrDefault(address.getFile(), new Response(404, "", 0)));
        });
    }

    private void serve(String path, String content) {
        responses.put(path, new Response(200, content, content.getBytes(StandardCharsets.UTF_8).length));
    }

    @Test public void v2ProCatalogLiveAndDownloadUseObservedRoutes() throws Exception {
        serve(PRO_CATALOG, "<List><File><Name>V2 01.MP4</Name><FilePath>A:\\DCIM\\V2 01.MP4</FilePath>"
                + "<FileSize>3</FileSize><Time>2026-12-28</Time></File></List>");
        serve(PRO_LIVE, "<Function><Status>0</Status><MovieLiveViewLink>rtsp://192.168.9.4/live</MovieLiveViewLink></Function>");
        serve("/DCIM/V2%2001.MP4", "123");
        DashcamClient client = client(DashcamClient.Profile.V2_PRO);
        DashcamClient.Recording item = client.listRecordings(null, null).get(0);
        assertEquals("DCIM/V2 01.MP4", item.path());
        assertEquals("V2 01.MP4", item.name());
        assertEquals(3L, item.sizeBytes());
        assertEquals("2026-12-28", item.time());
        assertEquals("rtsp://192.168.9.4/live", client.streamUrl(null).toString());
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        client.download(item, bytes, (received, total) -> assertEquals(3, total), () -> false);
        assertArrayEquals("123".getBytes(StandardCharsets.UTF_8), bytes.toByteArray());
        assertEquals(Arrays.asList(PRO_CATALOG, PRO_LIVE, "/DCIM/V2%2001.MP4"), queries);
    }

    @Test public void liveUrlStaysOnTheCameraHostAndAllowsASeparateMediaPort() throws Exception {
        DashcamClient client = client(DashcamClient.Profile.V2_PRO);
        String live = "<Function><Status>0</Status><MovieLiveViewLink>%s</MovieLiveViewLink></Function>";
        String expected = "rtsp://192.168.9.4:8554/live/sub?channel=2";
        serve(PRO_LIVE, String.format(live, expected));
        assertEquals(expected, client.streamUrl(null).toASCIIString());

        for (String invalid : List.of(
                "rtsp://192.168.9.5/live",
                "rtsp://192.168.9.4.example.invalid/live",
                "rtsp://username:password@192.168.9.4/live",
                "rtsp://192.168.9.4:/live",
                "rtsp://192.168.9.4:65536/live",
                "rtsp://192.168.9.4/live#fragment",
                "http://192.168.9.4/live")) {
            serve(PRO_LIVE, String.format(live, invalid));
            assertEquals("invalid_response", assertThrows(DashcamClient.CameraException.class,
                    () -> client.streamUrl(null)).code());
        }
    }

    @Test public void v2MiniPagesAndKeepsSingleUrlEncoding() throws Exception {
        serve(MINI_DIR + "0&count=20", "<Directory><amount>2</amount><file><name>/SD/Test%20x.mp4</name></file></Directory>");
        serve(MINI_DIR + "1&count=20", "<Directory><amount>2</amount><file><name>/SD/2.mp4</name></file></Directory>");
        serve("/SD/Test%20x.mp4", "camera data");
        DashcamClient client = client(DashcamClient.Profile.V2_MINI);
        List<DashcamClient.Recording> files = client.listRecordings(DashcamClient.Channel.REAR, DashcamClient.Kind.EVENT);
        assertEquals(2, files.size());
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        client.download(files.get(0), bytes, (received, total) -> {}, () -> false);
        assertEquals("camera data", bytes.toString("UTF-8"));
        assertEquals(Arrays.asList(MINI_DIR + "0&count=20", MINI_DIR + "1&count=20", "/SD/Test%20x.mp4"), queries);
    }

    @Test public void v2MiniStreamSelectsChannelAndRefusesModeChange() throws Exception {
        serve(MINI_FIRMWARE, "<Camera.Menu.FWVersion>V2@000</Camera.Menu.FWVersion>");
        DashcamClient client = client(DashcamClient.Profile.V2_MINI);
        assertEquals("rtsp://192.168.9.4/liveRTSP/av4", client.streamUrl(null).toString());
        assertEquals("rtsp://192.168.9.4/liveRTSP/av5", client.streamUrl(DashcamClient.Channel.REAR).toString());
        serve(MINI_FIRMWARE, "Camera.Menu.FWVersion=V2|" + "0".repeat(26) + "1\n");
        assertEquals("unsupported_stream", assertThrows(DashcamClient.CameraException.class,
                () -> client.streamUrl(null)).code());
    }

    @Test public void rejectsDtdAndRedirect() throws Exception {
        serve(PRO_CATALOG, "<!DOCTYPE Test [<!ENTITY file 'recording'>]><Test><FilePath>&file;</FilePath></Test>");
        DashcamClient client = client(DashcamClient.Profile.V2_PRO);
        assertEquals("invalid_response", assertThrows(DashcamClient.CameraException.class,
                () -> client.listRecordings(null, null)).code());
        responses.put(PRO_CATALOG, new Response(302, "", 0));
        assertEquals("http_error", assertThrows(DashcamClient.CameraException.class,
                () -> client.listRecordings(null, null)).code());
    }

    @Test public void detectsTruncatedAndCancelledDownloads() throws Exception {
        responses.put("/clip.mp4", new Response(200, "abc", 10));
        DashcamClient client = client(DashcamClient.Profile.V2_PRO);
        var item = new DashcamClient.Recording("clip.mp4", "clip.mp4", 10, "");
        var output = new ByteArrayOutputStream();
        assertEquals("incomplete_download", assertThrows(DashcamClient.CameraException.class,
                () -> client.download(item, output, (received, total) -> {}, () -> false)).code());
        assertThrows(InterruptedIOException.class,
                () -> client.download(item, new ByteArrayOutputStream(), (received, total) -> fail(), () -> true));
    }

    @Test public void rejectsStalledCatalog() throws Exception {
        String duplicate = "<Directory><amount>2</amount><file><name>/SD/same.mp4</name></file></Directory>";
        serve(MINI_DIR + "0&count=20", duplicate);
        serve(MINI_DIR + "1&count=20", duplicate);
        DashcamClient client = client(DashcamClient.Profile.V2_MINI);
        assertEquals("invalid_response", assertThrows(DashcamClient.CameraException.class,
                () -> client.listRecordings(DashcamClient.Channel.REAR, DashcamClient.Kind.EVENT)).code());
        assertEquals(2, queries.size());
    }

    @Test public void proCatalogueFiltersCameraEventsAndChannel() throws Exception {
        serve(PRO_CATALOG, "<List><File><FilePath>A:/DCIM/front.mp4</FilePath><FileFlag>1</FileFlag><FileType>0</FileType></File>"
                + "<File><FilePath>A:/DCIM/cabin.mp4</FilePath><FileFlag>1</FileFlag><FileType>1</FileType></File>"
                + "<File><FilePath>A:/DCIM/rear.mp4</FilePath><FileFlag>0</FileFlag><FileType>2</FileType></File></List>");
        var client = client(DashcamClient.Profile.V2_PRO);
        assertEquals(3, client.listRecordings(null, null).size());
        var events = client.listRecordings(DashcamClient.Channel.CABIN, DashcamClient.Kind.EVENT);
        assertEquals(1, events.size());
        assertEquals("DCIM/cabin.mp4", events.get(0).path());
    }

    @Test public void capturesPhotoUsingTheSelectedCameraProtocol() throws Exception {
        String pro = "/?custom=1&cmd=2017";
        String mini = "/cgi-bin/Config.cgi?action=set&property=Video&value=capture";
        serve(pro, "<Function><Status>0</Status></Function>");
        serve(mini, "0\r\nOK\r\n");
        client(DashcamClient.Profile.V2_PRO).capturePhoto();
        client(DashcamClient.Profile.V2_MINI).capturePhoto();
        assertEquals(Arrays.asList(pro, mini), queries);
    }

    @Test public void proSettingsTreat3014StatusAsSettingValue() throws Exception {
        String read = "/?custom=1&cmd=3014";
        String write = "/?custom=1&cmd=2007&par=0";
        serve(read, "<Functions><Function><Cmd>2002</Cmd><Status>2</Status></Function>"
                + "<Function><Cmd>2003</Cmd><Status>9</Status></Function>"
                + "<Function><Cmd>2007</Cmd><Status>1</Status></Function></Functions>");
        serve(write, "<Function><Status>0</Status></Function>");
        var client = client(DashcamClient.Profile.V2_PRO);
        Map<DashcamClient.CameraSetting, Integer> settings = client.cameraSettings();
        assertEquals(Integer.valueOf(2), settings.get(DashcamClient.CameraSetting.VIDEO_QUALITY));
        assertEquals(Integer.valueOf(1), settings.get(DashcamClient.CameraSetting.MICROPHONE));
        assertNull(settings.get(DashcamClient.CameraSetting.LOOP_DURATION));
        client.setCameraSetting(DashcamClient.CameraSetting.MICROPHONE, 0);
        assertThrows(DashcamClient.CameraException.class,
                () -> client.setCameraSetting(DashcamClient.CameraSetting.MICROPHONE, 2));
        assertEquals(Arrays.asList(read, write), queries);
    }

    @Test public void wifiPasswordChangesUseTheProfileSpecificSetAndApplyRequests() throws Exception {
        String demo = "Test5678";
        String proSet = "/?custom=1&cmd=3004&str=" + demo;
        String proApply = "/?custom=1&cmd=3018";
        String miniSet = "/cgi-bin/Config.cgi?action=set&property=Net.WIFI_AP.CryptoKey&value=" + demo;
        String miniApply = "/cgi-bin/Config.cgi?action=set&property=Net.Dev.1.Type%26value%3DAP%26property%3DNet%26value%3Dreset";
        serve(proSet, "<Function><Status>0</Status></Function>");
        serve(proApply, "<Function><Status>0</Status></Function>");
        serve(miniSet, "OK");
        serve(miniApply, "OK");
        assertEquals(DashcamClient.WifiPasswordResult.ACKNOWLEDGED,
                client(DashcamClient.Profile.V2_PRO).changeWifiPassword(demo));
        assertEquals(DashcamClient.WifiPasswordResult.ACKNOWLEDGED,
                client(DashcamClient.Profile.V2_MINI).changeWifiPassword(demo));
        assertEquals(Arrays.asList(proSet, proApply, miniSet, miniApply), queries);
    }

    @Test public void wifiPasswordValidationAndRestartAreNotRetried() throws Exception {
        var client = client(DashcamClient.Profile.V2_PRO);
        assertThrows(DashcamClient.CameraException.class, () -> client.changeWifiPassword("12345678"));
        assertTrue(queries.isEmpty());
        String setter = "/?custom=1&cmd=3004&str=Test5678";
        serve(setter, "<Function><Status>0</Status></Function>");
        assertEquals(DashcamClient.WifiPasswordResult.RESTART_UNCONFIRMED, client.changeWifiPassword("Test5678"));
        assertEquals(Arrays.asList(setter, "/?custom=1&cmd=3018"), queries);
    }

    @Test public void vd1UsesItsOwnRecordingCategoriesAndRearChannelMapping() throws Exception {
        serve(PRO_CATALOG, "<List><File><FilePath>A:\\BASEUS\\Movie\\front.mp4</FilePath>"
                + "<FileType>0</FileType><FileFlag>1</FileFlag></File>"
                + "<File><FilePath>A:\\Baseus\\EMR\\rear clip.mp4</FilePath>"
                + "<FileType>1</FileType><FileFlag>0</FileFlag></File></List>");
        serve("/Baseus/EMR/rear%20clip.mp4", "dashcam recording");
        serve(VD1_RECORD_MODE, "<Function><Cmd>3001</Cmd><Status>0</Status></Function>");
        serve(VD1_ENABLE_RTSP, "<Function><Cmd>2015</Cmd><Status>0</Status></Function>");
        serve(PRO_LIVE, "<Function><Status>0</Status><MovieLiveViewLink>rtsp://192.168.9.4/live</MovieLiveViewLink></Function>");
        var client = client(DashcamClient.Profile.VD1_PRO_4K);
        List<DashcamClient.Recording> events = client.listRecordings(DashcamClient.Channel.REAR, DashcamClient.Kind.EVENT);
        assertEquals(1, events.size());
        assertEquals("http://192.168.9.4:8080/Baseus/EMR/rear%20clip.mp4", client.recordingUri(events.get(0)).toString());
        var output = new ByteArrayOutputStream();
        client.download(events.get(0), output, (received, total) -> {}, () -> false);
        assertEquals("dashcam recording", output.toString("UTF-8"));
        assertEquals("rtsp://192.168.9.4/live", client.streamUrl(null).toString());
        assertEquals(List.of(PRO_CATALOG, "/Baseus/EMR/rear%20clip.mp4", VD1_RECORD_MODE, VD1_ENABLE_RTSP, PRO_LIVE),
                queries);
    }

    @Test public void vd1LiveQueriesTheUrlAfterAnExplicitModeStatus() throws Exception {
        serve(VD1_RECORD_MODE, "<Function><Cmd>3001</Cmd><Status>-1</Status></Function>");
        serve(VD1_ENABLE_RTSP, "<Function><Cmd>2015</Cmd><Status>0</Status></Function>");
        serve(PRO_LIVE, "<Function><Cmd>2019</Cmd><Status>0</Status>"
                + "<MovieLiveViewLink>rtsp://192.168.9.4:8554/live</MovieLiveViewLink></Function>");

        assertEquals("rtsp://192.168.9.4:8554/live",
                client(DashcamClient.Profile.VD1_PRO_4K).streamUrl(null).toASCIIString());
        assertEquals(List.of(VD1_RECORD_MODE, VD1_ENABLE_RTSP, PRO_LIVE), queries);
    }

    @Test public void vd1LiveStopsAtAMissingAcknowledgementOrHttpFailure() throws Exception {
        serve(VD1_RECORD_MODE, "<Function><Cmd>3001</Cmd><Status>0</Status></Function>");
        serve(VD1_ENABLE_RTSP, "<Function><Cmd>2015</Cmd></Function>");
        DashcamClient client = client(DashcamClient.Profile.VD1_PRO_4K);

        assertEquals("invalid_response", assertThrows(DashcamClient.CameraException.class,
                () -> client.streamUrl(null)).code());
        assertEquals(List.of(VD1_RECORD_MODE, VD1_ENABLE_RTSP), queries);

        queries.clear();
        responses.put(VD1_RECORD_MODE, new Response(503, "", 0));
        assertEquals("http_error", assertThrows(DashcamClient.CameraException.class,
                () -> client.streamUrl(null)).code());
        assertEquals(List.of(VD1_RECORD_MODE), queries);
    }

    @Test public void vd1DoesNotContinueTheLiveSequenceAfterTheObservedModeRefusal() throws Exception {
        serve(VD1_RECORD_MODE, "<Function><Cmd>3001</Cmd><Status>-22</Status></Function>");
        var client = client(DashcamClient.Profile.VD1_PRO_4K);

        var refusal = assertThrows(DashcamClient.CameraException.class, () -> client.streamUrl(null));
        assertEquals("3001", refusal.command());
        assertEquals(Integer.valueOf(-22), refusal.status());
        assertEquals(List.of(VD1_RECORD_MODE), queries);
    }

    @Test public void vd1UsesTheStockHeartbeatBeforeCameraCommandsWithoutRequiringItsAck() throws Exception {
        String heartbeat = "/?custom=1&cmd=3016";
        responses.put(heartbeat, new Response(503, "", 0));
        serve("/?custom=1&cmd=2017", "<Function><Cmd>2017</Cmd><Status>0</Status></Function>");
        var client = client(DashcamClient.Profile.VD1_PRO_4K);

        client.sendVd1Heartbeat();
        client.capturePhoto();
        assertEquals(List.of(heartbeat, "/?custom=1&cmd=2017"), queries);
    }

    @Test public void vd1LiveReportsTheStatusFromTheUrlCommand() throws Exception {
        serve(VD1_RECORD_MODE, "<Function><Cmd>3001</Cmd><Status>0</Status></Function>");
        serve(VD1_ENABLE_RTSP, "<Function><Cmd>2015</Cmd><Status>0</Status></Function>");
        serve(PRO_LIVE, "<Function><Cmd>2019</Cmd><Status>-5</Status></Function>");

        assertEquals("camera_status", assertThrows(DashcamClient.CameraException.class,
                () -> client(DashcamClient.Profile.VD1_PRO_4K).streamUrl(null)).code());
        assertEquals(List.of(VD1_RECORD_MODE, VD1_ENABLE_RTSP, PRO_LIVE), queries);
    }

    @Test public void vd1PasswordChangeLetsTheFirmwareHandleItsOwnRestart() throws Exception {
        String setter = "/?custom=1&cmd=3004&str=Test5678";
        serve(setter, "<Function><Status>0</Status></Function>");
        var client = client(DashcamClient.Profile.VD1_PRO_4K);
        assertEquals(DashcamClient.WifiPasswordResult.ACKNOWLEDGED, client.changeWifiPassword("Test5678"));
        assertEquals(Arrays.asList(setter), queries);
    }

    @Test public void vd1TracesStatusesWithoutIncludingCredentialsOrRecordingContent() throws Exception {
        String setter = "/?custom=1&cmd=3004&str=Test5678";
        serve(setter, "<Function><Status>0</Status><Detail>private-response</Detail></Function>");
        List<String> events = new ArrayList<>();
        List<FixtureConnection> requests = new ArrayList<>();
        DashcamClient client = new DashcamClient(DashcamClient.Profile.VD1_PRO_4K, "192.168.9.4", 5000,
                address -> {
                    var request = new FixtureConnection(address, responses.get(address.getFile()));
                    requests.add(request);
                    return request;
                }, () -> false, (category, details) -> events.add(category + " " + details));

        assertEquals(DashcamClient.WifiPasswordResult.ACKNOWLEDGED, client.changeWifiPassword("Test5678"));
        assertEquals("zh-CN", requests.get(0).getRequestProperty("Accept-Language"));
        String report = String.join("\n", events);
        assertTrue(report.contains("command=3004 http_status=200"));
        assertTrue(report.contains("camera_status=0"));
        assertFalse(report.contains("Test5678"));
        assertFalse(report.contains("private-response"));
        assertFalse(report.contains("192.168.9.4"));
    }

    @Test public void vd1IdentificationRequiresTheDeviceRecordAndNeverLogsItsSerial() throws Exception {
        String identity = "/?custom=1&cmd=8025";
        String serial = "PRIVATE-DEVICE-SERIAL";
        List<String> events = new ArrayList<>();
        DashcamClient client = new DashcamClient(DashcamClient.Profile.VD1_PRO_4K, "192.168.9.4", 5000,
                address -> {
                    queries.add(address.getFile());
                    return new FixtureConnection(address, responses.get(address.getFile()));
                }, () -> false, (category, details) -> events.add(details));

        serve(identity, "<Function><Cmd>8025</Cmd><Status>0</Status><Sn>" + serial + "</Sn></Function>");
        client.verifyVd1Identity();
        assertTrue(events.stream().anyMatch(event -> event.contains("deviceIdPresent=true")));
        assertFalse(String.join("\n", events).contains(serial));

        serve(identity, "<Function><Cmd>8025</Cmd><Status>0</Status></Function>");
        assertEquals("invalid_response", assertThrows(DashcamClient.CameraException.class, client::verifyVd1Identity).code());
        serve(identity, "<Function><Cmd>3012</Cmd><Status>0</Status><Sn>" + serial + "</Sn></Function>");
        assertEquals("invalid_response", assertThrows(DashcamClient.CameraException.class, client::verifyVd1Identity).code());
        assertEquals(List.of(identity, identity, identity), queries);
    }

    @Test public void vd1IdentificationClassifiesTheRedirectWithoutFollowingOrLoggingIt() throws Exception {
        List<String> events = new ArrayList<>();
        String target = "//router.example.invalid/login?token=private";
        DashcamClient client = new DashcamClient(DashcamClient.Profile.VD1_PRO_4K, "192.168.9.4", 5000,
                address -> {
                    queries.add(address.getFile());
                    return new FixtureConnection(address, new Response(302, "", 0), target);
                }, () -> false, (category, details) -> events.add(details));
        var exception = assertThrows(DashcamClient.CameraException.class, client::verifyVd1Identity);
        assertEquals(Integer.valueOf(302), exception.status());
        assertEquals(List.of("/?custom=1&cmd=8025"), queries);
        assertTrue(events.contains("command=8025 redirect=other_host"));
        assertFalse(String.join("\n", events).contains("router.example.invalid"));
        assertFalse(String.join("\n", events).contains("private"));
    }

    @Test public void vd1NormalCatalogueReportsXmlAndHttpRefusals() throws Exception {
        DashcamClient client = client(DashcamClient.Profile.VD1_PRO_4K);
        serve(PRO_CATALOG, "<Function><Cmd>3015</Cmd><Status>-22</Status></Function>");
        var refusal = assertThrows(DashcamClient.CameraException.class, () -> client.listRecordings(null, null));
        assertEquals("camera_status", refusal.code());
        assertEquals("3015", refusal.command());
        assertEquals(Integer.valueOf(-22), refusal.status());
        assertEquals(List.of(PRO_CATALOG), queries);

        queries.clear();
        responses.put(PRO_CATALOG, new Response(403, "", 0));
        var http = assertThrows(DashcamClient.CameraException.class, () -> client.listRecordings(null, null));
        assertEquals("http_error", http.code());
        assertEquals("3015", http.command());
        assertEquals(Integer.valueOf(403), http.status());
        assertEquals(List.of(PRO_CATALOG), queries);
    }

    @Test public void vd1PlaybackCatalogueLoadsTheListBeforeRestoringRecordMode() throws Exception {
        serveVd1PlaybackTransition();
        serve(PRO_CATALOG, "<LIST><File><FilePath>A:\\Baseus\\EMR\\rear.mp4</FilePath>"
                + "<FileType>1</FileType></File></LIST>");

        var recordings = client(DashcamClient.Profile.VD1_PRO_4K)
                .listRecordingsInPlaybackMode(DashcamClient.Channel.REAR, DashcamClient.Kind.EVENT);

        assertEquals(1, recordings.size());
        assertEquals("Baseus/EMR/rear.mp4", recordings.get(0).path());
        assertEquals(List.of(VD1_DISABLE_RTSP, VD1_PLAYBACK_MODE, PRO_CATALOG, VD1_RECORD_MODE), queries);
    }

    @Test public void vd1PlaybackCatalogueRestoresRecordModeAfterCameraRefusal() throws Exception {
        serveVd1PlaybackTransition();
        serve(PRO_CATALOG, "<Function><Cmd>3015</Cmd><Status>-22</Status></Function>");

        var refusal = assertThrows(DashcamClient.CameraException.class, () -> client(DashcamClient.Profile.VD1_PRO_4K)
                .listRecordingsInPlaybackMode(null, null));

        assertEquals("camera_status", refusal.code());
        assertEquals("3015", refusal.command());
        assertEquals(Integer.valueOf(-22), refusal.status());
        assertEquals(List.of(VD1_DISABLE_RTSP, VD1_PLAYBACK_MODE, PRO_CATALOG, VD1_RECORD_MODE), queries);
    }

    @Test public void vd1DoesNotRestoreVideoAfterAnExplicitPlaybackModeRefusal() throws Exception {
        serveVd1PlaybackTransition();
        serve(VD1_PLAYBACK_MODE, "<Function><Cmd>3001</Cmd><Status>-22</Status></Function>");
        var refusal = assertThrows(DashcamClient.CameraException.class, () -> client(DashcamClient.Profile.VD1_PRO_4K)
                .listRecordingsInPlaybackMode(null, null));
        assertEquals("camera_status", refusal.code());
        assertEquals(Integer.valueOf(-22), refusal.status());
        assertEquals(List.of(VD1_DISABLE_RTSP, VD1_PLAYBACK_MODE), queries);
    }

    @Test public void vd1WillRestoreVideoWhenThePlaybackModeResponseWasLost() throws Exception {
        serveVd1PlaybackTransition();
        responses.put(VD1_PLAYBACK_MODE, new Response(503, "", 0));
        var failure = assertThrows(DashcamClient.CameraException.class, () -> client(DashcamClient.Profile.VD1_PRO_4K)
                .listRecordingsInPlaybackMode(null, null));
        assertEquals("http_error", failure.code());
        assertEquals(List.of(VD1_DISABLE_RTSP, VD1_PLAYBACK_MODE, VD1_RECORD_MODE), queries);
    }

    @Test public void vd1SurfacesRestorationFailureAndPreservesTheOriginalRefusal() throws Exception {
        serveVd1PlaybackTransition();
        serve(PRO_CATALOG, "<Function><Cmd>3015</Cmd><Status>-22</Status></Function>");
        responses.put(VD1_RECORD_MODE, new Response(503, "", 0));

        var failure = assertThrows(DashcamClient.CameraException.class, () -> client(DashcamClient.Profile.VD1_PRO_4K)
                .listRecordingsInPlaybackMode(null, null));

        assertEquals("camera_mode_restore_failed", failure.code());
        var refusal = (DashcamClient.CameraException) failure.getSuppressed()[0];
        assertEquals(Integer.valueOf(-22), refusal.status());
        assertEquals(List.of(VD1_DISABLE_RTSP, VD1_PLAYBACK_MODE, PRO_CATALOG, VD1_RECORD_MODE), queries);
    }

    private void serveVd1PlaybackTransition() {
        serve(VD1_DISABLE_RTSP, "<Function><Cmd>2015</Cmd><Status>0</Status></Function>");
        serve(VD1_PLAYBACK_MODE, "<Function><Cmd>3001</Cmd><Status>0</Status></Function>");
        serve(VD1_RECORD_MODE, "<Function><Cmd>3001</Cmd><Status>0</Status></Function>");
    }

    @Test public void vd1SsidVariantsSelectTheDistinctProfile() {
        var vd1 = DashcamClient.Profile.VD1_PRO_4K;
        var fallback = DashcamClient.Profile.V2_PRO;
        assertEquals(vd1, DashcamClient.Profile.suggestedForSsid("VD1 Pro 4K-ABCD", fallback));
        assertEquals(vd1, DashcamClient.Profile.suggestedForSsid("Baseus VD1Pro4K-ABCD", fallback));
        assertEquals(DashcamClient.Profile.V2_MINI,
                DashcamClient.Profile.suggestedForSsid("Baseus V2 Mini-ABCD", fallback));
        assertEquals(fallback, DashcamClient.Profile.suggestedForSsid("Wi-Fi", fallback));
    }

    private static final class FixtureConnection extends HttpURLConnection {
        final Response response;
        final String redirect;
        FixtureConnection(URL url, Response response) { this(url, response, null); }
        FixtureConnection(URL url, Response response, String redirect) {
            super(url);
            this.response = response;
            this.redirect = redirect;
        }
        @Override public void connect() { }
        @Override public void disconnect() { }
        @Override public boolean usingProxy() { return false; }
        @Override public int getResponseCode() {
            assertEquals("GET", getRequestMethod());
            assertFalse(getInstanceFollowRedirects());
            return response.status();
        }
        @Override public long getContentLengthLong() { return response.length(); }
        @Override public String getHeaderField(String name) { return name.equalsIgnoreCase("Location") ? redirect : null; }
        @Override public InputStream getInputStream() {
            return new ByteArrayInputStream(response.body().getBytes(StandardCharsets.UTF_8));
        }
    }
}
