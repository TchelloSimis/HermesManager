#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${JAVA_HOME:?Set JAVA_HOME}" "${ANDROID_HOME:?Set ANDROID_HOME}"
export PATH="$JAVA_HOME/bin:$PATH"
export TZ=UTC
python3 -IB tools/bundle.py
python3 -B -m unittest discover -s bridge -v
# Both collectors have modules with the same names. Use separate processes.
(
    cd pace
    sandbox=$(mktemp -d "${TMPDIR:-${RUNNER_TEMP:-$PWD}}/pace-tests.XXXXXXXX")
    trap 'rmdir -- "$sandbox"' EXIT
    HOME="$sandbox" TMPDIR="$sandbox" python3 -B -m unittest discover -s . -v
)
bash android/build.sh check
python3 -B tests/activity/test_sql.py -v < android/build/queries.txt
python3 -IB -c 'import xml.etree.ElementTree as ET
from pathlib import Path
reports=[ET.parse(f).getroot() for f in Path("android/build/test-results/testDebugUnitTest").glob("TEST-*.xml")]
seen={x.attrib["classname"]+"."+x.attrib["name"] for r in reports for x in r.findall("testcase")}
if not reports or not all(all(int(r.get(k,0))==0 for k in ("skipped","failures","errors")) for r in reports): raise SystemExit("Missing, skipped or failed Android tests")
if sum(".NativeRender." in s for s in seen)<8 or sum(".ForecastRegression." in s for s in seen)<7: raise SystemExit("Android test suite incomplete")
print("Android tests:",len(seen))'
