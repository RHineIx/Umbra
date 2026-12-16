#!/usr/bin/env python3
"""Validate the official Umbra configuration catalog.

Checks docs/sources/catalog.json and every configuration it references:
structure, the app's format/schema limits, name/package agreement between a
catalog entry and its configuration file, duplicate entries, and orphan
configuration files that are not listed in the catalog.

Standard library only. Exit code 0 means the catalog is valid.
"""

import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SOURCES = ROOT / "docs" / "sources"
CATALOG = SOURCES / "catalog.json"

MAX_DOCUMENT_BYTES = 512 * 1024  # the app's fetch limit for catalogs/configs
MAX_CATALOG_ENTRIES = 1000       # the app's catalog entry limit
MAX_RULES = 256                  # the app's per-configuration rule limit

PACKAGE_RE = re.compile(r"[A-Za-z][\w]*(\.[A-Za-z][\w]*)+")
FILENAME_RE = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]*\.json")

LOOKUPS = {"EXACT", "TEXT", "CLASS_FIRST", "SIGNATURE", "AUTO"}
SELECTIONS = {"UNIQUE", "FIRST", "LAST", "ALL", "INDEX"}
ACTIONS = {
    "SKIP", "NULL", "TRUE", "FALSE", "INT", "LONG", "FLOAT", "DOUBLE",
    "BYTE", "SHORT", "CHAR", "TEXT", "FIELDS", "ARGUMENTS", "BEFORE", "AFTER",
}
TARGET_KINDS = {"METHOD", "CONSTRUCTOR"}
FLAGS = {"public", "protected", "private", "static", "final"}

# Rule fields the app requires on import (see HookRule.from in the app).
REQUIRED_RULE_STRINGS = (
    "name", "owner", "method", "needle", "parameters",
    "returnType", "index", "value",
)
OPTIONAL_RULE_STRINGS = ("count", "opcodes", "condition")


def load_json(text, source, errors):
    """Parse JSON, rejecting duplicate keys and excessive nesting."""
    def no_duplicates(pairs):
        obj = {}
        for key, value in pairs:
            if key in obj:
                raise ValueError(f"duplicate key {key!r}")
            obj[key] = value
        return obj

    try:
        return json.loads(text, object_pairs_hook=no_duplicates)
    except (ValueError, RecursionError) as exc:
        errors.append(f"{source}: invalid JSON ({exc})")
        return None


def validate_config_document(doc, source):
    """Validate one umbra.hooks configuration document. Returns errors."""
    errors = []
    if not isinstance(doc, dict):
        return [f"{source}: configuration must be a JSON object"]
    if doc.get("format") != "umbra.hooks" or doc.get("schemaVersion") != 1:
        errors.append(f'{source}: expected "format": "umbra.hooks", "schemaVersion": 1')

    name = doc.get("name")
    if not isinstance(name, str) or not name.strip() or any(
            ord(c) < 32 for c in name):
        errors.append(f"{source}: name must be a non-empty single-line string")

    packages = doc.get("packages")
    if not isinstance(packages, list) or not packages:
        errors.append(f"{source}: packages must be a non-empty list")
    else:
        for package in packages:
            if not isinstance(package, str) or not PACKAGE_RE.fullmatch(package):
                errors.append(f"{source}: invalid package name {package!r}")
        if len(set(packages)) != len(packages):
            errors.append(f"{source}: packages contains duplicates")

    if "mainProcessOnly" in doc and not isinstance(doc["mainProcessOnly"], bool):
        errors.append(f"{source}: mainProcessOnly must be a boolean")

    rules = doc.get("rules")
    if not isinstance(rules, list) or not 1 <= len(rules) <= MAX_RULES:
        errors.append(f"{source}: rules must be a list of 1-{MAX_RULES} rules")
        return errors
    for i, rule in enumerate(rules, 1):
        where = f"{source} rule {i}"
        if not isinstance(rule, dict):
            errors.append(f"{where}: rule must be a JSON object")
            continue
        for field in REQUIRED_RULE_STRINGS:
            if not isinstance(rule.get(field), str):
                errors.append(f"{where}: {field} must be a string")
        for field in OPTIONAL_RULE_STRINGS:
            if field in rule and not isinstance(rule[field], str):
                errors.append(f"{where}: {field} must be a string")
        if isinstance(rule.get("name"), str) and not rule["name"].strip():
            errors.append(f"{where}: name must not be blank")
        if rule.get("lookup") not in LOOKUPS:
            errors.append(f"{where}: lookup must be one of {sorted(LOOKUPS)}")
        if rule.get("selection") not in SELECTIONS:
            errors.append(f"{where}: selection must be one of {sorted(SELECTIONS)}")
        if rule.get("action") not in ACTIONS:
            errors.append(f"{where}: action must be one of {sorted(ACTIONS)}")
        if rule.get("targetKind", "METHOD") not in TARGET_KINDS:
            errors.append(f"{where}: targetKind must be METHOD or CONSTRUCTOR")
        for field in ("matchParameters", "consecutive"):
            if not isinstance(rule.get(field), bool):
                errors.append(f"{where}: {field} must be a boolean")
        for field in ("enabled", "trace"):
            if field in rule and not isinstance(rule[field], bool):
                errors.append(f"{where}: {field} must be a boolean")
        flags = rule.get("flags")
        if not isinstance(flags, list) or any(f not in FLAGS for f in flags):
            errors.append(f"{where}: flags must be a list drawn from {sorted(FLAGS)}")
    return errors


