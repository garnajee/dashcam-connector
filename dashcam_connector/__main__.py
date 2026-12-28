"""Interface en ligne de commande du connecteur dashcam."""

import argparse
import sys
from collections.abc import Sequence
from pathlib import Path

from .client import CameraError, DashcamClient, PROFILES


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="python3 -m dashcam_connector",
        description="Accéder au flux et aux enregistrements d'une dashcam locale.",
    )
    parser.add_argument(
        "--profile", choices=sorted(PROFILES), required=True, help="profil de la dashcam"
    )
    parser.add_argument("--host", help="adresse locale de la dashcam et port HTTP facultatif")
    parser.add_argument(
        "--timeout",
        type=float,
        default=10.0,
        metavar="SECONDES",
        help="délai réseau en secondes (par défaut %(default)s)",
    )

    actions = parser.add_subparsers(dest="action", required=True)
    stream = actions.add_parser("stream", help="afficher l'URL du flux vidéo")
    stream.add_argument(
        "--channel", choices=("front", "rear"), help="canal de la caméra (V2 Mini)"
    )
    list_action = actions.add_parser("list", help="lister les enregistrements")
    list_action.add_argument(
        "--channel", choices=("front", "rear"), help="canal de la caméra (V2 Mini)"
    )
    list_action.add_argument(
        "--kind", choices=("normal", "event", "photo"), help="type d'enregistrement (V2 Mini)"
    )
    download = actions.add_parser("download", help="télécharger un enregistrement")
    download.add_argument("name", metavar="CHEMIN", help="chemin affiché par la commande list")
    download.add_argument(
        "destination", metavar="DESTINATION", type=Path, help="chemin du fichier à créer"
    )
    return parser


def main(argv: Sequence[str] | None = None) -> int:
    """Exécute la commande et retourne son code de sortie."""
    parser = _build_parser()
    args = parser.parse_args(argv)

    try:
        client = DashcamClient(args.profile, host=args.host, timeout=args.timeout)
        if args.action == "stream":
            if args.channel is None:
                print(client.stream_url())
            else:
                print(client.stream_url(channel=args.channel))
        elif args.action == "list":
            for name in client.list_recordings(channel=args.channel, kind=args.kind):
                print(name)
        else:
            print(client.download(args.name, args.destination))
    except CameraError as error:
        print(f"{parser.prog}: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
