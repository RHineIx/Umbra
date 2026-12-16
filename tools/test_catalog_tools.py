#!/usr/bin/env python3
"""Tests for validate_catalog.py and config_request.py (stdlib only)."""

import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import config_request
import validate_catalog

TOOLS = Path(__file__).resolve().parent


def sample_config(name="Example Pro", packages=("com.example.app",)):
    return {
        "format": "umbra.hooks",
        "schemaVersion": 1,
        "name": name,
        "packages": list(packages),
        "rules": [{
            "name": "Pro user", "lookup": "EXACT", "owner": "Lcom/example/App;",
            "method": "isProUser", "needle": "", "parameters": "",
            "matchParameters": False, "consecutive": False, "returnType": "Z",
            "flags": ["public"], "selection": "UNIQUE", "index": "",
            "action": "TRUE", "value": "", "count": "0", "opcodes": "",
        }],
    }


def write_catalog(sources, entries):
    (sources / "catalog.json").write_text(json.dumps({
        "schemaVersion": 1,
        "provider": {"name": "Umbra Sources"},
        "configs": entries,
    }), encoding="utf-8")


def entry_for(doc, filename="example-pro.json", version="1.0"):
    return {
        "name": doc["name"],
        "versionName": version,
        "apps": [{"packageName": p} for p in doc["packages"]],
        "downloadUrl": filename,
    }


class ValidateCatalogTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.sources = Path(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def test_valid_catalog(self):
        doc = sample_config()
        (self.sources / "example-pro.json").write_text(json.dumps(doc))
        write_catalog(self.sources, [entry_for(doc)])
        errors, count = validate_catalog.validate_catalog(self.sources)
        self.assertEqual(errors, [])
        self.assertEqual(count, 1)

    def test_name_and_package_mismatch(self):
        doc = sample_config()
        (self.sources / "example-pro.json").write_text(json.dumps(doc))
        entry = entry_for(doc)
        entry["name"] = "Other Name"
        entry["apps"] = [{"packageName": "com.other.app"}]
        write_catalog(self.sources, [entry])
        errors, _ = validate_catalog.validate_catalog(self.sources)
        self.assertTrue(any("does not match the configuration name" in e for e in errors))
        self.assertTrue(any("apps do not match" in e for e in errors))

    def test_orphan_and_missing_files(self):
        doc = sample_config()
        (self.sources / "orphan.json").write_text(json.dumps(doc))
        write_catalog(self.sources, [entry_for(doc, filename="missing.json")])
        errors, _ = validate_catalog.validate_catalog(self.sources)
        self.assertTrue(any("is missing" in e for e in errors))
        self.assertTrue(any("not listed" in e for e in errors))

    def test_download_url_must_be_plain_filename(self):
        doc = sample_config()
        write_catalog(self.sources, [entry_for(doc, filename="../evil.json")])
        errors, _ = validate_catalog.validate_catalog(self.sources)
        self.assertTrue(any("plain .json filename" in e for e in errors))

    def test_invalid_rule_and_duplicate_keys(self):
        doc = sample_config()
        doc["rules"][0]["action"] = "EXPLODE"
        errors = validate_catalog.validate_config_document(doc, "x.json")
        self.assertTrue(any("action must be one of" in e for e in errors))
        errors = []
        self.assertIsNone(validate_catalog.load_json('{"a":1,"a":2}', "x", errors))
        self.assertTrue(any("duplicate key" in e for e in errors))


ISSUE_BODY = """### Configuration name

Example Pro

### Configuration version

1.0

### Tested app version

4.2.1

### What does it do?

Unlocks Pro.

### Configuration JSON

```json
{json}
```

### Notes for the reviewer

_No response_

### Checklist

- [x] I tested this configuration
"""


class ConfigRequestTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        self.sources = self.root / "docs" / "sources"
        self.sources.mkdir(parents=True)
        write_catalog(self.sources, [])
        # The tool resolves paths from its own location, so run a copy of it
        # inside the temporary tree.
        self.tools_copy = self.root / "tools"
        self.tools_copy.mkdir()
        for name in ("validate_catalog.py", "config_request.py"):
            (self.tools_copy / name).write_text((TOOLS / name).read_text())

    def tearDown(self):
        self.tmp.cleanup()

    def run_copied_tool(self, body, issue="7"):
        env = dict(os.environ, ISSUE_BODY=body, ISSUE_NUMBER=issue)
        return subprocess.run(
            [sys.executable, str(self.tools_copy / "config_request.py")],
            env=env, cwd=self.root, capture_output=True, text=True)

    def test_parse_issue_body(self):
        sections = config_request.parse_issue_body(
            ISSUE_BODY.format(json=json.dumps(sample_config())))
        self.assertEqual(sections["Configuration name"], "Example Pro")
        self.assertIn('"umbra.hooks"', sections["Configuration JSON"])

    def test_add_then_update(self):
        body = ISSUE_BODY.format(json=json.dumps(sample_config()))
        result = self.run_copied_tool(body)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("action=add", result.stdout)
        catalog = json.loads((self.sources / "catalog.json").read_text())
        self.assertEqual(catalog["configs"][0]["downloadUrl"], "example-pro.json")
        self.assertTrue((self.sources / "example-pro.json").is_file())

        updated = sample_config()
        updated["rules"][0]["method"] = "isPremium"
        body = ISSUE_BODY.format(json=json.dumps(updated)).replace(
            "### Configuration version\n\n1.0", "### Configuration version\n\n1.1")
        result = self.run_copied_tool(body, issue="9")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("action=update", result.stdout)
        catalog = json.loads((self.sources / "catalog.json").read_text())
        self.assertEqual(len(catalog["configs"]), 1)
        self.assertEqual(catalog["configs"][0]["versionName"], "1.1")

    def test_name_mismatch_is_rejected(self):
        body = ISSUE_BODY.format(json=json.dumps(sample_config(name="Different")))
        result = self.run_copied_tool(body)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("does not match", result.stderr)


if __name__ == "__main__":
    unittest.main()
