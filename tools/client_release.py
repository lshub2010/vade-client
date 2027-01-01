"""Bind a reviewed set of four release assets to a client checkout and Core gitlink."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import stat
import struct
import subprocess
import zipfile

SUFFIXES = ("android.apk", "web.zip", "windows-x64.zip", "windows-x64.msi")
MAP_DIRECTIVE = re.compile(rb"/[/*]\s*[#@]\s*sourceMappingURL\s*=")
WEB_ZIP_LIMIT = 32 << 20
WEB_MEMBER_LIMIT = 16 << 20
WEB_DECODED_LIMIT = 32 << 20
WEB_DIRECTORY_LIMIT = 64 << 10
WEB_ENTRY_LIMIT = 128
ZIP_END = struct.Struct("<4s4H2IH")
ZIP_CENTRAL_HEADER = struct.Struct("<4s6H3I5H2I")


def check_wasm_map(data):
    """Check section names, not runtime strings in imports, code or data."""
    def u32(offset, limit):
        value = 0
        for shift in range(0, 35, 7):
            if offset >= limit:
                break
            byte = data[offset]
            offset += 1
            value |= (byte & 127) << shift
            if byte < 128 and value < 2**32:
                return value, offset
        raise ValueError("invalid Wasm section length")

    if not data.startswith(b"\0asm\x01\0\0\0"):
        raise ValueError("expected a Wasm module")
    offset = 8
    while offset < len(data):
        section = data[offset]
        size, start = u32(offset + 1, len(data))
        offset = start + size
        if offset > len(data):
            raise ValueError("truncated Wasm section")
        if section == 0:
            length, start = u32(start, offset)
            if start + length > offset:
                raise ValueError("truncated Wasm custom section name")
            if data[start:start + length] == b"sourceMappingURL":
                raise ValueError("production Wasm links a source map")


def web_directory(stream, *, expected_count=None):
    """Bound classic ZIP directory bytes and records before invoking ZipFile."""
    length = stream.seek(0, 2)
    if not ZIP_END.size <= length <= WEB_ZIP_LIMIT:
        raise ValueError("unexpected Web ZIP size")
    start = max(0, length - ZIP_END.size - 65535)
    stream.seek(start)
    tail = stream.read(length - start)
    marker = b"PK\x05\x06"
    index = len(tail) - ZIP_END.size
    if tail[index:index + 4] != marker or tail[-2:] != b"\0\0":
        index = tail.rfind(marker)
    if not 0 <= index <= len(tail) - ZIP_END.size:
        raise ValueError("missing Web ZIP directory")
    _, disk, directory_disk, here, count, size, offset, comment = ZIP_END.unpack_from(tail, index)
    end = start + index
    if end >= 20:
        stream.seek(end - 20)
        if stream.read(4) == b"PK\x06\x07":
            raise ValueError("Web ZIP64 not supported")
    if (disk != 0 or directory_disk != 0 or here != count or not 0 < count <= WEB_ENTRY_LIMIT
            or expected_count is not None and (count != expected_count or comment)
            or index + ZIP_END.size + comment != len(tail) or offset + size != end
            or not ZIP_CENTRAL_HEADER.size * count <= size <= WEB_DIRECTORY_LIMIT):
        raise ValueError("unsupported Web ZIP directory")
    cursor = offset
    for _ in range(count):
        if cursor + ZIP_CENTRAL_HEADER.size > end:
            raise ValueError("truncated Web ZIP directory entry")
        stream.seek(cursor)
        header = ZIP_CENTRAL_HEADER.unpack(stream.read(ZIP_CENTRAL_HEADER.size))
        if header[0] != b"PK\x01\x02":
            raise ValueError("invalid Web ZIP directory entry")
        cursor += ZIP_CENTRAL_HEADER.size + sum(header[10:13])
    if cursor != end:
        raise ValueError("unexpected Web ZIP directory bytes")
    return offset, end


def check_web_members(members):
    """Map/notice checks shared by both readers, on their decoded payloads."""
    required = {"index.html", "composeApp.js", "composeApp.js.LICENSE.txt", "fonts/OFL-VadeSansSC.txt"}
    has_wasm = False
    for name, data in members:
        if data:
            required.discard(name)
        if name.lower().endswith((".map", ".map.gz", ".map.br")):
            raise ValueError("production Web ZIP contains a source map")
        suffix = Path(name).suffix.lower()
        if suffix == ".wasm":
            check_wasm_map(data)
            has_wasm = True
        elif suffix in {".js", ".mjs", ".cjs", ".css", ".html"} and MAP_DIRECTIVE.search(data):
            raise ValueError("production Web asset links a source map")
    if required or not has_wasm:
        raise ValueError("missing Web entry, Wasm or third-party notice")


def check_web_zip(path):
    """Compatible map/notice-only reader; no source-label approval or ZIP rewriting."""
    with path.open("rb") as stream:
        web_directory(stream)
        with zipfile.ZipFile(stream) as archive:
            entries = archive.infolist()
            if (any(not 0 <= m.file_size <= WEB_MEMBER_LIMIT for m in entries)
                    or sum(m.file_size for m in entries) > WEB_DECODED_LIMIT):
                raise ValueError("oversized Web ZIP member")

            def payloads():
                for entry in entries:
                    if entry.is_dir():
                        continue
                    if (entry.flag_bits & 1 or entry.compress_type not in (0, 8)
                            or stat.S_IFMT(entry.external_attr >> 16) not in (0, stat.S_IFREG)):
                        raise ValueError("unsupported Web ZIP member")
                    name = entry.filename.replace("\\", "/")
                    # Request a bounded amount from the decoder; the old map/notice
                    # reader intentionally still accepts ordinary descriptor/extrafield ZIPs.
                    with archive.open(entry) as reader:
                        data = reader.read(entry.file_size + 1)
                    if len(data) != entry.file_size:
                        raise ValueError("Web ZIP member size differs")
                    yield name, data

            check_web_members(payloads())


def sha256(path):
    with path.open("rb") as handle:
        return hashlib.file_digest(handle, "sha256").hexdigest()


def identity(version, tag, client, core, run_id):
    is_beta = re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+-beta(?:\.[0-9]+)?", version)
    if (version != "0.10.0" and not is_beta) or tag != "v" + version:
        raise ValueError("tag must match the project's reviewed version")
    if not all(re.fullmatch("[a-f0-9]{40}", value) for value in (client, core)):
        raise ValueError("expected full client and Core commit IDs")
    if not re.fullmatch("[1-9][0-9]*", run_id):
        raise ValueError("expected the numeric candidate workflow run ID")
    return dict(tag=tag, client=client, core=core, run_id=run_id)


def manifest(directory, inputs, *, expected=None):
    prefix = "vade-ui-" + inputs["tag"][1:] + "-"
    output = directory / (prefix + "manifest.json")
    names = {prefix + suffix for suffix in SUFFIXES}
    allowed = names if expected is None else names | {output.name}
    if not directory.is_dir() or directory.is_symlink() or {p.name for p in directory.iterdir()} != allowed:
        raise ValueError("expected the exact four client assets and, for promotion, the manifest")
    for path in directory.iterdir():
        if path.is_symlink() or not path.is_file() or not path.stat().st_size:
            raise ValueError(f"invalid asset: {path.name}")
    files = {name: sha256(directory / name) for name in names}
    payload = json.dumps(dict(inputs, files=files), sort_keys=True, separators=(",", ":")).encode() + b"\n"
    checksum = hashlib.sha256(payload).hexdigest()
    if expected is not None and (expected != checksum or output.stat().st_size != len(payload)
                                 or output.read_bytes() != payload):
        raise ValueError("the reviewed digest, source revisions, run ID or asset bytes do not match")
    for suffix in ("android.apk", "web.zip", "windows-x64.zip"):
        check_archive_names(directory / (prefix + suffix))
    check_web_zip(directory / (prefix + "web.zip"))
    if expected is None:
        with output.open("xb") as writer:
            writer.write(payload)
    return checksum


def git(*args):
    return subprocess.check_output(["git", *args], text=True).strip()


JVM_DIAGNOSTIC = re.compile(
    r"hs_err_pid[0-9]+\.(?:log|mdmp)|replay_pid[0-9]+\.log|java_pid[0-9]+\.hprof(?:\.gz)?(?:\.[0-9]+)?",
    re.IGNORECASE | re.ASCII,
)


def check_jvm_name(path):
    # Never print the offending path, which can itself contain private information.
    name = path.replace("\\", "/").rsplit("/", 1)[-1].rstrip(" .")
    if JVM_DIAGNOSTIC.fullmatch(name):
        raise ValueError("release contains a JVM diagnostic file")


def check_release_sources():
    """Check the client's tagged source and index, not untracked local files."""
    for args in (("ls-tree", "-rz", "--name-only", "--full-tree", "HEAD"),
                 ("ls-files", "--cached", "-z", "--full-name", "--", ":/")):
        names = subprocess.check_output(["git", *args])
        for name in names.split(b"\0"):
            check_jvm_name(name.decode("utf-8", "surrogateescape"))


