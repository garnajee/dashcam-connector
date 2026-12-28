"""Read-only client for local Baseus dashcam HTTP interfaces."""

from collections.abc import Iterator
from contextlib import contextmanager
import errno
from http.client import HTTPConnection, HTTPException, HTTPResponse
import math
import os
from pathlib import Path
import re
from shutil import copyfileobj
from tempfile import NamedTemporaryFile
from urllib.parse import quote, unquote, urlencode, urlsplit
from xml.etree import ElementTree


_XML_LIMIT = 32 * 1024 * 1024
_COPY_CHUNK = 256 * 1024
_ONEED_PAGE_SIZE = 20
_ONEED_CHANNELS = {"front": ("dir", "av4"), "rear": ("reardir", "av5")}
_ONEED_FILE_TYPES = {"normal": "Normal", "event": "Event", "photo": "Photo"}
_ONEED_VERSION = "Camera.menu.FWVersion"


class CameraError(Exception):
    """The camera or the local destination could not complete an operation."""


PROFILES = {"v2-pro": "192.168.1.254", "v2-mini": "192.168.1.1"}


class _CameraXML(ElementTree.TreeBuilder):
    def doctype(self, name: str, public_id: str | None, system_id: str | None) -> None:
        raise CameraError("La réponse XML de la caméra contient un DTD.")


def _parse_xml(body: bytes) -> ElementTree.Element:
    try:
        parser = ElementTree.XMLParser(target=_CameraXML())
        return ElementTree.fromstring(body, parser=parser)
    except (ElementTree.ParseError, LookupError, ValueError) as exc:
        raise CameraError(f"La caméra a envoyé une réponse XML invalide ({exc}).") from exc


def _oneed_firmware(body: bytes) -> str:
    head = body.removeprefix(b"\xef\xbb\xbf").lstrip()
    if head.startswith((b"<", b"\xfe\xff", b"\xff\xfe")):
        root = _parse_xml(body)
        if not len(root):
            value = root.text or ""
        else:
            value = next(
                (node.text for node in root.iter() if node.text and node.tag.lower().endswith("fwversion")), ""
            )
    else:
        try:
            lines = body.decode("utf-8-sig").splitlines()
        except UnicodeDecodeError as exc:
            raise CameraError("La caméra a renvoyé une version de micrologiciel illisible.") from exc
        parts = (line.partition("=") for line in lines)
        values = {key.casefold(): value for key, separator, value in parts if separator}
        value = values.get(_ONEED_VERSION.casefold(), "")
    if not value.strip():
        raise CameraError("Le V2 Mini n’a fourni aucune version de micrologiciel.")
    return value.strip()


def _recording_path(value: str) -> str:
    path = re.sub(r"^[A-Za-z]:", "", value.replace("\\", "/"))
    path = path.removeprefix("/")
    if any(segment in {"", ".", ".."} for segment in path.split("/")) or any(
        character == ":" or not character.isprintable() for character in path
    ):
        raise CameraError(f"Chemin d’enregistrement invalide ({value!r}).")
    return path


def _publish_download(temporary: Path, destination: Path) -> None:
    try:
        os.link(temporary, destination)
    except OSError as exc:
        if exc.errno not in {errno.ENOSYS, errno.ENOTSUP, errno.EOPNOTSUPP, errno.EPERM}:
            raise
    else:
        return

    with temporary.open("rb") as source:
        target = open(destination, "xb", opener=lambda path, flags: os.open(path, flags, 0o600))
        try:
            with target:
                copyfileobj(source, target, _COPY_CHUNK)
        except BaseException:
            destination.unlink(missing_ok=True)
            raise


