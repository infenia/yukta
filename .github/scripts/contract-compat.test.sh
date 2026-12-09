#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
# SPDX-FileCopyrightText: 2026 Infenia Private Limited
#
# Table test for contract-compat.py: which schema changes pass as additions and which break clients.
set -euo pipefail

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
failures=0

base='{"type":"object","required":["id"],"properties":{"id":{"type":"string"},
  "status":{"type":"string","enum":["A","B"]},"tags":{"type":"array","items":{"type":"string"}}}}'

# check <name> <in|out> <want exit> <new schema>
check() {
  printf '%s' "$base" >"$work/old.json"
  printf '%s' "$4" >"$work/new.json"
  set +e
  got=$(python3 "$here/contract-compat.py" "$work/old.json" "$work/new.json" "$2")
  code=$?
  set -e
  if [ "$code" != "$3" ]; then
    echo "FAIL $1: want exit $3, got $code: $got"
    failures=$((failures + 1))
  fi
}

check "unchanged" out 0 "$base"
check "new optional property" in 0 '{"type":"object","required":["id"],"properties":{"id":{"type":"string"},
  "status":{"type":"string","enum":["A","B"]},"tags":{"type":"array","items":{"type":"string"}},"x":{"type":"integer"}}}'
check "new enum value" out 0 '{"type":"object","required":["id"],"properties":{"id":{"type":"string"},
  "status":{"type":"string","enum":["A","B","C"]},"tags":{"type":"array","items":{"type":"string"}}}}'
check "removed property" out 1 '{"type":"object","required":["id"],"properties":{"id":{"type":"string"},
  "status":{"type":"string","enum":["A","B"]}}}'
check "removed enum value" in 1 '{"type":"object","required":["id"],"properties":{"id":{"type":"string"},
  "status":{"type":"string","enum":["A"]},"tags":{"type":"array","items":{"type":"string"}}}}'
check "changed item type" out 1 '{"type":"object","required":["id"],"properties":{"id":{"type":"string"},
  "status":{"type":"string","enum":["A","B"]},"tags":{"type":"array","items":{"type":"integer"}}}}'
check "new required input" in 1 '{"type":"object","required":["id","status"],"properties":{"id":{"type":"string"},
  "status":{"type":"string","enum":["A","B"]},"tags":{"type":"array","items":{"type":"string"}}}}'
check "new required output" out 0 '{"type":"object","required":["id","status"],"properties":{"id":{"type":"string"},
  "status":{"type":"string","enum":["A","B"]},"tags":{"type":"array","items":{"type":"string"}}}}'
check "output no longer always sent" out 1 '{"type":"object","properties":{"id":{"type":"string"},
  "status":{"type":"string","enum":["A","B"]},"tags":{"type":"array","items":{"type":"string"}}}}'

if [ "$failures" -gt 0 ]; then
  echo "$failures case(s) failed"
  exit 1
fi
echo "contract-compat: all cases pass"
