#!/bin/sh
# Runs every Java test and prints one line per test class.
cd "$(dirname "$0")"
./gradlew test --continue -q; code=$?
python3 - <<'P'
import glob, re
for f in sorted(glob.glob('*/build/test-results/test/*.xml')):
    n, t, s, x, e, d = re.search(r'<testsuite name="([^"]+)" tests="(\d+)" skipped="(\d+)" failures="(\d+)" errors="(\d+)" .*?time="([\d.]+)"', open(f).read()).groups()
    print(f'{n}: {t} tests, {int(x) + int(e)} failed, {d} s')
P
exit $code
