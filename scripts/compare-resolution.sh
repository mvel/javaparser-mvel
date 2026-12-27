#!/usr/bin/env bash
# Compares the types that two revisions find for all the expressions of JavaParser itself, and uses javac to know which one
# is right when they differ, see ResolutionComparison.
#
# Usage: scripts/compare-resolution.sh <old revision> <new revision>
#   OUT=dir     where the revisions are built (it is reused) and the results are written
#   SOURCES=dir the project whose expressions are resolved, instead of JavaParser (at the old revision)
#   LIBS=path   the libraries that it needs
#   RUNS=3      how many times each revision is run
#
# Some types depend on the order of a hash set, in all the revisions. For that reason each run uses another way of
# generating the identity hash codes. An expression is worse than before if all the runs of the new revision are worse than
# all the ones of the old revision: the script fails if there is any. The expressions that are worse only in some of the
# runs are listed too, but nothing can be concluded without resolving them many more times.
set -euo pipefail
cd "$(dirname "$0")/.."
OUT=${OUT:-$(mktemp -d)}
RUNS=${RUNS:-3}
COMPARISON=com.github.javaparser.symbolsolver.benchmark.ResolutionComparison
FILE=$PWD/javaparser-symbol-solver-testing/src/test/java/$(echo $COMPARISON | tr . /).java
LIBRARIES=$(find "${MAVEN_REPO:-$HOME/.m2/repository}" -name 'guava-33.6.0-jre.jar' -o -name 'javassist-3.31.0-GA.jar' \
    -o -name 'failureaccess-1.0.3.jar' -o -name 'checker-qual-3*.jar' | paste -sd: -)${LIBS:+:$LIBS}
mkdir -p "$OUT/comparison"
OLD=$OUT/$(git rev-parse --short "$1")
SOURCES=${SOURCES:-$OLD/javaparser-core/src/main/java:$OLD/javaparser-symbol-solver-core/src/main/java}
# The old revision can need several minutes for the generated parser alone
GENERATED=$OLD/javaparser-core/target/generated-sources/javacc

for revision in "$1" "$2"; do
    build=$OUT/$(git rev-parse --short "$revision")
    if [ ! -d "$build/javaparser-symbol-solver-core/target/classes" ]; then
        mkdir -p "$build"
        git archive "$revision" | tar -xf - -C "$build"
        (cd "$build" && ./mvnw -B -ntp -q compile -pl javaparser-core,javaparser-symbol-solver-core > build.log)
    fi
done

for revision in "$1" "$2"; do
    id=$(git rev-parse --short "$revision")
    classpath=$OUT/$id/javaparser-core/target/classes:$OUT/$id/javaparser-symbol-solver-core/target/classes:$LIBRARIES
    mkdir -p "$OUT/comparison/$id"
    javac -nowarn -d "$OUT/comparison/$id" -cp "$classpath" "$FILE"
done
rm -f "$OUT"/comparison/*.tsv
HASH_CODES=(5 0 3 1)
for run in $(seq "$RUNS"); do
    pids=()
    for revision in "$1" "$2"; do
        id=$(git rev-parse --short "$revision")
        classpath=$OUT/$id/javaparser-core/target/classes:$OUT/$id/javaparser-symbol-solver-core/target/classes:$LIBRARIES
        java -XX:+UnlockExperimentalVMOptions -XX:hashCode="${HASH_CODES[$(((run - 1) % 4))]}" -Xss64m -Xmx4g \
            -cp "$OUT/comparison/$id:$classpath" $COMPARISON "$SOURCES" "$GENERATED" > "$OUT/comparison/$id-$run.tsv" &
        pids+=($!)
    done
    for pid in "${pids[@]}"; do
        wait "$pid"
    done
done

python3 -I - "$OUT/comparison" "$(git rev-parse --short "$1")" "$(git rev-parse --short "$2")" "$RUNS" <<'PYTHON'
import re, sys
from collections import Counter


def rows(path):
    with open(path, encoding="utf-8") as file:
        return [line.rstrip("\n").split("\t") for line in file]


def normalize(type):
    """The same type is written in several ways, and javac also prints annotations and captured types."""
    type = re.sub(r"@[\w.]+(\([^)]*\))? ?", "", type)
    type = re.sub(r"\S*\.Anonymous[-\w]*|<anonymous [^>]*(<.*>)?>", "<anonymous>", type)
    type = type.replace("<nulltype>", "null").replace("<null>", "null").replace("$", ".")
    type = re.sub(r"\? extends java\.lang\.Object(?=[,>])", "?", type)
    return type.replace(" ", "")


def erase(type):
    previous = None
    while type != previous:
        previous, type = type, re.sub(r"<[^<>]*>", "", type)
    return type


def verdict(type, expected):
    if not expected:
        return "unknown"
    if type == "UNRESOLVED":
        return "unresolved"
    if normalize(type) == normalize(expected):
        return "right"
    if erase(normalize(type)) == erase(normalize(expected)):
        return "other type arguments"
    # The symbol solver gives to the parameter of a lambda the wildcard of the functional interface: ? super String
    return "wildcard" if re.sub(r"^\?(super|extends)", "", erase(normalize(type))) == erase(normalize(expected)) \
        else "other type"


directory, *revisions, runs = sys.argv[1:]
old, new = ([rows(f"{directory}/{r}-{run + 1}.tsv") for run in range(int(runs))] for r in revisions)
for run in old + new:
    assert [row[:3] for row in run] == [row[:3] for row in old[0]]
VERDICTS = ["right", "wildcard", "other type arguments", "other type", "unresolved"]


def rank(row):
    if row[4]:
        return VERDICTS.index(verdict(row[3], row[4]))
    # javac has no type for it, such as an annotation or an array initializer
    return VERDICTS.index("unresolved") if row[3] == "UNRESOLVED" else 0


old_ranks, new_ranks = ([sorted(map(rank, versions)) for versions in zip(*all_runs)] for all_runs in (old, new))
known = [i for i, row in enumerate(old[0]) if row[4]]
print(f"{len(old[0])} expressions, javac has a type for {len(known)}\n")
print(f"{'compared with javac':28}{'old':>10}{'new':>10}")
# The worst type of all the runs
before, after = (Counter(ranks[i][-1] for i in known) for ranks in (old_ranks, new_ranks))
for i, name in enumerate(VERDICTS):
    print(f"{name:28}{before[i]:10}{after[i]:10}")
unstable = [sum(ranks[i][0] != ranks[i][-1] for i in known) for ranks in (old_ranks, new_ranks)]
print(f"{'(depends on the hash codes)':28}{unstable[0]:10}{unstable[1]:10}")

better = [i for i in range(len(old_ranks)) if new_ranks[i][-1] < old_ranks[i][-1]]
worse = [i for i in range(len(old_ranks)) if new_ranks[i][0] > old_ranks[i][-1]]
uncertain = [
    i
    for i in range(len(old_ranks))
    if new_ranks[i][0] <= old_ranks[i][-1] and (new_ranks[i][-1] > old_ranks[i][-1] or new_ranks[i][0] > old_ranks[i][0])
]
print(f"\nbetter than before: {len(better)}")
for title, expressions in (("worse than before", worse), ("worse in some of the runs", uncertain)):
    print(f"{title}: {len(expressions)}")
    for i in expressions:
        print("  ".join(old[0][i][:3]))
        for name, all_runs in (("old", old), ("new", new)):
            print(f"    {name}:   " + " or ".join(sorted({run[i][3] for run in all_runs})))
        print(f"    javac: {old[0][i][4]}")
sys.exit(1 if worse else 0)
PYTHON
