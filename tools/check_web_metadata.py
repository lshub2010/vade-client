"""Offline review of one Web ZIP's Kotlin source labels. Never grants publication."""
import argparse
from collections import Counter
from hashlib import sha256
from io import BytesIO
import json
import lzma
from pathlib import Path
import re
import stat
import struct
import sys
from urllib.parse import unquote_to_bytes
import zipfile
import zlib

from client_release import (
    WEB_DECODED_LIMIT, WEB_MEMBER_LIMIT, WEB_ZIP_LIMIT, ZIP_CENTRAL_HEADER,
    check_web_members, web_directory,
)


CATALOG = "bbb29e6f18ac8e757969494be2012ec83e9f5e05f02fe213efd2b4c8fafa0870"
ASSETS = {
    "index.html", "composeApp.js", "composeApp.js.LICENSE.txt", "workspace.js",
    "workspace.css", "vade-mark.svg", "fonts/OFL-VadeSansSC.txt",
    "fonts/README.md", "fonts/vade-sans-sc.woff2",
}
LABEL = re.compile(rb"\[ File '<([^<>']{1,160})>((?:[A-Za-z]:)?/[^'\x00\r\n]{1,1024}\.kt)' <- ")
PRIVATE = (
    b"/workspace/", b"/home/", b"/users/", b"/.ssh/", b"/.aws/", b"/.codex/",
    b"/private/var/", b"/mnt/", b"/appdata/", b"/documents and settings/",
    b"/var/folders/", b"/root/", b"/tmp/", b"/opt/", b"/buildagent/", b"file:/",
)
MIB = 1 << 20
CHUNK = 64 << 10
LOCAL_HEADER = struct.Struct("<4s5H3I2H")


class Blocked(ValueError):
    """Only fixed, public messages; never report an untrusted name or path."""


def require(ok, reason):
    if not ok:
        raise Blocked(reason)


def digest(data):
    return sha256(data).hexdigest()


def read(path, limit):
    require(not path.is_symlink() and path.is_file(), "expected regular input")
    with path.open("rb") as stream:
        raw = stream.read(limit + 1)
    require(0 < len(raw) <= limit, "unexpected input size")
    return raw


def catalog():
    raw = read(Path(__file__).with_name("web_labels.json"), MIB).replace(b"\r\n", b"\n")
    require(digest(raw) == CATALOG, "unreviewed supplier catalog")
    return json.loads(raw)


def pinned_members(archive, prefix=""):
    """The archive itself must have passed the immutable supplier hash pin."""
    entries = [m for m in archive.infolist() if m.filename.startswith(prefix) and not m.is_dir()]
    require(len(entries) <= 2048 and len({m.filename for m in entries}) == len(entries)
            and sum(m.file_size for m in entries) <= 24 * MIB, "supplier member budget differs")
    for entry in entries:
        require(entry.file_size <= 8 * MIB, "supplier member exceeds budget")
        with archive.open(entry) as reader:
            body = reader.read(entry.file_size + 1)
        require(len(body) == entry.file_size, "supplier member size differs")
        yield entry.filename[len(prefix):], body


def suppliers(paths, kars, pins, labels):
    """Hash the original artifact before parsing its pinned, trusted bytes."""
    wanted = {}
    for key, raw in labels.items():
        wanted.setdefault(pins["vendor"][key]["klib"], set()).add(raw)
    require(len(paths) == len(wanted), "supplier set differs")
    transforms = pins["transforms"]
    require(len(kars) == len(transforms), "archive set differs")
    originals = {}
    for path in kars:
        raw = read(path, 16 * MIB)
        source = digest(raw)
        require(source in transforms.values() and source not in originals, "unreviewed archive")
        decoder = lzma.LZMADecompressor(format=lzma.FORMAT_XZ, memlimit=64 * MIB)
        data = decoder.decompress(raw, max_length=64 * MIB + 1)
        require(len(data) <= 64 * MIB and decoder.eof and not decoder.unused_data,
                "supplier archive not a bounded XZ stream")
        with zipfile.ZipFile(BytesIO(data)) as kar:
            originals[source] = {n: digest(body) for n, body in pinned_members(kar, "platform/wasmJs/")}
    for path in paths:
        data = read(path, 16 * MIB)
        key = digest(data)
        remaining = wanted.pop(key, None)
        require(remaining, "unknown or duplicate supplier")
        with zipfile.ZipFile(BytesIO(data)) as lib:
            hashes = {}
            for name, payload in pinned_members(lib):
                if key in transforms:
                    hashes[name] = digest(payload)
                remaining = {p for p in remaining if p not in payload}
                if not remaining and key not in transforms:
                    break
            if key in transforms:
                require(hashes == originals[transforms[key]], "supplier transform differs")
        require(not remaining, "label absent from pinned supplier")


