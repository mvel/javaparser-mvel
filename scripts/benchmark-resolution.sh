#!/usr/bin/env bash
# Compares how long several revisions take to resolve types, see ResolutionBenchmark.
#
# Usage: scripts/benchmark-resolution.sh <revision>...
#   MILLIS=700  time dedicated to measuring each scenario, after twice as much warm-up
#   ROUNDS=1    how many times each scenario is measured, in a JVM of its own
#   ONLY=regex  the scenarios to run
#   OUT=dir     where the revisions are built (it is reused) and the results are written
#
# The revisions are measured side by side, hence it needs a core for each of them.
set -euo pipefail
cd "$(dirname "$0")/.."
OUT=${OUT:-$(mktemp -d)}
MILLIS=${MILLIS:-700}
ROUNDS=${ROUNDS:-1}
BENCHMARK=com.github.javaparser.symbolsolver.benchmark.ResolutionBenchmark
BENCHMARK_FILE=$PWD/javaparser-symbol-solver-testing/src/test/java/$(echo $BENCHMARK | tr . /).java
LIBRARIES=$(find "${MAVEN_REPO:-$HOME/.m2/repository}" -name 'guava-33.6.0-jre.jar' -o -name 'javassist-3.31.0-GA.jar' \
    -o -name 'failureaccess-1.0.3.jar' | paste -sd: -)
mkdir -p "$OUT/results"
rm -f "$OUT"/results/*

for revision in "$@"; do
    build=$OUT/$(git rev-parse --short "$revision")
    if [ ! -d "$build/benchmark" ]; then
        mkdir -p "$build"
        git archive "$revision" | tar -xf - -C "$build"
        (cd "$build" && ./mvnw -B -ntp -q compile -pl javaparser-core,javaparser-symbol-solver-core)
    fi
    rm -rf "$build/benchmark"
    mkdir "$build/benchmark"
    javac -nowarn -d "$build/benchmark" "$BENCHMARK_FILE" \
        -cp "$build/javaparser-core/target/classes:$build/javaparser-symbol-solver-core/target/classes:$LIBRARIES"
done
# the project to resolve is the same for all the revisions
SOURCES=$OUT/$(git rev-parse --short "$1")/javaparser-symbol-solver-core/src/main/java

run() {
    local build=$OUT/$1
    shift
    java -Xss16m -Xms1g -Xmx2g -XX:+UseSerialGC \
        -cp "$build/benchmark:$build/javaparser-core/target/classes:$build/javaparser-symbol-solver-core/target/classes:$LIBRARIES" \
        $BENCHMARK "$SOURCES" "$@"
}

run "$(git rev-parse --short "$1")" 0 > "$OUT/scenarios"
echo memory >> "$OUT/scenarios"
for _ in $(seq "$ROUNDS"); do
    grep -E "${ONLY:-.}" "$OUT/scenarios" | while IFS= read -r scenario; do
        [ "$scenario" = memory ] && filter=memory || filter="\\Q$scenario\\E"
        for revision in "$@"; do
            id=$(git rev-parse --short "$revision")
            run "$id" "$MILLIS" "$filter" >> "$OUT/results/$id.tsv" 2>> "$OUT/results/$id.err" < /dev/null &
        done
        wait
    done
done

python3 -I - "$OUT/results" "$@" <<'PYTHON'
import statistics, subprocess, sys
results, revisions = sys.argv[1], sys.argv[2:]
ids = [subprocess.check_output(['git', 'rev-parse', '--short', r], text=True).strip() for r in revisions]
times = {}
for id in ids:
    for line in open(f'{results}/{id}.tsv'):
        name, time, _, resolved = line.rstrip('\n').split('\t')
        times.setdefault(name, {}).setdefault(id, []).append((float(time), resolved))
print(f"{'microseconds, median':76}" + ''.join(f'{r[:12]:>13}' for r in revisions) + '   speed-up of the last one, spread')
for name, by_id in times.items():
    medians = [statistics.median(t for t, _ in by_id[i]) if i in by_id else float('nan') for i in ids]
    spread = max(max(t for t, _ in v) / max(min(t for t, _ in v), 1e-9) for v in by_id.values())
    same = len({r for v in by_id.values() for _, r in v}) == 1
    print(f'{name:76}' + ''.join(f'{m:13.1f}' for m in medians)
          + f'   {medians[0] / medians[-1]:8.2f}x  {spread:5.2f}' + ('' if same else '  (not the same number of types)'))
PYTHON
