"""Check the shipped JVM runtime includes the same JNA library as the tested build."""

import argparse
from pathlib import Path
import re
from zipfile import BadZipFile, ZipFile


def verify(app: Path, generated: Path) -> None:
    resource = (generated / "host").read_text(encoding="utf-8")
    if not re.fullmatch(r"(win32|linux|darwin)-(x86-64|aarch64)/(lib)?vade_protocol\.(dll|so|dylib)", resource):
        raise ValueError("invalid desktop Noise marker")
    expected = (generated / "jna" / Path(resource).parent / "resources" / resource).read_bytes()
    if not expected:
        raise ValueError("empty desktop Noise library")
    found = 0
    for jar in app.rglob("*.jar"):
        with ZipFile(jar) as package:
            for entry in package.infolist():
                if entry.filename == resource:
                    found += 1
                    if entry.file_size != len(expected) or package.read(entry) != expected:
                        raise ValueError(f"wrong desktop Noise library in {jar.name}")
    if found != 1:
        raise ValueError(f"expected exactly one packaged {resource}, found {found}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("app", type=Path)
    try:
        verify(parser.parse_args().app, Path(__file__).resolve().parents[1] / "composeApp/.noise")
    except (BadZipFile, ValueError, OSError) as failure:
        parser.error(str(failure))
    print("Packaged desktop Noise library matches this build")