def check_residual(data):
    """Known build roots and file symbols; not a general secret or PII detector."""
    data = data.lower()
    for _ in range(3):
        if b"%" in data:
            require(data.count(b"%") <= 250000, "excessive encoded metadata")
            data = unquote_to_bytes(data).lower()
        data = re.sub(rb"\\(?:u00|x)(?:2f|5c)", b"/", data).replace(b"\\", b"/")
    data = re.sub(rb"/+", b"/", data)
    require(not any(word in data for word in PRIVATE), "noncanonical build path")
    require(b"file '<" not in data and b".kt' <- " not in data, "unclassified file symbol")
    if b".kt" in data:
        require(not re.search(rb"(?<![\w.])(?:[a-z]:)?/(?:[\w+@.-]+/){1,40}[\w+.-]+\.kt\b", data),
                "unclassified Kotlin path")


def loader(raw, stage, pins):
    pattern = rb'_scriptName="file://' + re.escape(stage) + rb'(client/[^"\r\n]{1,256})"'
    match = re.search(pattern, raw)
    require(match and digest(match[1]) == pins["loader"], "unreviewed loader stage")
    raw = raw[:match.start()] + raw[match.end():]
    counts = {}
    for literal in (b'"/home/web_user"', b'"file://"'):
        counts[digest(literal)] = raw.count(literal)
        raw = raw.replace(literal, b"@")
    check_residual(raw)
    return counts


def imports(data):
    """Yield only immutable external-reference globals in Kotlin's string namespace.

    Deliberately support the production toolchain's subset, not a general validator.
    The other (graphics) module also imports memory, a table and numeric globals.
    """
    i, limit = 8, len(data)

    def take(n):
        nonlocal i
        require(i + n <= limit, "truncated Wasm metadata")
        i += n
        return data[i-n:i]

    def u32():
        n = 0
        for shift in range(0, 35, 7):
            c = take(1)[0]
            n |= (c & 127) << shift
            if c < 128 and n < 2**32:
                return n
        raise Blocked("invalid Wasm metadata length")

    require(data[:8] == b"\0asm\x01\0\0\0", "invalid Wasm header")
    seen = False
    while i < len(data):
        section = take(1)[0]
        size = u32()
        end = i + size
        require(end <= limit, "truncated Wasm section")
        if section != 2:
            i = end
            continue
        require(not seen, "duplicate Wasm import section")
        seen, limit = True, end
        n = u32()
        require(n <= 50000, "too many imports")
        for _ in range(n):
            namespace = take(u32())
            field = take(u32())
            kind = take(1)[0]
            if kind == 0:
                u32()
            elif kind in (1, 2):
                if kind == 1:
                    require(take(1) == b"\x70", "unsupported table")
                flag = u32()
                require(flag in (0, 1), "unsupported limits")
                u32()
                if flag:
                    u32()
            elif kind == 3:
                typ = take(1)
                if typ == b"\x64":
                    require(take(2) == b"\x6f\x00", "unsupported reference global")
                    if namespace == b"'":
                        yield i - len(field) - 4, field
                else:
                    require(typ == b"\x7f" and take(1)[0] <= 1, "unsupported numeric global")
            elif kind == 4:
                require(take(1) == b"\0", "unsupported tag")
                u32()
            else:
                raise Blocked("unknown import descriptor")
        require(i == end, "unexpected Wasm import bytes")
        limit = len(data)