class _ZipMetadata(io.FileIO):
    """Bound ZipFile's reads, including its directory allocation, before parsing names."""
    remaining = 2 << 20

    def read(self, size=-1):
        if size > self.remaining:
            raise ValueError("oversized ZIP metadata")
        data = super().read(self.remaining + 1 if size < 0 else size)
        self.remaining -= len(data)
        if self.remaining < 0:
            raise ValueError("oversized ZIP metadata")
        return data


def check_archive_names(path):
    """Top-level ZIP central-directory names only. No extraction or nested archive scan."""
    try:
        with _ZipMetadata(path) as stream, zipfile.ZipFile(stream) as archive:
            if len(archive.infolist()) > 16384:
                raise ValueError("too many ZIP entries")
            for entry in archive.infolist():
                if "\0" in entry.orig_filename:
                    raise ValueError("ambiguous ZIP member name")
                check_jvm_name(entry.orig_filename)
    except (zipfile.BadZipFile, UnicodeError, NotImplementedError, OverflowError):
        raise ValueError("invalid ZIP metadata") from None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=["create", "verify"])
    parser.add_argument("--tag", required=True)
    parser.add_argument("--run", required=True)
    parser.add_argument("--client", required=True)
    parser.add_argument("--sha256")
    parser.add_argument("directory", type=Path)
    args = parser.parse_args()
    if (args.mode == "verify") != (args.sha256 is not None):
        parser.error("only verify requires --sha256")
    versions = re.findall(r"^vadeVersion=(\S+)$", git("show", "HEAD:gradle.properties"), flags=re.MULTILINE)
    if len(versions) != 1:
        parser.error("missing or ambiguous release version")
    data = identity(versions[0], args.tag, args.client, git("rev-parse", "HEAD:contracts/vade"), args.run)
    if git("rev-parse", "HEAD") != args.client:
        parser.error("workflow checkout differs from the candidate")
    if args.mode == "verify" and git("rev-parse", f"refs/tags/{args.tag}^{{commit}}") != args.client:
        parser.error("release tag and workflow checkout differ")
    if not git("ls-tree", "HEAD", "--", "contracts/vade").startswith("160000 commit "):
        parser.error("contracts/vade must be a Core gitlink")
    if git("-C", "contracts/vade", "rev-parse", "HEAD") != data["core"]:
        parser.error("Core checkout and client gitlink differ")
    check_release_sources()
    print(manifest(args.directory, data, expected=args.sha256))


if __name__ == "__main__":
    main()
