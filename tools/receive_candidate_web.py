"""Receive exact bytes from this candidate attempt's Linux Web producer."""
import argparse
from hashlib import sha256
from pathlib import Path
import re
import stat
import sys

from check_web_metadata import strict_members
from client_release import WEB_ZIP_LIMIT, check_web_members
from pack_web import check_path


def receive(source, output, expected):
    # Digest comes from the producer's job output, not the downloaded artifact.
    if not re.fullmatch(r"[0-9a-f]{64}", expected) or not 0 < check_path(source, stat.S_ISREG) <= WEB_ZIP_LIMIT:
        raise ValueError("invalid Web candidate input")
    with source.open("rb") as reader:
        data = reader.read(WEB_ZIP_LIMIT + 1)
    if len(data) > WEB_ZIP_LIMIT or sha256(data).hexdigest() != expected:
        raise ValueError("Web candidate digest differs")
    check_web_members(strict_members(data))
    # Pass the verified bytes through unchanged; no re-zip, filtering or overwrite.
    with output.open("xb") as writer:
        writer.write(data)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("sha256")
    args = parser.parse_args()
    try:
        receive(args.source, args.output, args.sha256)
    except (ValueError, OSError):
        print("Web candidate receipt blocked: verify the producer digest, ZIP and fresh output", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
