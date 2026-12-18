"""Compare local APK sizes and verify that a packaging experiment kept the same code."""

import argparse
import hashlib
from collections import Counter
from pathlib import Path
from zipfile import ZipFile


def category(name):
    if name.endswith(".dex"):
        return "DEX"
    if name.endswith(".so"):
        return "native"
    if name in ("resources.arsc", "AndroidManifest.xml"):
        return name
    return name.partition("/")[0] if name.startswith(("assets/", "res/", "META-INF/")) else "other"


def inspect(apk):
    sizes = Counter()
    hashes = {}
    with ZipFile(apk) as archive:
        for entry in archive.infolist():
            name = entry.filename
            kind = category(name)
            sizes[kind] += entry.compress_size
            if kind in ("DEX", "native") or name.startswith("assets/dexopt/"):
                hashes[name] = hashlib.sha256(archive.read(entry)).digest()
    total = apk.stat().st_size
    sizes["container + signing"] = total - sum(sizes.values())
    sizes["total"] = total
    return sizes, hashes


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("before", type=Path)
    parser.add_argument("after", type=Path)
    parser.add_argument("--same-code", action="store_true",
                        help="fail if any DEX, native library or packaged ART profile differs")
    args = parser.parse_args()
    old, old_hashes = inspect(args.before)
    new, new_hashes = inspect(args.after)
    print(f"{'Bytes':22} {'before':>13} {'after':>13} {'change':>13}")
    for kind in sorted(old.keys() | new.keys(), key=lambda key: (key == "total", key)):
        print(f"{kind:22} {old[kind]:13,} {new[kind]:13,} {new[kind] - old[kind]:+13,}")
    print(f"Total change: {new['total'] / old['total'] - 1:+.2%}")
    if args.same_code:
        if not old["DEX"] or not new["DEX"]:
            parser.error("expected an APK containing DEX")
        for name in sorted(old_hashes.keys() | new_hashes.keys()):
            if old_hashes.get(name) != new_hashes.get(name):
                parser.error(f"code or profile changed: {name}")
        print(f"Identical code and profile entries: {len(new_hashes)}")


if __name__ == "__main__":
    main()
