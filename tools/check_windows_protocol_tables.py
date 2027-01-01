"""Check only Vade's proposed protocol rows in offline WiX 3/MSI IDT exports.

No registry access, file execution or trust in an export's claimed package identity.
This does not prove the MSI was built, will install, or is the effective handler.
"""
import argparse
import re
from pathlib import Path

PROG_ID = "Vade.Desktop.Uri.1"
REG_NAME = "Vade.Desktop"
CAPABILITIES = r"Software\Vade\Desktop\Capabilities"
CLASSES = r"Software\Classes" + "\\" + PROG_ID
COMPONENT = "VadeDesktopUriRegistration"
COMPONENT_GUID = "{106892C6-4FAF-402A-BF13-16121CA16E38}"
KEY_PATH = "VadeDesktopUriOpenCommand"

SCHEMAS = {
    "Registry": "Registry Root Key Name Value Component_",
    "RemoveRegistry": "RemoveRegistry Root Key Name Component_",
    "Component": "Component ComponentId Directory_ Attributes Condition KeyPath",
    "Feature": "Feature Feature_Parent Title Description Display Level Directory_ Attributes",
    "FeatureComponents": "Feature_ Component_",
    "File": "File Component_ FileName FileSize Version Language Attributes Sequence",
}

# Use a file-table reference, not an environment expansion, PATH lookup or static install path.
def expected_registry(file_key):
    return {
        "VadeDesktopUriClass": (CLASSES, "", "Vade link"),
        "VadeDesktopUriProtocol": (CLASSES, "URL Protocol", ""),
        KEY_PATH: (CLASSES + r"\shell\open\command", "", f'"[#{file_key}]" --vade-open "%1"'),
        "VadeDesktopUriName": (CAPABILITIES, "ApplicationName", REG_NAME),
        "VadeDesktopUriDescription": (CAPABILITIES, "ApplicationDescription", "Open Vade sessions and settings"),
        "VadeDesktopUriScheme": (CAPABILITIES + r"\URLAssociations", "vade", PROG_ID),
        "VadeDesktopUriApp": (r"Software\RegisteredApplications", REG_NAME, CAPABILITIES),
    }


def read_table(directory, name):
    # The bench accepts unprefixed ASCII or explicit 65001 UTF-8 IDT only.
    columns = SCHEMAS[name].split()
    data = (directory / f"{name}.idt").read_text(encoding="utf-8-sig")
    lines = data.removesuffix("\n").split("\n")
    pk = columns[:2] if name == "FeatureComponents" else columns[:1]
    if (len(lines) < 3 or lines[0].split("\t") != columns or len(lines[1].split("\t")) != len(columns)
            or (lines[2].split("\t") != ["65001", name, *pk]
                and (not data.isascii() or lines[2].split("\t") != [name, *pk]))):
        raise ValueError(f"invalid {name} table header")
    rows = [line.split("\t") for line in lines[3:]]
    if any(len(row) != len(columns) for row in rows):
        raise ValueError(f"invalid {name} table row")
    if len({tuple(row[:len(pk)]) for row in rows}) != len(rows):
        raise ValueError(f"duplicate {name} row identity")
    return rows


def folded_key(root, key):
    if root not in ("-1", "0", "1", "2", "3"):
        raise ValueError("unknown registry root")
    key = key.rstrip("\\").casefold()
    if not key:
        raise ValueError("empty registry key")
    if root == "3":  # HKU exposes both SID\Software\Classes and SID_Classes.
        hive, _, key = key.partition("\\")
        if hive.endswith("_classes"):
            root = "0"
    if root == "0":
        key = r"software\classes" + "\\" + key
    # Refuse shadow associations in either view of the registry.
    return "\\".join(part for part in key.split("\\") if part != "wow6432node")


OWN_KEYS = tuple(key.casefold() for key in (CLASSES, CAPABILITIES))
SENSITIVE_KEYS = OWN_KEYS + (r"software\classes\vade",
    r"software\microsoft\windows\shell\associations\urlassociations\vade")
