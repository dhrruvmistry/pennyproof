#!/bin/sh
# Measures everything the results page shows: the five real servers first, on a quiet machine, then the simulator.
set -e
cd "$(dirname "$0")"
./gradlew -q :sim:installDist :server:installDist
out=web/src/results
mkdir -p $out
CLASSES=$(ls server/build/install/server/lib/*.jar | paste -sd: -)
"${JAVA_HOME:+$JAVA_HOME/bin/}java" -cp "$CLASSES" io.pennyproof.server.Bench 10 30 > $out/servers.json
sim=sim/build/install/sim/bin/sim
$sim --runs "${RUNS:-100000}" --json $out/chaos.json
for bug in SKIP_FSYNC FORGET_VOTE TWO_OF_FIVE STALE_READ NO_DUPLICATE_CHECK; do
  $sim --runs 10000 --bug $bug --json $out/$bug.json
done
$sim --runs 100000 --bug OLD_TERM_COMMIT --json $out/OLD_TERM_COMMIT.json
