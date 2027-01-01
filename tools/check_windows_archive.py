"""Compare a just-built Windows portable ZIP with the complete local app-image.

No extraction, launch, MSI inspection, signing or certification of an untrusted archive.
"""
import argparse
import hashlib
from pathlib import Path
import re
import stat
import sys
import zipfile
import zlib

from client_release import check_archive_names, check_jvm_name

MAX_ENTRIES = 16384
MAX_BYTES = 2 << 30
BRIDGE_DLLS = ("runtime/bin/javaaccessbridge.dll", "runtime/bin/windowsaccessbridge-64.dll")
ACCESSIBILITY_PAYLOAD = ("runtime/release", "runtime/lib/modules", *BRIDGE_DLLS)
REQUIRED = {"vade-ui.exe", "app/vade-ui.cfg", "runtime/bin/server/jvm.dll", *ACCESSIBILITY_PAYLOAD}


def accessibility_sizes(root):
    """Check the just-built Windows jlink image without using the runner's JVM or loading a DLL."""
    sizes = {name: inspect_path(root / name, stat.S_ISREG) for name in ACCESSIBILITY_PAYLOAD}
    if any(size == 0 for size in sizes.values()) or sizes["runtime/release"] > 64 * 1024:
        raise ValueError("invalid Windows accessibility runtime payload")
    release = (root / "runtime/release").read_text(encoding="utf-8")
    modules = [line for line in release.splitlines() if line.startswith("MODULES=")]
    match = re.fullmatch(r'MODULES="([^"]+)"', modules[0]) if len(modules) == 1 else None
    if not match or "jdk.accessibility" not in match[1].split():
        raise ValueError("Windows runtime omits jdk.accessibility")
    for name in BRIDGE_DLLS:
        with (root / name).open("rb") as dll:
            header = dll.read(64)
            offset = int.from_bytes(header[60:64], "little")
            if len(header) != 64 or header[:2] != b"MZ" or not 64 <= offset <= 1024 * 1024:
                raise ValueError("invalid Windows Java Access Bridge DLL")
            dll.seek(offset)
            if dll.read(6) != b"PE\0\0\x64\x86":
                raise ValueError("expected x64 Windows Java Access Bridge DLL")
    return sizes


def inspect_path(path, kind):
    info = path.lstat()
    if (not kind(info.st_mode) or
            getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT):
        raise ValueError("expected ordinary files and directories")
    return info.st_size


def inventory(root):
    """Local build paths are authoritative. ZIP member names never become filesystem paths."""
    inspect_path(root, stat.S_ISDIR)
    files, directories = {}, set()
    todo = [root]
    total = 0
    seen = set()
    while todo:
        for path in todo.pop().iterdir():
            name = path.relative_to(root).as_posix()
            folded = name.casefold()
            if (len(seen) >= MAX_ENTRIES or folded in seen or path.name.endswith((" ", "."))
                    or any(c in path.name for c in '\\:<>"/|?*') or any(ord(c) < 32 for c in path.name)):
                raise ValueError("ambiguous Windows build path")
            seen.add(folded)
            if stat.S_ISDIR(path.lstat().st_mode):
                inspect_path(path, stat.S_ISDIR)
                directories.add(name)
                todo.append(path)
            else:
                check_jvm_name(name)
                size = inspect_path(path, stat.S_ISREG)
                total += size
                if total > MAX_BYTES:
                    raise ValueError("portable build exceeds the candidate limit")
                files[name] = (path, size)
    if any(key not in files or not files[key][1] for key in REQUIRED):
        raise ValueError("incomplete Windows launcher or runtime")
    return files, directories


def verify(root, archive, generated):
    if (generated / "host").read_text(encoding="utf-8") != "win32-x86-64/vade_protocol.dll":
        raise ValueError("expected the Windows x64 Noise build")
    files, directories = inventory(root)
    accessibility_sizes(root)
    inspect_path(archive, stat.S_ISREG)
    check_archive_names(archive)  # same bounded metadata and diagnostics policy as promotion
    with zipfile.ZipFile(archive) as package:
        for entry in package.infolist():
            name = entry.orig_filename.replace("\\", "/")
            kind = stat.S_IFMT(entry.external_attr >> 16) if entry.create_system == 3 else 0
            if entry.flag_bits & 1 or entry.compress_type not in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED):
                raise ValueError("unexpected compression or encryption")
            if name.endswith("/"):
                if kind not in (0, stat.S_IFDIR) or entry.file_size or name[:-1] not in directories:
                    raise ValueError("unexpected portable directory")
                directories.remove(name[:-1])
                continue
            if kind not in (0, stat.S_IFREG) or name not in files:
                raise ValueError("unexpected portable file or duplicate")
            path, size = files.pop(name)
            if entry.file_size != size:
                raise ValueError("portable file size changed")
            with package.open(entry) as shipped, path.open("rb") as built:
                if hashlib.file_digest(shipped, "sha256").digest() != hashlib.file_digest(built, "sha256").digest():
                    raise ValueError("portable bytes differ from the app-image")
    if files:
        raise ValueError("portable file missing")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("app", type=Path)
    parser.add_argument("archive", type=Path)
    args = parser.parse_args(argv)
    try:
        verify(args.app, args.archive, Path(__file__).resolve().parents[1] / "composeApp/.noise")
    except (OSError, ValueError, RuntimeError, zipfile.BadZipFile, zlib.error):
        print("Windows portable ZIP check failed. Verify the build and the archive.", file=sys.stderr)
        return 2
    print("Windows portable files match the local image. MSI and installed runtime not tested.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
