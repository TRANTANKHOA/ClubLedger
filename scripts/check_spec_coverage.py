#!/usr/bin/env python3
"""Fail if any JVM/Robolectric test file is not linked from at least one spec.

Kotlin adaptation of the spec-driven coverage gate (livepoll's original greps
tests/batch-*.yml ids; ClubLedger's suite is JUnit/Robolectric classes, where
the validator's `id:` anchors don't exist — so coverage is enforced at file
granularity). Rules:

  1. Every app/src/test/**/*.kt file (except Example* template scaffolds)
     must be referenced by at least one spec's `tests:` entry.
  2. Every referenced path must still exist (no stale links).

Run in CI (.github/workflows/specs.yml) and before committing new test files.
"""
import pathlib
import re
import sys

root = pathlib.Path(__file__).resolve().parent.parent

test_files = {
    str(p.relative_to(root))
    for p in (root / "app/src/test").rglob("*.kt")
    if not p.name.startswith("Example")
}

spec_text = (root / "specs" / "spec.yml").read_text()
linked = set(re.findall(r"^\s+- (app/src/[\w./-]+\.(?:kt|yml))(?:#\S+)?\s*$", spec_text, re.M))

missing = sorted(test_files - linked)
stale = sorted(p for p in linked if not (root / p).exists())
for tf in missing:
    print(f"FAIL test file {tf} has no spec linking it (add a spec with tests: {tf})")
for p in stale:
    print(f"FAIL spec links missing test file {p} (deleted or renamed?)")
if missing or stale:
    print(f"\nFAIL: {len(missing)} uncovered test file(s), {len(stale)} stale link(s)")
    sys.exit(1)
print(f"OK: all {len(test_files)} test files are spec-linked, no stale links")
