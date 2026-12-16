#!/usr/bin/env python3
"""Turn an approved "add configuration" issue into catalog files.

Reads the issue form body from the ISSUE_BODY environment variable, writes
the configuration into docs/sources/, updates docs/sources/catalog.json, and
prints key=value lines (also appended to $GITHUB_OUTPUT when set) describing
what changed. The workflow then commits the result and opens a pull request;
nothing is published without a maintainer merging that PR.

An issue whose configuration name already exists in the catalog updates that
entry in place (same file, new content/version/packages).
"""

import json
import os
import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from validate_catalog import SOURCES, load_json, validate_config_document

# Headings produced by .github/ISSUE_TEMPLATE/add-config.yml. Keep in sync.
FIELDS = {
    "name": "Configuration name",
    "version": "Configuration version",
    "app_version": "Tested app version",
    "description": "What does it do?",
    "json": "Configuration JSON",
    "notes": "Notes for the reviewer",
}


def parse_issue_body(body):
    """Split an issue-form body into {heading: text} sections."""
    sections = {}
    current, lines = None, []
    for line in (body or "").splitlines():
        match = re.match(r"^###\s+(.+?)\s*$", line)
        if match:
            if current is not None:
                sections[current] = "\n".join(lines).strip()
            current, lines = match.group(1), []
        elif current is not None:
            lines.append(line)
    if current is not None:
        sections[current] = "\n".join(lines).strip()
    return sections


def extract_json(text):
    """Accept the JSON as pasted, with or without a ```json fence."""
    text = (text or "").strip()
    fence = re.match(r"^```(?:json)?\s*\n(.*?)\n?```\s*$", text, re.DOTALL)
    if fence:
        text = fence.group(1).strip()
    return text


def slugify(name, issue_number):
    slug = re.sub(r"[^a-z0-9]+", "-", name.lower()).strip("-")
    return slug or f"config-{issue_number}"


def fail(message):
    print(f"error: {message}", file=sys.stderr)
    return 1


def main():
    body = os.environ.get("ISSUE_BODY", "")
    issue_number = os.environ.get("ISSUE_NUMBER", "0")
    sections = parse_issue_body(body)

    values = {}
    for key, heading in FIELDS.items():
        value = sections.get(heading, "").strip()
        if value == "_No response_":
            value = ""
        values[key] = value
    for key in ("name", "version", "app_version", "description", "json"):
        if not values[key]:
            return fail(f'the issue is missing the "{FIELDS[key]}" field; '
                        "please edit the issue and fill in the template")

    errors = []
    doc = load_json(extract_json(values["json"]), "submitted configuration", errors)
    if doc is None:
        return fail(errors[0] + "; paste the exported .json file contents exactly")
    errors = validate_config_document(doc, "submitted configuration")
    if errors:
        return fail("; ".join(errors))
    if doc["name"].strip() != values["name"]:
        return fail(
            f'the form name "{values["name"]}" does not match the name inside '
            f'the JSON "{doc["name"]}"; make them identical')
    if len(values["version"]) > 32 or any(c.isspace() for c in values["version"]):
        return fail("configuration version must be short and contain no spaces, e.g. 1.0")

    catalog_path = SOURCES / "catalog.json"
    errors = []
    catalog = load_json(catalog_path.read_text(encoding="utf-8"), "catalog.json", errors)
    if catalog is None:
        return fail(errors[0])
    entries = catalog.setdefault("configs", [])

    existing = next(
        (e for e in entries
         if isinstance(e, dict) and str(e.get("name", "")).strip().lower()
         == doc["name"].strip().lower()),
        None,
    )
    if existing is not None:
        filename, action = existing["downloadUrl"], "update"
        existing["name"] = doc["name"]
        existing["versionName"] = values["version"]
        existing["apps"] = [{"packageName": p} for p in doc["packages"]]
    else:
        action = "add"
        taken = {e.get("downloadUrl") for e in entries if isinstance(e, dict)}
        filename = f"{slugify(doc['name'], issue_number)}.json"
        if filename in taken or (SOURCES / filename).exists():
            filename = f"{slugify(doc['name'], issue_number)}-{issue_number}.json"
        entries.append({
            "name": doc["name"],
            "versionName": values["version"],
            "apps": [{"packageName": p} for p in doc["packages"]],
            "downloadUrl": filename,
        })

    entries.sort(key=lambda e: str(e.get("name", "")).lower())
    (SOURCES / filename).write_text(
        json.dumps(doc, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    catalog_path.write_text(
        json.dumps(catalog, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")

    outputs = {
        "action": action,
        "config_name": doc["name"],
        "config_file": filename,
        "config_version": values["version"],
        "app_version": " ".join(values["app_version"].split()),
        "packages": ", ".join(doc["packages"]),
    }
    # Description/notes go to a file: they are multi-line and untrusted, so
    # the workflow must never interpolate them into a shell command.
    Path("config-request-description.txt").write_text(
        values["description"] + ("\n\n" + values["notes"] if values["notes"] else "") + "\n",
        encoding="utf-8")
    lines = [f"{key}={value}" for key, value in outputs.items()]
    print("\n".join(lines))
    github_output = os.environ.get("GITHUB_OUTPUT")
    if github_output:
        with open(github_output, "a", encoding="utf-8") as handle:
            handle.write("\n".join(lines) + "\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
