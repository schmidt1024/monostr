#!/usr/bin/env bash
# Release day of 1.0.0, not before: takes «beta» out of the store texts, README.md and the website.
# The badge in the app needs no step, it follows the version name (android/app/build.gradle.kts, isBeta).
# Usage: scripts/drop-beta-texts.sh [ROOT]   (ROOT defaults to the repository)
# Checks every place first and changes nothing unless all of them are found. Steps around it:
# docs/release/1.0.0-steps.md. Test: scripts/test_drop_beta_texts.sh
set -euo pipefail
root="${1:-$(cd "$(dirname "$0")/.." && pwd)}"
python3 - "$root" <<'PY'
import glob, os, re, sys

root = sys.argv[1]
BETA = re.compile(r"beta|bêta|бета", re.IGNORECASE)
missing, writes = [], {}

def read(path):
    with open(path, encoding="utf-8") as f:
        return f.read()

def replace_once(path, old, new, what):
    text = writes.get(path)
    if text is None:
        text = read(path)
    if text.count(old) != 1:
        missing.append(f"{os.path.relpath(path, root)}: {what}")
        return
    writes[path] = text.replace(old, new)

# store texts: the last line names the beta, an empty line stands before it (found by place, not by sentence)
stores = sorted(glob.glob(os.path.join(root, "fastlane/metadata/android/*/full_description.txt")))
if len(stores) != 8:
    missing.append(f"fastlane/metadata/android: 8 store texts expected, {len(stores)} found")
for path in stores:
    lines = read(path).rstrip("\n").split("\n")
    if len(lines) < 3 or not BETA.search(lines[-1]) or lines[-2] != "" or BETA.search("\n".join(lines[:-1])):
        missing.append(f"{os.path.relpath(path, root)}: last line is not the beta sentence after an empty line")
        continue
    writes[path] = "\n".join(lines[:-2]) + "\n"

replace_once(os.path.join(root, "README.md"), "Monostr is in beta.\n\n", "", "the line «Monostr is in beta.»")

site = os.path.join(root, "site/index.html")
replace_once(site, '        <span class="badge">Public beta</span>\n', "", "the badge «Public beta»")
replace_once(site, " Public beta.\">", "\">", "«Public beta.» at the end of the meta description")
replace_once(site, "<p><strong>Beta:</strong> tips are real Monero", "<p>Tips are real Monero", "the label «Beta:» of the warning")

if missing:
    print("Nothing changed. Not found:", file=sys.stderr)
    for m in missing:
        print("  " + m, file=sys.stderr)
    sys.exit(1)
for path, text in writes.items():
    with open(path, "w", encoding="utf-8") as f:
        f.write(text)
print(f"beta texts dropped in {len(writes)} files; read the diff before you commit")
PY
