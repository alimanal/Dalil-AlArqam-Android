#!/usr/bin/env python3
"""Repair malformed SettingsState XML IDs in an ephemeral Android emulator.

SettingsState parses each <setting id="..."> with Long.parseLong. A blank or
missing id crashes SettingsProvider in system_server before PackageManager and
ActivityManager become available. This helper preserves each setting and fixes
only missing, non-numeric, out-of-range, or duplicate IDs.
"""
from __future__ import annotations

import argparse
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path

LONG_MAX = (1 << 63) - 1


def local_name(tag: object) -> str:
    if not isinstance(tag, str):
        return ""
    return tag.rsplit("}", 1)[-1]


def inspect_or_repair(directory: Path, check_only: bool = False) -> int:
    files = sorted(directory.glob("settings_*.xml*"))
    if not files:
        raise SystemExit("No /data/system/users/0/settings_*.xml state files were staged.")

    repaired_files: list[str] = []
    parse_errors: list[str] = []
    total_repairs = 0

    for path in files:
        try:
            tree = ET.parse(path)
        except (ET.ParseError, OSError) as exc:
            parse_errors.append(f"{path.name}: {exc}")
            continue

        root = tree.getroot()
        setting_nodes = [node for node in root.iter() if local_name(node.tag) == "setting"]
        valid_ids: list[int] = []
        for node in setting_nodes:
            raw_id = node.get("id")
            if raw_id is None:
                continue
            raw_id = raw_id.strip()
            if raw_id.isdecimal():
                try:
                    value = int(raw_id, 10)
                except ValueError:
                    continue
                if 0 <= value < LONG_MAX:
                    valid_ids.append(value)

        used: set[int] = set()
        next_id = max(valid_ids, default=0) + 1
        file_repairs = 0
        for node in setting_nodes:
            raw_id = node.get("id")
            try:
                value = int(raw_id.strip(), 10) if raw_id is not None else -1
            except ValueError:
                value = -1

            valid = (
                raw_id is not None
                and raw_id.strip().isdecimal()
                and 0 <= value < LONG_MAX
                and value not in used
            )
            if valid:
                used.add(value)
                continue

            while next_id in used and next_id < LONG_MAX:
                next_id += 1
            if next_id >= LONG_MAX:
                raise SystemExit(
                    f"{path.name}: cannot allocate a safe numeric setting ID below Long.MAX_VALUE."
                )
            if check_only:
                raise SystemExit(
                    f"{path.name}: invalid or duplicate setting id {raw_id!r} remains."
                )
            node.set("id", str(next_id))
            used.add(next_id)
            next_id += 1
            file_repairs += 1

        if file_repairs:
            total_repairs += file_repairs
            repaired_files.append(path.name)
            ET.indent(tree, space="  ")
            with tempfile.NamedTemporaryFile(
                mode="wb",
                prefix=path.name + ".",
                suffix=".tmp",
                dir=directory,
                delete=False,
            ) as output:
                temp_path = Path(output.name)
                tree.write(output, encoding="utf-8", xml_declaration=True)
                output.flush()

            temp_path.replace(path)
            print(f"SETTINGS_ID_REPAIRED file={path.name} entries={file_repairs}")

    if parse_errors:
        for item in parse_errors:
            print(f"SETTINGS_XML_PARSE_ERROR {item}")
        raise SystemExit(
            "One or more settings state files could not be parsed; refusing to rewrite them."
        )

    if check_only:
        print(f"SETTINGS_ID_CHECK_OK files={len(files)}")
    else:
        manifest = directory / "repaired-settings-files.txt"
        manifest.write_text("\n".join(repaired_files) + ("\n" if repaired_files else ""), encoding="utf-8")
        print(
            f"SETTINGS_ID_SCAN_COMPLETE files={len(files)} "
            f"repaired_files={len(repaired_files)} repaired_entries={total_repairs}"
        )
    return total_repairs


def self_test() -> None:
    import tempfile

    with tempfile.TemporaryDirectory(prefix="settings-state-id-self-test-") as temp:
        directory = Path(temp)
        sample = directory / "settings_system.xml"
        sample.write_text(
            '<?xml version="1.0" encoding="utf-8"?>'
            '<settings version="1">'
            '<setting id="1" name="valid" value="keep"/>'
            '<setting id="" name="blank" value="repair"/>'
            '<setting name="missing" value="repair"/>'
            '<setting id="1" name="duplicate" value="repair"/>'
            '</settings>',
            encoding="utf-8",
        )
        count = inspect_or_repair(directory)
        if count != 3:
            raise SystemExit(f"Self-test expected 3 repaired IDs, observed {count}.")
        inspect_or_repair(directory, check_only=True)
        tree = ET.parse(sample)
        nodes = [node for node in tree.getroot() if local_name(node.tag) == "setting"]
        ids = [node.get("id") for node in nodes]
        if len(ids) != 4 or len(set(ids)) != 4 or any(not value or not value.isdecimal() for value in ids):
            raise SystemExit(f"Self-test produced invalid IDs: {ids}")
        if nodes[0].get("value") != "keep" or nodes[1].get("value") != "repair":
            raise SystemExit("Self-test did not preserve setting values.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--directory", type=Path)
    parser.add_argument("--check-only", action="store_true")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        self_test()
        print("SettingsState ID repair self-test passed.")
    elif args.directory is not None:
        inspect_or_repair(args.directory, check_only=args.check_only)
    else:
        parser.error("Provide --directory or --self-test.")
