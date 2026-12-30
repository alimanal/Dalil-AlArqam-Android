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
import re
from pathlib import Path

LONG_MAX = (1 << 63) - 1


def local_name(tag: object) -> str:
    if not isinstance(tag, str):
        return ""
    return tag.rsplit("}", 1)[-1]


def parse_document_stream(path: Path) -> tuple[ET.Element, bytes, bytes, bytes]:
    """Parse a SettingsState XML stream that may contain sibling top-level elements.

    Android SettingsState writes <settings> and <namespaceHashes> as sibling
    document elements. That stream is accepted by Android's typed pull parser
    and ABX tools, but is not a single-root XML document for ElementTree. Wrap
    the bytes only for parsing; serialize the original sibling elements back
    without the synthetic wrapper.
    """
    raw = path.read_bytes()
    byte_order_mark = b""
    if raw.startswith(b"\\xef\\xbb\\xbf"):
        byte_order_mark = raw[:3]
        raw = raw[3:]

    leading_whitespace = raw[: len(raw) - len(raw.lstrip())]
    content = raw[len(leading_whitespace):]
    xml_declaration = b""
    if content.startswith(b"<?xml"):
        declaration_end = content.find(b"?>")
        if declaration_end < 0:
            raise ET.ParseError("unterminated XML declaration")
        xml_declaration = content[: declaration_end + 2]
        content = content[declaration_end + 2 :]

    wrapped = (
        b"<__settings_state_documents__>"
        + content
        + b"</__settings_state_documents__>"
    )
    root = ET.fromstring(wrapped)
    if not list(root):
        raise ET.ParseError("SettingsState stream contains no top-level elements")
    if not xml_declaration:
        xml_declaration = b'<?xml version="1.0" encoding="utf-8"?>'
    return root, xml_declaration, byte_order_mark, leading_whitespace


def serialize_document_stream(
    root: ET.Element,
    *,
    xml_declaration: bytes,
    byte_order_mark: bytes = b"",
    leading_whitespace: bytes = b"",
) -> bytes:
    """Serialize sibling SettingsState elements, not the synthetic parse wrapper."""
    documents = list(root)
    if not documents:
        raise ET.ParseError("SettingsState stream contains no top-level elements")

    serialized_documents: list[bytes] = []
    for document in documents:
        original_tail = document.tail
        document.tail = None
        try:
            serialized_documents.append(
                ET.tostring(document, encoding="utf-8", short_empty_elements=True)
            )
        finally:
            document.tail = original_tail

    return (
        byte_order_mark
        + leading_whitespace
        + xml_declaration
        + b"\\n"
        + b"\\n".join(serialized_documents)
        + b"\\n"
    )


def inspect_or_repair(directory: Path, check_only: bool = False) -> int:
    files = sorted(directory.glob("settings_*.xml*"))
    if not files:
        raise SystemExit("No /data/system/users/0/settings_*.xml state files were staged.")

    repaired_files: list[str] = []
    parse_errors: list[str] = []
    total_repairs = 0

    for path in files:
        try:
            root, xml_declaration, byte_order_mark, leading_whitespace = parse_document_stream(path)
        except (ET.ParseError, OSError) as exc:
            parse_errors.append(f"{path.name}: {exc}")
            continue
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
            serialized = serialize_document_stream(
                root,
                xml_declaration=xml_declaration,
                byte_order_mark=byte_order_mark,
                leading_whitespace=leading_whitespace,
            )
            with tempfile.NamedTemporaryFile(
                mode="wb",
                prefix=path.name + ".",
                suffix=".tmp",
                dir=directory,
                delete=False,
            ) as output:
                temp_path = Path(output.name)
                output.write(serialized)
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
            '</settings>'
            '<namespaceHashes><namespaceHash namespace="test.namespace" bannedHash="preserve-me"/></namespaceHashes>',
            encoding="utf-8",
        )
        count = inspect_or_repair(directory)
        if count != 3:
            raise SystemExit(f"Self-test expected 3 repaired IDs, observed {count}.")
        inspect_or_repair(directory, check_only=True)
        root, _, _, _ = parse_document_stream(sample)
        documents = list(root)
        if len(documents) != 2 or local_name(documents[0].tag) != "settings":
            raise SystemExit("Self-test did not preserve the settings document boundary.")
        namespace_hashes = documents[1]
        if local_name(namespace_hashes.tag) != "namespaceHashes":
            raise SystemExit("Self-test lost the namespaceHashes sibling document.")
        namespace_hash = next(iter(namespace_hashes), None)
        if namespace_hash is None or namespace_hash.get("bannedHash") != "preserve-me":
            raise SystemExit("Self-test did not preserve namespaceHashes attributes.")
        nodes = [node for node in documents[0].iter() if local_name(node.tag) == "setting"]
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
