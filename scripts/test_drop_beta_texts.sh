#!/usr/bin/env bash
# Test of drop-beta-texts.sh on throwaway copies of the files it changes. Usage: scripts/test_drop_beta_texts.sh
set -euo pipefail
repo="$(cd "$(dirname "$0")/.." && pwd)"
script="$repo/scripts/drop-beta-texts.sh"
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
beta='beta|bêta|бета'
fail() { echo "FAIL: $*" >&2; exit 1; }

copy() { # copy DIR: the files the script touches
    mkdir -p "$1/site" "$1/fastlane/metadata"
    cp "$repo/README.md" "$1/"; cp "$repo/site/index.html" "$1/site/"
    cp -r "$repo/fastlane/metadata/android" "$1/fastlane/metadata/"
}
sums() { (cd "$1" && find . -type f | sort | xargs sha256sum); }

# 1: a clean run changes every place
copy "$tmp/a"
lines_before="$(wc -l < "$tmp/a/fastlane/metadata/android/en-US/full_description.txt")"
"$script" "$tmp/a" > /dev/null || fail "run 1 did not exit 0"
for f in "$tmp"/a/fastlane/metadata/android/*/full_description.txt; do
    grep -qiE "$beta" "$f" && fail "beta left in $f"
    grep -q 'https://monostr.com/privacy/' "$f" || fail "privacy line lost in $f"
    [ -n "$(tail -n 1 "$f")" ] || fail "$f ends with an empty line"
done
lines_after="$(wc -l < "$tmp/a/fastlane/metadata/android/en-US/full_description.txt")"
[ $((lines_before - lines_after)) -eq 2 ] || fail "en-US lost $((lines_before - lines_after)) lines, not 2"
grep -q 'Monostr is in beta' "$tmp/a/README.md" && fail "README still says beta"
grep -q 'Public beta' "$tmp/a/site/index.html" && fail "site still says Public beta"
grep -q '<strong>Beta:</strong>' "$tmp/a/site/index.html" && fail "site still has the Beta label"
grep -q '<p>Tips are real Monero on mainnet' "$tmp/a/site/index.html" || fail "the warning is gone or not capitalised"

# 2: a second run stops and changes nothing
before="$(sums "$tmp/a")"
"$script" "$tmp/a" > /dev/null 2>&1 && fail "run 2 exited 0"
[ "$before" = "$(sums "$tmp/a")" ] || fail "run 2 changed files"

# 3: one store text edited by hand: stop, change nothing anywhere
copy "$tmp/b"
f="$tmp/b/fastlane/metadata/android/tr-TR/full_description.txt"
sed -i '$ d' "$f"; echo "Another last sentence." >> "$f"
before="$(sums "$tmp/b")"
"$script" "$tmp/b" > /dev/null 2>&1 && fail "run 3 exited 0"
[ "$before" = "$(sums "$tmp/b")" ] || fail "run 3 changed files"

echo "ok: 3 cases"