REG_APPS = r"software\registeredapplications"


def is_descendant(key, prefix):
    return key == prefix or key.startswith(prefix + "\\")


def matching_keys(root, key, name, removal):
    key = folded_key(root, key)
    prefix_matches = any(is_descendant(key, prefix) for prefix in SENSITIVE_KEYS)
    if removal:
        prefix_matches |= any(is_descendant(prefix, key) for prefix in (*SENSITIVE_KEYS, REG_APPS))
    return (prefix_matches or
            (key == REG_APPS and name.casefold() == REG_NAME.casefold()))


def verify(directory, opt_in):
    registry, removals, components, features, memberships, files = (
        read_table(directory, table) for table in SCHEMAS)
    identity = [row for row in components if row[0] == COMPONENT or row[1].casefold() == COMPONENT_GUID.casefold()]
    registration = [row for row in registry if row[5] == COMPONENT]
    if any(row[4] == COMPONENT or matching_keys(row[1], row[2], row[3], True) for row in removals):
        raise ValueError("protocol metadata overlaps a RemoveRegistry action")
    if any(row[5] != COMPONENT and matching_keys(row[1], row[2], row[3], row[3] in ("-", "*"))
           for row in registry):
        raise ValueError("alternate registry owner, shared scheme, or default-choice entry")
    protocol_memberships = [row for row in memberships if row[1] == COMPONENT]
    if any(row[1] == COMPONENT for row in files):
        raise ValueError("protocol component must be registry-only, without file ownership")
    if not opt_in:
        if identity or registration or protocol_memberships:
            raise ValueError("plain MSI must not contain protocol registration")
        return
    # 4 = registry key path, 256 = 64-bit component; no permanent or shared modes.
    if identity != [[COMPONENT, COMPONENT_GUID, "INSTALLDIR", "260", "", KEY_PATH]]:
        raise ValueError("expected one stable 64-bit non-permanent component")
    if protocol_memberships != [["DefaultFeature", COMPONENT]]:
        raise ValueError("component is not assigned exactly once to the existing installer feature")
    feature = next((row for row in features if row[0] == "DefaultFeature"), None)
    if (feature is None or feature[1] or feature[5] != "1"
            or feature[7] not in ("0", "8", "16", "24", "")):
        raise ValueError("expected the enabled, local-favoring root DefaultFeature")
    candidates = [row for row in files if row[2].split("|")[-1].casefold() == "vade-ui.exe"]
    if len(candidates) != 1:
        raise ValueError("expected the unique packaged vade-ui.exe")
    file_key, launcher_component = candidates[0][:2]
    launcher = next((row for row in components if row[0] == launcher_component), None)
    # 256 only: x64 local-only file component (not source-only/optional or registry-keyed).
    if (not re.fullmatch(r"[A-Za-z_][A-Za-z0-9_.]{0,71}", file_key) or launcher is None
            or not re.fullmatch(r"\{[0-9A-F]{8}(?:-[0-9A-F]{4}){3}-[0-9A-F]{12}\}", launcher[1],
                               re.IGNORECASE | re.ASCII)
            or launcher[2:] != ["INSTALLDIR", "256", "", file_key]
            or [row for row in memberships if row[1] == launcher_component]
               != [["DefaultFeature", launcher_component]]):
        raise ValueError("launcher must be a local, unconditional INSTALLDIR file of DefaultFeature")
    expected = expected_registry(file_key)
    if ({row[0]: (row[2], row[3], row[4]) for row in registration} != expected
            or any(row[1] != "2" for row in registration)):
        raise ValueError("protocol records differ from the scoped machine capability/ProgID contract")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path, help="directory of offline IDT table exports")
    parser.add_argument("--mode", choices=("plain", "opt-in"), required=True)
    args = parser.parse_args()
    try:
        verify(args.directory, args.mode == "opt-in")
    except (ValueError, OSError) as error:
        parser.error(str(error))
    print("Scoped IDT table check passed. Installation, defaults and URI dispatch were not tested.")
