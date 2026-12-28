from contextlib import contextmanager
import errno
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
from threading import Thread
import unittest
from unittest.mock import patch

from dashcam_connector import CameraError, DashcamClient


_LIST = "/?custom=1&cmd=3015"
_LIVE = "/?custom=1&cmd=2019"
_FILE = "/DCIM/MOVIE/Scene%201.MP4"
_MINI_QUERY = "/cgi-bin/Config.cgi?"
_MINI_FIRMWARE = _MINI_QUERY + "action=get&property=Camera.menu.FWVersion"


@contextmanager
def camera_server(routes):
    requests = []

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            requests.append(self.path)
            status, headers, body = routes.get(self.path, (404, {}, b""))
            self.send_response(status)
            for name, value in {"Content-Length": str(len(body)), **headers}.items():
                self.send_header(name, value)
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, *_):
            pass

    with ThreadingHTTPServer(("127.0.0.1", 0), Handler) as server:
        thread = Thread(target=server.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True)
        thread.start()
        try:
            yield f"127.0.0.1:{server.server_port}", requests
        finally:
            server.shutdown()
            thread.join()


class ConnectorTests(unittest.TestCase):
    def test_cli_stream_list_and_download(self):
        routes = {
            _LIVE: (200, {}, b"<Function><Status>0</Status><MovieLiveViewLink>"
                    b"rtsp://192.168.1.254/live</MovieLiveViewLink></Function>"),
            _LIST: (200, {}, rb"<List><File><Name>Scene 1.MP4</Name>"
                    rb"<FilePath>A:\DCIM\MOVIE\Scene 1.MP4</FilePath></File></List>"),
            _FILE: (200, {"Content-Type": "video/mp4"}, b"fake recording data"),
        }
        with camera_server(routes) as (host, requests), TemporaryDirectory() as directory:
            cli = [sys.executable, "-m", "dashcam_connector", "--profile", "v2-pro", "--host", host]
            live = subprocess.run([*cli, "stream"], capture_output=True, text=True, check=True)
            self.assertEqual(live.stdout.strip(), "rtsp://192.168.1.254/live")
            listing = subprocess.run([*cli, "list"], capture_output=True, text=True, check=True)
            recording = listing.stdout.strip()
            self.assertEqual(recording, "DCIM/MOVIE/Scene 1.MP4")
            destination = Path(directory) / "enregistrement local.mp4"
            downloaded = subprocess.run(
                [*cli, "download", recording, str(destination)], capture_output=True, text=True, check=True
            )
            self.assertEqual(downloaded.stdout.strip(), str(destination))
            self.assertEqual(destination.read_bytes(), b"fake recording data")
            duplicate = subprocess.run([*cli, "download", recording, str(destination)], capture_output=True)
            self.assertEqual(duplicate.returncode, 1)
            self.assertEqual(destination.read_bytes(), b"fake recording data")
            self.assertEqual(requests, [_LIVE, _LIST, _FILE])

    def test_empty_list_and_camera_status(self):
        routes = {_LIST: (200, {}, b"<List />"), _LIVE: (200, {}, b"<Function><Status>-1</Status></Function>")}
        with camera_server(routes) as (host, _):
            client = DashcamClient("v2-pro", host=host)
            self.assertEqual(client.list_recordings(), [])
            with self.assertRaisesRegex(CameraError, "statut '-1'"):
                client.stream_url()

    def test_truncated_download_leaves_no_file(self):
        routes = {_FILE: (200, {"Content-Length": "10"}, b"short")}
        with camera_server(routes) as (host, _), TemporaryDirectory() as directory:
            client = DashcamClient("v2-pro", host=host)
            folder = Path(directory)
            with self.assertRaisesRegex(CameraError, "incomplet"):
                client.download("DCIM/MOVIE/Scene 1.MP4", folder / "recording.mp4")
            self.assertEqual(list(folder.iterdir()), [])

    def test_download_on_volume_without_hard_links(self):
        routes = {_FILE: (200, {}, b"recording data")}
        with camera_server(routes) as (host, _), TemporaryDirectory() as directory:
            client = DashcamClient("v2-pro", host=host)
            destination = Path(directory) / "recording.mp4"
            unsupported = OSError(errno.EOPNOTSUPP, "hard links unavailable")
            with patch("dashcam_connector.client.os.link", side_effect=unsupported):
                self.assertEqual(client.download("DCIM/MOVIE/Scene 1.MP4", destination), destination)
            self.assertEqual(destination.read_bytes(), b"recording data")

    def test_redirect_is_not_followed(self):
        routes = {_LIST: (302, {"Location": "/other"}, b"")}
        with camera_server(routes) as (host, requests):
            with self.assertRaisesRegex(CameraError, "HTTP 302"):
                DashcamClient("v2-pro", host=host).list_recordings()
            self.assertEqual(requests, [_LIST])

    def test_unsafe_device_path_is_rejected(self):
        routes = {_LIST: (200, {}, b"<List><FilePath>A:/DCIM/../other</FilePath></List>")}
        with camera_server(routes) as (host, _):
            with self.assertRaisesRegex(CameraError, "Chemin d’enregistrement invalide"):
                DashcamClient("v2-pro", host=host).list_recordings()

    def test_doctype_is_rejected(self):
        routes = {_LIST: (200, {}, b"<!DOCTYPE List [<!ENTITY file 'A:/example.mp4'>]>"
                   b"<List><FilePath>&file;</FilePath></List>")}
        with camera_server(routes) as (host, _):
            with self.assertRaisesRegex(CameraError, "DTD"):
                DashcamClient("v2-pro", host=host).list_recordings()

    def test_mini_paginated_catalog_and_download(self):
        rear_events = _MINI_QUERY + "action=reardir&property=Event&format=all&"
        first_page = rear_events + "from=0&count=20"
        second_page = rear_events + "from=2&count=20"
        file_url = "/SD/Event/clip%20arriere.mp4"
        routes = {
            first_page: (200, {}, b"<Directory><amount>3</amount>"
                         b"<file><name>/SD/Event/clip 1.mp4</name></file>"
                         b"<file><name>/SD/Event/clip 2.mp4</name></file></Directory>"),
            second_page: (200, {}, b"<Directory><amount>3</amount>"
                          b"<file><name>/SD/Event/clip%20arriere.mp4</name></file></Directory>"),
            file_url: (200, {}, b"mini recording data"),
        }
        with camera_server(routes) as (host, requests), TemporaryDirectory() as directory:
            cli = [sys.executable, "-m", "dashcam_connector", "--profile", "v2-mini", "--host", host]
            listing = subprocess.run(
                [*cli, "list", "--channel", "rear", "--kind", "event"], capture_output=True, text=True, check=True
            )
            recordings = listing.stdout.splitlines()
            self.assertEqual(
                recordings, ["SD/Event/clip 1.mp4", "SD/Event/clip 2.mp4", "SD/Event/clip%20arriere.mp4"]
            )
            destination = Path(directory) / "enregistrement.mp4"
            subprocess.run([*cli, "download", recordings[-1], str(destination)], capture_output=True, check=True)
            self.assertEqual(destination.read_bytes(), b"mini recording data")
            self.assertEqual(requests, [first_page, second_page, file_url])

    def test_mini_stalled_catalog_is_reported(self):
        front_normal = _MINI_QUERY + "action=dir&property=Normal&format=all&"
        page = (200, {}, b"<Directory><amount>2</amount><file><name>/SD/clip.mp4</name></file></Directory>")
        routes = {front_normal + "from=0&count=20": page, front_normal + "from=1&count=20": page}
        with camera_server(routes) as (host, _):
            with self.assertRaisesRegex(CameraError, "ne progresse plus"):
                DashcamClient("v2-mini", host=host).list_recordings()

    def test_mini_direct_uses_channel_when_supported(self):
        routes = {_MINI_FIRMWARE: (200, {}, b"<Camera.menu.FWVersion>V2|000</Camera.menu.FWVersion>")}
        with camera_server(routes) as (host, requests):
            client = DashcamClient("v2-mini", host=host)
            self.assertEqual(client.stream_url(), "rtsp://127.0.0.1/liveRTSP/av4")
            self.assertEqual(client.stream_url(channel="rear"), "rtsp://127.0.0.1/liveRTSP/av5")
            self.assertEqual(requests, [_MINI_FIRMWARE, _MINI_FIRMWARE])

    def test_mini_direct_does_not_change_camera_mode(self):
        firmware = b"Camera.menu.FWVersion=V2|" + b"0" * 26 + b"1\n"
        with camera_server({_MINI_FIRMWARE: (200, {}, firmware)}) as (host, requests):
            with self.assertRaisesRegex(CameraError, "demande de sélectionner le canal"):
                DashcamClient("v2-mini", host=host).stream_url()
            self.assertEqual(requests, [_MINI_FIRMWARE])