def validate_catalog(sources=SOURCES):
    """Validate the catalog in a sources directory. Returns (errors, count)."""
    errors = []
    catalog_path = sources / "catalog.json"
    if not catalog_path.is_file():
        return [f"{catalog_path}: catalog file is missing"], 0
    if catalog_path.stat().st_size > MAX_DOCUMENT_BYTES:
        errors.append(f"catalog.json: exceeds the app's {MAX_DOCUMENT_BYTES // 1024}KB limit")
    catalog = load_json(catalog_path.read_text(encoding="utf-8"), "catalog.json", errors)
    if catalog is None:
        return errors, 0
    if not isinstance(catalog, dict):
        return ["catalog.json: catalog must be a JSON object"], 0
    if catalog.get("schemaVersion") != 1:
        errors.append('catalog.json: expected "schemaVersion": 1')
    provider = catalog.get("provider")
    if not isinstance(provider, dict) or not str(provider.get("name", "")).strip():
        errors.append("catalog.json: provider.name must be a non-empty string")

    entries = catalog.get("configs")
    if not isinstance(entries, list) or not entries:
        return errors + ["catalog.json: configs must be a non-empty list"], 0
    if len(entries) > MAX_CATALOG_ENTRIES:
        errors.append(f"catalog.json: more than {MAX_CATALOG_ENTRIES} entries")

    seen_names, seen_files, referenced = {}, {}, set()
    for i, entry in enumerate(entries, 1):
        where = f"catalog.json entry {i}"
        if not isinstance(entry, dict):
            errors.append(f"{where}: entry must be a JSON object")
            continue
        name = entry.get("name")
        if not isinstance(name, str) or not name.strip():
            errors.append(f"{where}: name must be a non-empty string")
            name = None
        else:
            where = f"catalog.json entry {name!r}"
            key = name.strip().lower()
            if key in seen_names:
                errors.append(f"{where}: duplicate configuration name")
            seen_names[key] = name
        version = entry.get("versionName")
        if not isinstance(version, str) or not version.strip():
            errors.append(f"{where}: versionName must be a non-empty string")

        apps = entry.get("apps")
        entry_packages = []
        if not isinstance(apps, list) or not apps:
            errors.append(f"{where}: apps must be a non-empty list")
        else:
            for app in apps:
                package = app.get("packageName") if isinstance(app, dict) else None
                if not isinstance(package, str) or not PACKAGE_RE.fullmatch(package):
                    errors.append(f"{where}: invalid packageName {package!r}")
                else:
                    entry_packages.append(package)
            if len(set(entry_packages)) != len(entry_packages):
                errors.append(f"{where}: apps contains duplicate packages")

        download = entry.get("downloadUrl")
        if (not isinstance(download, str) or not FILENAME_RE.fullmatch(download)
                or download == "catalog.json"):
            errors.append(
                f"{where}: downloadUrl must be a plain .json filename in "
                "docs/sources (no URLs, paths or parent references)")
            continue
        if download in seen_files:
            errors.append(f"{where}: downloadUrl {download!r} is already used")
        seen_files[download] = name
        referenced.add(download)

        path = sources / download
        if not path.is_file():
            errors.append(f"{where}: referenced file docs/sources/{download} is missing")
            continue
        if path.stat().st_size > MAX_DOCUMENT_BYTES:
            errors.append(f"{download}: exceeds the app's {MAX_DOCUMENT_BYTES // 1024}KB limit")
        doc = load_json(path.read_text(encoding="utf-8"), download, errors)
        if doc is None:
            continue
        errors.extend(validate_config_document(doc, download))
        if name is not None and isinstance(doc, dict) and doc.get("name") != name:
            errors.append(
                f"{where}: name does not match the configuration name "
                f"{doc.get('name')!r} in {download}")
        if entry_packages and isinstance(doc, dict) and doc.get("packages") != entry_packages:
            errors.append(
                f"{where}: apps do not match the packages in {download} "
                f"({doc.get('packages')!r})")

    for path in sorted(sources.glob("*.json")):
        if path.name != "catalog.json" and path.name not in referenced:
            errors.append(
                f"docs/sources/{path.name}: configuration file is not listed "
                "in catalog.json")
    return errors, len(entries)


def main():
    errors, count = validate_catalog()
    if errors:
        print("Catalog validation failed:", file=sys.stderr)
        for error in errors:
            print(f"  - {error}", file=sys.stderr)
        return 1
    print(f"Catalog OK: {count} configuration(s) validated.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
