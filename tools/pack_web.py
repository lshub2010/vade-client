"""Write an exact Web production ZIP for separate, candidate-specific review."""
import argparse
import io
from pathlib import Path
import re
import stat
import sys
import zipfile

from check_web_metadata import ASSETS, strict_members
from client_release import WEB_DECODED_LIMIT, WEB_MEMBER_LIMIT, WEB_ZIP_LIMIT, check_web_members


# Previously reviewed Gradle layout (no payload bytes in these namespaces).
EMPTY_NAMESPACES = frozenset({
    "vade_ui.composeapp.generated.resources",
    "vade_ui.core.generated.resources",
    "top.yukonga.miuix.kmp.miuix_core.generated.resources",
    "top.yukonga.miuix.kmp.miuix_icons_symbol.generated.resources",
    "top.yukonga.miuix.kmp.miuix_material.generated.resources",
    "top.yukonga.miuix.kmp.miuix_squircle.generated.resources",
    "top.yukonga.miuix.kmp.miuix_ui.generated.resources",
})

# Full cold-build layout. These eight dependency resource ZIPs each contain
# just composeResources/ and one empty namespace, with no regular files.
COLD_EMPTY_NAMESPACES = EMPTY_NAMESPACES | {
    "com.composables.icons_tabler_cmp.generated.resources",
    "com.composables.icons_tabler_filled_cmp.generated.resources",
    "com.composables.icons_tabler_outline_cmp.generated.resources",
    "glass.backdrop.generated.resources",
    "haze_root.haze.generated.resources",
    "haze_root.haze_blur.generated.resources",
    "haze_root.haze_utils.generated.resources",
    "shapes.shapes.generated.resources",
}


def check_path(path, kind):
    info = path.lstat()
    # Junctions, including Windows directory links, are not ordinary directories.
    if (not kind(info.st_mode) or
            getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT):
        raise ValueError("expected ordinary production files and directories")
    return info.st_size


def check_empty_namespaces(directory):
    check_path(directory, stat.S_ISDIR)
    seen = set()
    for child in directory.iterdir():
        if child.name not in COLD_EMPTY_NAMESPACES or child.name in seen:
            raise ValueError("unexpected Compose resource namespace")
        check_path(child, stat.S_ISDIR)
        if next(child.iterdir(), None) is not None:
            raise ValueError("unexpected Compose resource content")
        seen.add(child.name)
    if seen not in (EMPTY_NAMESPACES, COLD_EMPTY_NAMESPACES):
        raise ValueError("incomplete Compose resource layout")


def production_files(root):
    """Read one completed build, never glob away leftover or hidden assets."""
    check_path(root, stat.S_ISDIR)
    files = {}
    total = 0
    for directory in (root, root / "fonts"):
        check_path(directory, stat.S_ISDIR)
        for entry in directory.iterdir():
            name = entry.relative_to(root).as_posix()
            if name == "fonts":
                continue
            if name == "composeResources":
                check_empty_namespaces(entry)
                continue
            if (name not in ASSETS and not re.fullmatch(r"[0-9a-f]{20}\.wasm", name)
                    or len(files) >= len(ASSETS) + 2):
                raise ValueError("unexpected production asset")
            size = check_path(entry, stat.S_ISREG)
            total += size
            if not 0 < size <= WEB_MEMBER_LIMIT or total > WEB_DECODED_LIMIT:
                raise ValueError("unexpected production asset size")
            with entry.open("rb") as stream:
                body = stream.read(size + 1)
            if len(body) != size:
                raise ValueError("production asset changed during packaging")
            files[name] = body
    if len(files) != len(ASSETS) + 2 or not ASSETS <= files.keys():
        raise ValueError("incomplete production output")
    return files


def pack(root, output):
    """Use a seekable, plain ZIP. Never rewrite a loader, Wasm binary or notice."""
    files = production_files(root)
    check_web_members(files.items())
    data = io.BytesIO()
    with zipfile.ZipFile(data, "w", allowZip64=False) as archive:
        for name in sorted(files):
            info = zipfile.ZipInfo(name)  # 1980-01-01, independent of source mtimes.
            info.create_system = 3
            info.external_attr = (stat.S_IFREG | 0o644) << 16
            archive.writestr(info, files[name], compress_type=zipfile.ZIP_DEFLATED)
    if data.tell() > WEB_ZIP_LIMIT or dict(strict_members(data.getvalue())) != files:
        raise ValueError("Web ZIP failed exact payload round trip")
    # The workflow uses a fresh output path. Never replace an earlier candidate.
    with output.open("xb") as stream:
        stream.write(data.getbuffer())


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("production_directory", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args(argv)
    try:
        pack(args.production_directory, args.output)
    except (OSError, ValueError, zipfile.LargeZipFile):
        print("Web packaging blocked: check the production files and fresh output path", file=sys.stderr)
        return 2
    print("Web ZIP contents verified. Independent label review and runtime tests still required.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