def wasm(raw, stage, pins, labels):
    # Mask only exact matched spans on a private copy. Identical text elsewhere fails.
    residual = bytearray(raw)
    project, vendor = Counter(), Counter()
    fields = 0
    for base, field in imports(raw):
        for j, match in enumerate(LABEL.finditer(field)):
            fields += int(j == 0)
            owner, path = match.groups()
            if owner == b"vade-ui:composeApp":
                require(path.startswith(stage + b"client/"), "noncanonical project stage")
                key = digest(path[len(stage):])
                require(key in pins["project"], "unknown project suffix")
                project[key] += 1
            else:
                key = digest(path)
                expected = pins["vendor"].get(key)
                require(expected and digest(owner) == expected["scope"], "unknown supplier label")
                vendor[key] += 1
                labels[key] = path
            residual[base+match.start():base+match.end()] = b"@" * len(match[0])
    check_residual(bytes(residual))
    if not fields:
        return None
    require(set(vendor) == pins["vendor"].keys() and set(project) == set(pins["project"]),
            "incomplete supplier or project inventory")
    detail = {key: dict(pins["vendor"][key], occurrences=n) for key, n in vendor.items()}
    return {"section": 2, "immutableExternrefFields": fields, "vendor": detail,
            "projectSuffixOccurrences": project}


def inflate(data, expected):
    """Raw deflate, output capped by both a fixed chunk and the directory budget."""
    require(0 < expected <= WEB_MEMBER_LIMIT, "invalid Web decode budget")
    decoder = zlib.decompressobj(-zlib.MAX_WBITS)
    out = bytearray()
    offset, pending = 0, b""
    while not decoder.eof:
        if not pending and offset < len(data):
            pending = data[offset:offset + CHUNK]
            offset += len(pending)
        n = len(pending)
        block = decoder.decompress(pending, min(CHUNK, expected + 1 - len(out)))
        pending = decoder.unconsumed_tail
        out.extend(block)
        require(len(out) <= expected, "Web member expanded beyond its declared size")
        require(decoder.eof or block or len(pending) < n, "incomplete Web deflate stream")
    require(offset == len(data) and not decoder.unused_data and not pending,
            "trailing bytes in Web deflate stream")
    return bytes(out)


def strict_members(data):
    """Preflight the known simple layout and all budgets before the first decode."""
    try:
        cursor, end = web_directory(BytesIO(data), expected_count=len(ASSETS) + 2)
    except ValueError:
        raise Blocked("invalid or unsupported Web ZIP layout") from None
    boundary = cursor
    offset, total = 0, 0
    members = {}
    while cursor < end:
        header = ZIP_CENTRAL_HEADER.unpack_from(data, cursor)
        version, flags, method = header[2:5]
        crc, compressed, size, name_size, extra, comment, disk = header[7:14]
        attrs, local = header[15:17]
        name_at = cursor + ZIP_CENTRAL_HEADER.size
        cursor = name_at + name_size
        require(not (extra or comment or disk) and 0 < name_size <= 64
                and version in (10, 20) and flags in (0, 2048) and method in (0, 8)
                and not attrs & 0x10 and stat.S_IFMT(attrs >> 16) in (0, stat.S_IFREG),
                "unsupported Web member metadata")
        raw_name = data[name_at:cursor]
        name = raw_name.decode("ascii")
        require(name in ASSETS or re.fullmatch(r"[a-f0-9]{20}\.wasm", name), "unknown Web member")
        body_at = local + LOCAL_HEADER.size + name_size
        total += size
        require(name not in members and local == offset and body_at + compressed <= boundary
                and 0 < size <= WEB_MEMBER_LIMIT and compressed > 0 and total <= WEB_DECODED_LIMIT,
                "unsafe Web member bounds or overlap")
        local_header = LOCAL_HEADER.unpack_from(data, local)
        require(local_header == (b"PK\x03\x04", *header[2:10], name_size, 0)
                and data[body_at - name_size:body_at] == raw_name, "local and central Web headers differ")
        require(method != 0 or compressed == size, "stored Web size differs")
        members[name] = (body_at, compressed, size, method, crc)
        offset = body_at + compressed
    require(offset == boundary and ASSETS <= members.keys(), "missing assets or unclassified ZIP data")
    for name, (start, compressed, size, method, crc) in members.items():
        payload = memoryview(data)[start:start + compressed]
        body = inflate(payload, size) if method == 8 else bytes(payload)
        require(len(body) == size and zlib.crc32(body) == crc, "Web member size or CRC differs")
        yield name, body


