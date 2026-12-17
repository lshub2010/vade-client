"""Read back Vade's effective open command after a separately approved MSI installation.

No protocol registration, shell execution, repairs, URL dispatch or handling of real session data.
Not a ZIP test, a signature check, proof of dispatch, or evidence of a running-instance handoff.
"""
import argparse
import ctypes
import re
import sys

# shlwapi.h: IS_PROTOCOL | NOFIXUPS | NOTRUNCATE. Do not guess another association.
QUERY_FLAGS = 0x1000 | 0x100 | 0x20
COMMAND, EXECUTABLE = 1, 2
GUID = re.compile(r"\{[0-9A-F]{8}(?:-[0-9A-F]{4}){3}-[0-9A-F]{12}\}")


def read_text(query, *args):
    # DWORD/UINT and HRESULT are 32-bit. Reject errors, missing associations and truncation.
    buffer = ctypes.create_unicode_buffer(32768)
    size = ctypes.c_uint32(len(buffer))
    if query(*args, buffer, ctypes.byref(size)) != 0 or not buffer.value:
        raise ValueError("Windows did not return a complete MSI or URL association value")
    return buffer.value


def verify(product, package, version, product_info, association):
    if (not GUID.fullmatch(product) or not GUID.fullmatch(package) or product == package
            or not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", version)):
        raise ValueError("expected distinct uppercase MSI GUIDs in braces and a numeric x.y.z version")
    for key, expected in (("InstalledProductName", "vade-ui"), ("PackageCode", package),
                          ("VersionString", version)):
        if read_text(product_info, product, key) != expected:
            raise ValueError("installed MSI does not match the reviewed candidate")
    location = read_text(product_info, product, "InstallLocation").removesuffix("\\")
    if (not re.fullmatch(r'[A-Za-z]:\\[^\x00-\x1f<>:"/|?*%]+', location)
            or any(not segment or segment.endswith((" ", ".")) for segment in location[3:].split("\\"))):
        raise ValueError("expected an unambiguous drive-qualified MSI install directory")
    launcher = location + r"\vade-ui.exe"
    # Compare literally. No wrappers, substitutions, extra flags, alternate launchers or path expansion.
    for verb in (None, "open"):
        for field, expected in ((COMMAND, f'"{launcher}" --vade-open "%1"'), (EXECUTABLE, launcher)):
            if read_text(association, QUERY_FLAGS, field, "vade", verb) != expected:
                raise ValueError("effective vade URL association differs from the direct MSI launcher")


def check_installed(product, package, version):
    if sys.platform != "win32":
        raise ValueError("requires the actual Windows test profile with the reviewed MSI installed")
    # LOAD_LIBRARY_SEARCH_SYSTEM32 only, never load a DLL next to a downloaded asset.
    text, size = ctypes.c_wchar_p, ctypes.POINTER(ctypes.c_uint32)
    info = ctypes.WinDLL("msi.dll", winmode=0x800).MsiGetProductInfoW
    info.argtypes = [text, text, text, size]
    info.restype = ctypes.c_uint32
    query = ctypes.WinDLL("shlwapi.dll", winmode=0x800).AssocQueryStringW
    query.argtypes = [ctypes.c_uint32, ctypes.c_uint32, text, text, text, size]
    query.restype = ctypes.c_int32
    verify(product, package, version, info, query)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--product-code", required=True)
    parser.add_argument("--package-code", required=True)
    parser.add_argument("--version", required=True)
    args = parser.parse_args()
    try:
        check_installed(args.product_code, args.package_code, args.version)
    except ValueError as error:
        parser.error(str(error))
    except (AttributeError, OSError, ctypes.ArgumentError):
        parser.error("Windows association inspection unavailable")
    print("MSI identity and current profile open-command metadata match. Dispatch not tested.")
