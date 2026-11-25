#!/bin/sh
# Record what the desktop scanner (unredact.tools, --fast = metadata only) reports for each fixture.
# The Kotlin parity test asserts the app finds at least the same (severity, title) pairs.
set -e
V="$(cd "$(dirname "$0")" && pwd)/.venv/bin"
cd "$(dirname "$0")/../app/src/test/resources/fixtures"
for f in leaky.jpg ai.png exif.webp phone.heic appended.jpg rotated.jpg clean.jpg; do
  "$V/unredact.tools" scan --json --fast "$f" | "$V/python" -I -c '
import json, sys
d = json.load(sys.stdin); d = d[0] if isinstance(d, list) else d
for f in d["findings"]:
    if f["severity"] != "info": print(f["severity"].upper() + "\t" + f["title"])' > "$f.golden.tsv"
done