def assets(data, stage, pins, labels):
    files = {}

    def decoded():
        for name, body in strict_members(data):
            row = files[name] = {"bytes": len(body), "sha256": digest(body)}
            if name.endswith(".wasm"):
                row["imports"] = wasm(body, stage, pins, labels)
            elif name == "composeApp.js":
                row.update(loaderSuffix=pins["loader"], virtualFsLiterals=loader(body, stage, pins))
            else:
                check_residual(body)
            yield name, body

    check_web_members(decoded())  # Same bounded decode feeds both checks.
    require(sum(bool(x.get("imports")) for x in files.values()) == 1, "missing Wasm import inventory")
    return files


def inventory(args):
    require(all(re.fullmatch("[0-9a-f]{40}", v) for v in (args.client, args.core))
            and re.fullmatch(r"local|[1-9][0-9]{0,23}", args.run), "invalid candidate identity")
    data = read(args.archive, WEB_ZIP_LIMIT)
    require(digest(data) == args.zip_sha256, "ZIP digest differs")
    stage = b"/tmp/vade-dist-" + args.client[:8].encode() + b"/"
    pins, labels = catalog(), {}
    files = assets(data, stage, pins, labels)
    suppliers(args.klibs, args.kars, pins, labels)
    record = dict(schema="vade-web-labels/1", client=args.client, core=args.core, run=args.run,
                  target=args.target, zipSha256=digest(data), zipBytes=len(data),
                  catalogSha256=CATALOG, transforms=pins["transforms"], assets=files)
    return (json.dumps(record, sort_keys=True, separators=(",", ":")) + "\n").encode("ascii")


class Parser(argparse.ArgumentParser):
    def error(self, message):
        raise Blocked("invalid arguments; use --help")


def main(argv=None):
    parser = Parser(description=__doc__, allow_abbrev=False)
    parser.add_argument("archive", type=Path)
    parser.add_argument("--client", required=True)
    parser.add_argument("--core", required=True)
    parser.add_argument("--target", choices=("linux", "windows"), required=True)
    parser.add_argument("--run", required=True)
    parser.add_argument("--zip-sha256", required=True)
    parser.add_argument("--klibs", type=Path, nargs="+", required=True)
    parser.add_argument("--kars", type=Path, nargs="+", default=[])
    parser.add_argument("--receipt", type=Path)
    parser.add_argument("--reviewed-sha256")
    try:
        args = parser.parse_args(argv)
        receipt = inventory(args)
        if args.receipt is None and args.reviewed_sha256 is None:
            sys.stdout.buffer.write(receipt)
            print("vendor-path-review: independent review required", file=sys.stderr)
            return 3
        require(args.receipt and args.reviewed_sha256, "incomplete independent review inputs")
        require(digest(receipt) == args.reviewed_sha256 and read(args.receipt, MIB) == receipt,
                "review receipt or independent digest differs")
        print("Exact reviewed label inventory matches; not a release authorization.")
        return 0
    except Blocked as exc:
        print("blocked:", exc, file=sys.stderr)
    except Exception:
        print("blocked: unreadable input, malformed archive or map/notice failure", file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main())