class DashcamClient:
    """Connect to a dashcam whose Wi-Fi network the caller has joined."""

    def __init__(self, profile: str, host: str | None = None, timeout: float = 10.0):
        try:
            default_host = PROFILES[profile]
        except KeyError:
            raise CameraError(f"Profil de caméra inconnu ({profile!r}).") from None

        self._profile = profile
        self._authority = default_host if host is None else host
        try:
            if not self._authority or any(
                character.isspace() or not character.isprintable() or character in "/\\@?#%"
                for character in self._authority
            ):
                raise ValueError
            authority = urlsplit(f"//{self._authority}")
            self._host = authority.hostname
            self._port = 80 if authority.port is None else authority.port
            if not self._host or self._port == 0 or self._authority.endswith(":"):
                raise ValueError
        except ValueError:
            raise CameraError("Indiquez un hôte ou une adresse IP avec un port facultatif.") from None

        if not math.isfinite(timeout) or timeout <= 0:
            raise CameraError("Le délai doit être un nombre positif et fini.")
        self._timeout = timeout

    @contextmanager
    def _get(self, path: str) -> Iterator[HTTPResponse]:
        connection = HTTPConnection(self._host, self._port, timeout=self._timeout)
        try:
            connection.request("GET", path)
            with connection.getresponse() as response:
                if response.status != 200:
                    raise CameraError(f"La caméra a répondu HTTP {response.status}.")
                yield response
        except (HTTPException, OSError) as exc:
            raise CameraError(f"Échange HTTP avec {self._authority} interrompu ({exc}).") from exc
        finally:
            connection.close()

    def _command_body(self, path: str) -> bytes:
        with self._get(path) as response:
            if response.length is not None and response.length > _XML_LIMIT:
                raise CameraError("La réponse de la caméra dépasse 32 Mio.")
            body = response.read(_XML_LIMIT + 1)
        if len(body) > _XML_LIMIT:
            raise CameraError("La réponse de la caméra dépasse 32 Mio.")
        return body

    def _oneed_command(self, **parameters: str | int) -> bytes:
        return self._command_body("/cgi-bin/Config.cgi?" + urlencode(parameters))

    def _oneed_channel(self, channel: str | None) -> tuple[str, str]:
        if channel is None:
            return _ONEED_CHANNELS["front"]
        try:
            return _ONEED_CHANNELS[channel]
        except KeyError:
            raise CameraError(f"Canal de caméra inconnu ({channel!r}).") from None

    def stream_url(self, *, channel: str | None = None) -> str:
        """Return the RTSP address for the camera's live stream."""
        if self._profile == "v2-mini":
            _, stream_path = self._oneed_channel(channel)
            firmware = _oneed_firmware(self._oneed_command(action="get", property=_ONEED_VERSION))
            capabilities = re.split(r"[@|$]", firmware)[-1]
            if len(capabilities) > 26 and capabilities[26] != "0":
                raise CameraError("Ce micrologiciel demande de sélectionner le canal sur la caméra avant le direct.")
            rtsp_host = f"[{self._host}]" if ":" in self._host else self._host
            return f"rtsp://{rtsp_host}/liveRTSP/{stream_path}"

        if channel is not None:
            raise CameraError("Le choix du canal de direct est disponible avec le profil v2-mini.")
        root = _parse_xml(self._command_body("/?custom=1&cmd=2019"))
        status = root.findtext("{*}Status")
        if status is not None and status.strip() != "0":
            raise CameraError(f"La caméra a refusé la commande de direct (statut {status.strip()!r}).")
        url = (root.findtext("{*}MovieLiveViewLink") or "").strip()
        try:
            stream = urlsplit(url)
            if (
                stream.scheme not in {"rtsp", "rtsps"}
                or not stream.hostname
                or stream.port == 0
                or any(character.isspace() or not character.isprintable() for character in url)
            ):
                raise ValueError
        except ValueError:
            raise CameraError("La caméra n’a fourni aucune adresse RTSP valide.") from None
        return url

    def list_recordings(self, *, channel: str | None = None, kind: str | None = None) -> list[str]:
        """Return normalized camera paths accepted by :meth:`download`."""
        if self._profile == "v2-mini":
            action, _ = self._oneed_channel(channel)
            try:
                category = _ONEED_FILE_TYPES["normal" if kind is None else kind]
            except KeyError:
                raise CameraError(f"Catégorie d’enregistrement inconnue ({kind!r}).") from None
            return self._list_oneed(action, category)

        if channel is not None or kind is not None:
            raise CameraError("Les filtres du catalogue sont disponibles avec le profil v2-mini.")
        root = _parse_xml(self._command_body("/?custom=1&cmd=3015"))
        paths = (_recording_path(text) for element in root.iterfind(".//{*}FilePath") if (text := element.text))
        return list(dict.fromkeys(paths))

    def _list_oneed(self, action: str, category: str) -> list[str]:
        index = 0
        recordings: dict[str, None] = {}
        while True:
            parameters = {
                "action": action, "property": category, "format": "all", "from": index, "count": _ONEED_PAGE_SIZE,
            }
            root = _parse_xml(self._oneed_command(**parameters))
            try:
                amount = int(root.findtext("{*}amount", "-1"))
            except ValueError as exc:
                raise CameraError("Le V2 Mini a renvoyé un total de fichiers invalide.") from exc

            files = root.findall("{*}file")
            if amount < 0 and not files and root.find("{*}amount") is None:
                raise CameraError("La réponse du V2 Mini ne contient pas de catalogue.")
            paths = [_recording_path(name) for file in files if (name := file.findtext("{*}name"))]
            if len(paths) != len(files):
                raise CameraError("Un enregistrement du V2 Mini est dépourvu de chemin.")

            index += len(paths)
            previous_size = len(recordings)
            recordings.update(dict.fromkeys(paths))
            if paths and len(recordings) == previous_size:
                raise CameraError("Le catalogue du V2 Mini ne progresse plus.")
            if index >= amount >= 0 or (amount < 0 and len(paths) < _ONEED_PAGE_SIZE):
                return list(recordings)
            if not paths:
                raise CameraError("Le catalogue du V2 Mini ne progresse plus.")

    def download(self, name: str, destination: Path) -> Path:
        """Download a camera path into a new local file."""
        if self._profile == "v2-mini":
            try:
                name = unquote(name, errors="strict")
            except UnicodeDecodeError as exc:
                raise CameraError("Le chemin du V2 Mini contient un encodage illisible.") from exc
        url_path = "/" + quote(_recording_path(name), safe="/")
        destination = Path(destination)
        if os.path.lexists(destination):
            raise CameraError(f"Le fichier de destination existe déjà ({destination}).")

        temporary = None
        try:
            with NamedTemporaryFile(dir=destination.parent, prefix=".dashcam-", delete=False) as output:
                temporary = Path(output.name)
                with self._get(url_path) as response:
                    if response.headers.get_content_type() in {"text/html", "text/xml", "application/xml"}:
                        raise CameraError("La caméra a renvoyé un document au lieu de l’enregistrement.")
                    expected_length = response.length
                    while chunk := response.read(_COPY_CHUNK):
                        try:
                            output.write(chunk)
                        except OSError as exc:
                            raise CameraError(f"Écriture du fichier impossible ({exc}).") from exc
                size = output.tell()
                if size == 0 or (expected_length is not None and size != expected_length):
                    raise CameraError("La caméra a envoyé un enregistrement vide ou incomplet.")
            _publish_download(temporary, destination)
        except FileExistsError:
            raise CameraError(f"Le fichier de destination existe déjà ({destination}).") from None
        except OSError as exc:
            raise CameraError(f"Impossible de créer {destination} ({exc}).") from exc
        finally:
            if temporary is not None:
                temporary.unlink(missing_ok=True)
        return destination
