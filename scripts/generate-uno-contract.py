#!/usr/bin/env python3
"""Builds the UNO command contract used by the unit tests from LibreOffice's own .sdi files.

Usage: python scripts/generate-uno-contract.py <libreoffice-source-root>

<libreoffice-source-root> is a checkout of the tag pinned in scripts/lok-prebuilt.lock; only its
sfx2, svx, sw, sc, sd and starmath `sdi` folders are read. Run it again when that pin changes.

Output (core/model/src/testFixtures/resources/uno-contract.tsv), one line per command definition:
    <command>\t<apps>\t<argument>:<type>,...
apps: w Writer, c Calc, i Impress, d Draw, m Math - the applications with a shell that executes it.
type: string, bool, int, float, or struct for a whole item whose members are listed separately.
"""
import re
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
OUTPUT = REPO / "core/model/src/testFixtures/resources/uno-contract.tsv"

BASE_TYPES = {
    "BOOL": "bool", "String": "string", "float": "float", "double": "float",
    "INT16": "int", "INT32": "int", "UINT16": "int", "UINT32": "int", "BYTE": "int",
}
ITEM_FILES = ["sfx2/sfxitems", "svx/svxitems", "svx/xoitems", "sw/switems"]
SHARED_SLOTS = ["sfx2/sfx", "svx/svx"]
SHARED_SHELLS = ["sfx2/appslots", "sfx2/docslots", "sfx2/frmslots", "sfx2/viwslots"]
SD_COMMON = ["app", "_drvwsh", "outlnvsh", "drtxtob", "drbezob", "_docsh", "drgrfob", "mediaob", "tables", "ViewShellBase"]

# Application -> (its slot definitions, the shells that execute them).
APPS = {
    "w": ("sw/swriter", ["svx/fmslots"] + ["sw/" + n for n in (
        "_docsh docsh wrtapp _basesh basesh _textsh textsh _drwbase sidebar drwbassh _formsh formsh drawsh "
        "drwtxtsh _listsh listsh _frmsh frmsh _tabsh tabsh _grfsh grfsh _olesh olesh _beziers beziersh "
        "_viewsh viewsh _mediash mediash _annotsh annotsh _navsh navsh").split()]),
    "c": ("sc/scalc", ["svx/fmslots"] + ["sc/" + n for n in (
        "docsh tabvwsh drawsh editsh pivotsh app drtxtob auditsh drformsh formatsh cellsh oleobjsh chartsh "
        "graphsh pgbrksh mediash SparklineShell").split()]),
    "i": ("sd/sdraw", ["svx/fmslots"] + ["sd/" + n for n in SD_COMMON + ["drviewsh", "docshell", "SlideSorterController", "NotesPanelView"]]),
    "d": ("sd/sdraw", ["svx/fmslots"] + ["sd/" + n for n in SD_COMMON + ["grviewsh", "grdocsh"]]),
    "m": ("starmath/smath", ["starmath/smslots"]),
}


def read(root: Path, name: str) -> str:
    module, file = name.split("/")
    text = (root / module / "sdi" / f"{file}.sdi").read_text(encoding="utf-8")
    return re.sub(r"//[^\n]*", "", re.sub(r"/\*.*?\*/", "", text, flags=re.S))


def item_types(root: Path) -> dict:
    """Item class -> base type, or its members as [(name, type)]."""
    text = "\n".join(read(root, name) for name in ITEM_FILES)
    structs = {
        m[1]: [(f[1], BASE_TYPES.get(f[0], "int")) for f in re.findall(r"(\w+)\s+(\w+)\s+MID_\w+", m[2])]
        for m in re.finditer(r"struct\s+(\w+)\s*\{(.*?)\}", text, flags=re.S)
    }
    types = {
        # Everything that is neither a base type nor a struct is an enum, passed as a number.
        item: structs.get(kind, BASE_TYPES.get(kind, "int"))
        for kind, item in re.findall(r"\bitem\s+(\w+)\s+(\w+)", text) if kind != "void"
    }
    # Declared INT32, but the C++ class derives from SfxStringItem (include/svx/postattr.hxx).
    types["SvxPostItIdItem"] = "string"
    return types


def expand(name: str, item: str, items: dict) -> list:
    kind = items.get(item)
    if kind is None:  # void, or an item with no UNO representation
        return []
    if isinstance(kind, str):
        return [(name, kind)]
    return [(name, "struct")] + [(f"{name}.{member}", member_type) for member, member_type in kind]


def slots(root: Path, name: str, items: dict) -> list:
    """[(command, slot id, arguments)] of one definition file."""
    found = []
    pattern = r"^[ \t]*(\w+)[ \t]+(\w+)[ \t]+(\w+)\s*(\([^)]*\))?\s*\["
    for item, command, sid, formal in re.findall(pattern, read(root, name), flags=re.M):
        if formal:  # a method: named arguments
            args = [a for p in formal[1:-1].split(",") if p.strip() for a in expand(p.split()[1], p.split()[0], items)]
        else:  # a property: the value itself, under the command's own name
            args = expand(command, item, items)
        found.append((command, sid, tuple(args)))
    return found


def executed_ids(root: Path, name: str) -> set:
    return {
        sid for sid, body in re.findall(r"\b(\w+)\s*(?:\([^)]*\))?\s*\[(.*?)\]", read(root, name), flags=re.S)
        if "ExecMethod" in body
    }


def main() -> None:
    root = Path(sys.argv[1])
    items = item_types(root)
    shared_slots = [s for name in SHARED_SLOTS for s in slots(root, name, items)]
    shared_ids = set().union(*(executed_ids(root, name) for name in SHARED_SHELLS))
    rows = {}
    for app, (definitions, shells) in APPS.items():
        ids = shared_ids.union(*(executed_ids(root, name) for name in shells))
        # A shell may also define a command in place, with its own arguments.
        in_place = [s for name in shells for s in slots(root, name, items)]
        for command, sid, args in shared_slots + slots(root, definitions, items) + in_place:
            if sid in ids:
                rows.setdefault((command, args), set()).add(app)
    lines = sorted(
        f".uno:{command}\t{''.join(a for a in APPS if a in apps)}\t{','.join(f'{n}:{t}' for n, t in args)}"
        for (command, args), apps in rows.items()
    )
    OUTPUT.parent.mkdir(parents=True, exist_ok=True)
    OUTPUT.write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
    print(f"{len(lines)} definitions -> {OUTPUT}")


if __name__ == "__main__":
    main()
