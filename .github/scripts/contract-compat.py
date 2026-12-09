#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
# SPDX-FileCopyrightText: 2026 Infenia Private Limited
"""Fails when a JSON Schema contract changes in a way that breaks clients (E4 of the freeze plan).

Usage: contract-compat.py <base-ref>     compare the contracts below at <base-ref> with the work tree
       contract-compat.py <old> <new> <in|out>   compare two schema files (tests)

Additions pass: a new property, a new optional input, a new enum value in an output (clients are
tolerant readers). Everything else that a client could notice fails: a removed property or enum
value, a changed type, a new required input, an output that is no longer always sent, a removed
MCP tool. "in" is what clients write and the server reads; "out" is what the server writes.
OpenAPI is checked by oasdiff in the workflow, not here.
"""
import json
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SCHEMAS = {  # plugin and supervisor wire v1; the direction is seen from the client (plugin, engine)
    "plugin-spi/src/main/resources/schema/plugin/v1/manifest.schema.json": "in",
    "plugin-spi/src/main/resources/schema/plugin/v1/message-in.schema.json": "out",
    "plugin-spi/src/main/resources/schema/plugin/v1/message-out.schema.json": "in",
    "plugin-spi/src/main/resources/schema/supervisor/v1/directive.schema.json": "in",
    "plugin-spi/src/main/resources/schema/supervisor/v1/signal.schema.json": "out",
}
TOOLS = "mcp/tools.json"


def types(schema):
    t = schema.get("type")
    return set(t) if isinstance(t, list) else {t} if t else set()


def compare(old, new, way, path, out):
    if not isinstance(old, dict) or not isinstance(new, dict):
        return
    if types(old) and not types(old) <= types(new):
        out.append(f"{path}: type {sorted(types(old))} became {sorted(types(new))}")
    lost = set(old.get("enum", [])) - set(new.get("enum", [])) if "enum" in new else set()
    if lost:
        out.append(f"{path}: enum values removed: {sorted(lost)}")
    if way == "out" and "enum" not in old and "enum" in new:
        out.append(f"{path}: an output now limited to {new['enum']}")
    old_props, new_props = old.get("properties", {}), new.get("properties", {})
    for name in old_props:
        if name not in new_props:
            out.append(f"{path}.{name}: removed")
        else:
            compare(old_props[name], new_props[name], way, f"{path}.{name}", out)
    old_req, new_req = set(old.get("required", [])), set(new.get("required", []))
    if way == "in":
        for name in sorted(new_req - old_req):
            out.append(f"{path}.{name}: now required")
    else:
        for name in sorted(old_req - new_req):
            out.append(f"{path}.{name}: no longer always sent")
    for key in ("items", "additionalProperties"):
        compare(old.get(key), new.get(key), way, f"{path}[]" if key == "items" else path, out)
    for key in ("$defs", "definitions"):
        for name, sub in old.get(key, {}).items():
            compare(sub, new.get(key, {}).get(name), way, f"{path}#{name}", out)


def tools(old, new, out):
    for name, spec in sorted(old.items()):
        if name not in new:
            out.append(f"tool {name}: removed")
            continue
        compare(spec.get("input"), new[name].get("input"), "in", f"{name}(input)", out)
        compare(spec.get("output"), new[name].get("output"), "out", f"{name}(output)", out)


def at(ref, path):
    shown = subprocess.run(["git", "show", f"{ref}:{path}"], cwd=ROOT, capture_output=True, text=True)
    return json.loads(shown.stdout) if shown.returncode == 0 else None


def main(args):
    out = []
    if len(args) == 3:
        old, new = (json.loads(Path(p).read_text()) for p in args[:2])
        compare(old, new, args[2], "$", out)
    elif len(args) == 1:
        for path, way in SCHEMAS.items():
            old = at(args[0], path)
            if old is not None:
                compare(old, json.loads((ROOT / path).read_text()), way, path, out)
        old = at(args[0], TOOLS)
        if old is not None:
            tools(old, json.loads((ROOT / TOOLS).read_text()), out)
    else:
        print(__doc__, file=sys.stderr)
        return 2
    for line in out:
        print(f"breaking: {line}")
    return 1 if out else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
