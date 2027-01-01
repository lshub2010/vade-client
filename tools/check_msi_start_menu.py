"""Check the Windows MSI Start menu and accessibility payload without installing it."""
import argparse
from pathlib import Path

from check_windows_archive import accessibility_sizes


def rows(db, sql, width, integer_fields=()):
    view = db.OpenView(sql)
    try:
        view.Execute(None)
        while (record := view.Fetch()) is not None:
            yield tuple(record.GetInteger(i) if i in integer_fields else record.GetString(i)
                        for i in range(1, width + 1))
    finally:
        view.Close()


def long_name(name):
    # MSI Filename / DefaultDir: optional short|long and optional :source.
    return name.split(":", 1)[0].split("|")[-1].casefold()


def verify(db):
    groups = {key for key, parent, name in rows(
        db, "SELECT `Directory`, `Directory_Parent`, `DefaultDir` FROM `Directory`", 3)
        if parent == "ProgramMenuFolder" and long_name(name) == "vade"}
    app_components = {key for key, directory in rows(
        db, "SELECT `Component`, `Directory_` FROM `Component`", 2) if directory == "INSTALLDIR"}
    targets = {f"[#{key}]" for key, component, name in rows(
        db, "SELECT `File`, `Component_`, `FileName` FROM `File`", 3)
        if component in app_components and long_name(name) == "vade-ui.exe"}
    entries = [(target, args) for group, name, target, args in rows(
        db, "SELECT `Directory_`, `Name`, `Target`, `Arguments` FROM `Shortcut`", 4)
        if group in groups and long_name(name) == "vade-ui"]
    if len(targets) != 1 or len(entries) != 1 or entries[0] != (next(iter(targets)), ""):
        raise ValueError("expected a Vade Start menu shortcut directly to installed vade-ui.exe without arguments")


def verify_accessibility_payload(db, app):
    """Check the required runtime file sizes and exact installed directory hierarchy."""
    expected = accessibility_sizes(app)
    children = {}
    for key, parent, name in rows(db, "SELECT `Directory`, `Directory_Parent`, `DefaultDir` FROM `Directory`", 3):
        children.setdefault((parent, long_name(name)), []).append(key)
    paths = {"": "INSTALLDIR"}
    for directory in ("runtime", "runtime/bin", "runtime/lib"):
        parent, _, name = directory.rpartition("/")
        keys = children.get((paths[parent], name), ())
        if len(keys) != 1:
            raise ValueError("missing or ambiguous MSI runtime directory")
        paths[directory] = keys[0]

    components = dict(rows(db, "SELECT `Component`, `Directory_` FROM `Component`", 2))
    files = {}
    for component, name, size in rows(db, "SELECT `Component_`, `FileName`, `FileSize` FROM `File`", 3,
                                      integer_fields=(3,)):
        files.setdefault((components.get(component), long_name(name)), []).append(size)
    for name, size in expected.items():
        directory, _, basename = name.rpartition("/")
        if files.get((paths[directory], basename)) != [size]:
            raise ValueError("missing, duplicate or size-mismatched MSI accessibility payload")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("msi", type=Path)
    parser.add_argument("--app-image", type=Path, required=True)
    args = parser.parse_args()
    # The Windows packaging job pins CPython 3.12; msilib uses Windows Installer's own reader.
    import msilib
    db = msilib.OpenDatabase(str(args.msi.resolve(strict=True)), msilib.MSIDBOPEN_READONLY)
    try:
        verify(db)
        verify_accessibility_payload(db, args.app_image)
    finally:
        db.Close()
