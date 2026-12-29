# Incremental cache of the resolved types

This describes a change of the symbol solver, and the evidence that it is faster and does not introduce regressions. It
compares `9f5b5a9`, the last commit before the change ("before"), with `d3050bb`, its last commit that touches the main code
("after"). Everything here can be [reproduced](#how-to-reproduce).

The change is made of three commits, that can be reviewed one at a time. Each of them builds and passes its tests:

1. the corrections of what is resolved, without any cache;
2. a faster search of the declarations of types;
3. the cache, that is "after".

The numbers below are about the three of them together.

The commits that follow correct the inference of generic types, that the comparison below showed to be wrong at times. They
have [their own numbers](#the-corrections-that-followed), and are **not** part of the other ones.

In short:

- **Speed.** Resolving the type of every node of a method of 441 lines while visiting it is 8–9 times faster, and about 3.5
  times faster if the visitor also replaces nodes, as a transpiler does. The gain grows with the length of the
  method. Resolving 60 source files of this project once is 1.35 times faster.
- **Memory.** Type solvers and ASTs with lambdas are no longer kept in memory forever.
- **What is slower.** Rewriting an expression with 100 operands (1.7–1.9 times), rewriting a chain of 100 `var` (1.1–1.2
  times), and each edit of the AST (up to 1.6 times, that is about 0.04 µs).
- **Regressions.** The 5,529 existing tests give the same result, and none of them was modified. Out of 357,314
  expressions of three projects, 2,477 are better and none is worse in all the runs. One that was sometimes right
  no longer was; [a later commit](#the-corrections-that-followed) makes it always right.
- **Size.** 55 files of the main code change (+3,436/−863). About half of it is one new class, `ResolvedTypesCache`.

## What changes

**Why.** The types were already stored in the nodes, but nothing removed them when the AST changed, so an edit could
leave wrong types behind. What was found while searching for a name was not stored at all: each search started from the
expression and went up to the root.

**What is stored.** The type of each expression, and the outcome of the search of each name in the blocks and in the type
declarations. A search goes up only until the first ancestor that was already asked for that name.

**What happens when the AST changes.** Only a mark is left on the changed node. The marks are examined the next time a
type is asked, and only what depends on the change is discarded:

| Change | What is discarded |
| --- | --- |
| Part of an expression | The expressions that contain it, not their other operands |
| A local variable or class | What follows it in the same body |
| A field, a method, a constructor, or a single import | The bodies that mention its name, in any compilation unit |
| The declaration of a type, or an import on demand | Everything |
| An expression that is moved inside its statement | Nothing in the expression that is moved |

The Javadoc of `ResolvedTypesCache` has the details.

The type of a call can depend also on where its result goes. That part is stored apart, and is discarded when anything changes:
the call itself does not have to be resolved again, only what the place adds to it. See [the target type](#the-target-type).

**Bugs that are fixed.** The audit that came with this change also corrects the scope of names, the types of expressions,
the choice of overloaded methods, the inference of generic methods and the lookup of types. Each has tests.

**Behaviour that changes on purpose.** Arithmetic on boxed types gives a primitive type, as the JLS says: `Integer + Integer`
is `int`.

## Performance

Median time in milliseconds, on a virtual machine with 4 cores and JDK 21, with each scenario in a JVM of its own and after
a warm-up of 8 seconds or more. The two versions run side by side. The absolute times vary a lot between rounds, usually by
20–50% and once by a factor of two, but the ratios are much more stable. Ratios between 0.8 and 1.25 should not be
considered a difference.

**A visitor, as in a transpiler.** It asks for the type of each node of a method with nested loops. The
second table also replaces nodes: operators with calls, and operands with casts.

| Visit | Before | After | Speed-up |
| --- | ---: | ---: | ---: |
| 70 lines | 2.1 | 1.0 | 2.1x |
| 116 lines | 6.5 | 1.9 | 3.4x |
| 223 lines | 33.0 | 6.4 | 5.1x |
| 441 lines | 220.6 | 24.6 | 9.0x |
| 20 nested loops, each `var` uses the previous two | 0.25 | 0.15 | 1.7x |

| Visit and rewrite | Before | After | Speed-up |
| --- | ---: | ---: | ---: |
| 70 lines | 1.9 | 1.3 | 1.5x |
| 116 lines | 4.7 | 2.8 | 1.7x |
| 223 lines | 20.9 | 8.3 | 2.5x |
| 441 lines | 112.3 | 29.6 | 3.8x |
| 223 lines, each `var` gets another type | 18.6 | 7.5 | 2.5x |

**Everything is resolved once, starting from the source.**

| | Before | After | Speed-up |
| --- | ---: | ---: | ---: |
| Snippet, a new solver each time | 3.5 | 1.8 | 1.9x |
| 25 independent statements | 1.7 | 0.4 | 4.5x |
| 100 independent statements | 64.3 | 1.3 | 48x |
| 500 independent statements | 7,912 | 10.7 | 738x |
| Sum of 300 terms | 656 | 5.8 | 113x |
| Chain of 100 calls | 28.2 | 17.5 | 1.6x |
| 4 nested lambdas | 3.8 | 2.6 | 1.5x |
| 40 streams with lambdas | 112 | 41.3 | 2.7x |
| Class with 300 fields and 300 methods | 124 | 42.2 | 2.9x |
| Field inherited through 40 classes | 96.4 | 35.7 | 2.7x |
| 60 real source files | 3,857 | 2,858 | 1.35x |
| 60 real source files, in a JVM that has just started | 5,593 | 4,151 | 1.35x |

The large ratios are for long methods, where the time grew with the cube of the number of statements. They are the worst cases
of the old version, not what to expect from normal code: that is the row of the real files.

**The AST is edited, and then something is resolved again.**

| | Before | After | Speed-up |
| --- | ---: | ---: | ---: |
| A literal, then its statement | 1.06 | 0.25 | 4.2x |
| A literal, then everything | 97.0 | 0.61 | 160x |
| A field that nobody uses, then everything | 120.8 | 0.84 | 144x |
| A field that is used everywhere, then everything | 113.3 | 16.1 | 7.0x |
| The superclass, then everything | 176.2 | 27.5 | 6.4x |
| 200 expressions rewritten one at a time | 25.2 | 5.8 | 4.4x |
| A real source file, then everything | 84.4 | 0.08 | 1,120x |

**Memory.** The heap retained by 60 files once they are resolved goes from 223 to 168 MB. In addition, the old version keeps
each type solver and each AST with lambdas in a static map that is never emptied. After resolving the 60 files a few times
with a new solver, a full garbage collection leaves 732 MB before and 74 MB after. With a heap of 2 GB the old version slows
down from 4 to 26 seconds for each pass: that is due to this leak, and is not included in the tables.

For the edits, "before" includes removing all the stored types from the nodes: it is the cheapest way of having the right
ones after a change, as that version does not notice it.

### Where it is slower

| | Before | After | |
| --- | ---: | ---: | ---: |
| Rewriting a sum of 100 terms | 1.4 | 2.6 | 1.7–1.9x slower |
| Rewriting 100 `var`, each inferred from the previous one | 1.3 | 1.5 | 1.1–1.2x slower |
| 1,000 edits when nothing was resolved | 0.052 | 0.080 | 1.4–1.5x slower |
| 1,000 fields renamed | 0.065 | 0.107 | 1.4–1.6x slower |

The first one is the worst case of the rules: each replacement changes the type of all the expressions that contain it. The
last two are the cost of leaving a mark on each change, for the programs that edit an AST and do not resolve anything.
Parsing does not take longer. No scenario of those that were tried is more than twice as slow.

## Evidence that there are no regressions

### The existing tests

| | Before | After |
| --- | ---: | ---: |
| Tests of the full build | 5,529 | 5,669 |
| Failures | 0 | 0 |
| Skipped | 42 | 42 |

Compared one by one, the 5,529 tests are all still there and have the same outcome. No existing test file was modified or
deleted. The 110 tests of the `AlsoSlowTests` profile pass too.

### The types of real code, with javac as the judge

`scripts/compare-resolution.sh` asks both versions for the type of every expression of a project, and compares it with the
one of javac. Each version ran four times, and each expression counts with its worst outcome.

| | JavaParser | | commons-lang3 3.17.0 | | Guava 33.6.0 | |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| | before | after | before | after | before | after |
| Same type as javac | 128,701 | 129,486 | 51,188 | 51,998 | 107,908 | 108,185 |
| A wildcard on the right type | 1,439 | 1,607 | 68 | 72 | 139 | 139 |
| Other type arguments | 5,154 | 5,228 | 1,225 | 1,244 | 6,641 | 6,650 |
| Other type | 221 | 243 | 164 | 90 | 1,043 | 1,024 |
| Not resolved | 1,186 | 137 | 836 | 77 | 579 | 312 |
| *Not the same in all the runs* | 169 | 0 | 218 | 2 | 60 | 56 |
| **Better than before** | | 1,236 | | 850 | | 391 |
| **Worse in all the runs** | | **0** | | **0** | | **0** |
| Worse in some of the runs | | 0 | | 0 | | 7 |

"Other type" and "Other type arguments" grow slightly in some columns because expressions that could not be resolved now
have a type, although not always the right one.

**Why some types are not the same in all the runs.** Both versions iterate over hash sets whose order depends on the identity
hash codes, and replace the type variables one at a time, by name. When a method that has type parameters `<I, O>` is called
with arguments of types `O` and `R`, replacing `I` with `O` and then `O` with `R` gives `<R, R>`; the other order gives the
right `<O, R>`. This existed before, and is corrected by [a later commit](#the-corrections-that-followed). In consequence a
small difference between two runs does not prove anything. For the 7 expressions of Guava, resolving each of them 300 times
from scratch gives:

| | Right, before | Right, after | Not resolved, before | Not resolved, after |
| --- | ---: | ---: | ---: | ---: |
| `Multimaps:1585`, the call | 0 | 0 | 222 | 218 |
| `Multimaps:1587`, the lambda | 0 | 0 | 221 | 206 |
| `Multimaps:1587`, its body | 79 | 84 | 221 | 216 |
| `Multimaps:1587`, `entry.getKey()` | 165 | 166 | 135 | 134 |
| `Multimaps:1587`, `entry` | 0 (143 a wildcard) | 0 (152 a wildcard) | 0 | 0 |
| `Multimaps:1881` | 194 | 206 | 0 | 0 |
| **`StandardTable:927`** | **35** | **0** | 0 | 0 |

The first six are the same as before. The last one is a real, although small, regression: it was right about once in nine
times, and now it never is, as some of the type arguments are always wrong. Its cause is that the class and the method that is
called both have a type parameter `V`, and the inference identified them by name.

### The corrections that followed

- Type parameters are told apart by their declaration instead of by their name, and are replaced simultaneously. The inference
  of the methods, of the diamonds and of the method references is now the same code.
- The ancestors of local and anonymous classes and of enums are found.
- A local class is only visible in the block that declares it.
- A lambda that is returned by another one, or whose interface inherits its method, gets the types of its parameters.

The same comparison with `9f5b5a9` ("before"), for these corrections together ("now"):

| | JavaParser | | commons-lang3 3.17.0 | | Guava 33.6.0 | |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| | before | now | before | now | before | now |
| Same type as javac | 128,702 | 129,999 | 51,188 | 52,174 | 107,908 | 109,953 |
| A wildcard on the right type | 1,439 | 1,603 | 68 | 76 | 139 | 193 |
| Other type arguments | 5,153 | 4,766 | 1,225 | 1,129 | 6,634 | 5,260 |
| Other type | 221 | 221 | 164 | 53 | 1,043 | 754 |
| Not resolved | 1,186 | 112 | 836 | 49 | 586 | 150 |
| *Not the same in all the runs* | 182 | 0 | 211 | 0 | 80 | 0 |
| **Better than before** | | 1,760 | | 1,031 | | 2,301 |
| **Worse in all the runs** | | **0** | | **0** | | **5** |

Four of the 5 expressions of Guava are only written in another way: what is read from an `Entry<K, ? extends Collection<V>>` is
now a `Collection<V>`, that is what it can be used as, instead of `? extends Collection<V>`. The other one is a regression:
`Maps.valuePredicateOnEntries(equalTo(obj))` in `StandardTable:656` has `Object` instead of `V` among its type arguments. The
right one follows from the type that the result is assigned to, which is now considered: see [the target type](#the-target-type).

The types that five existing tests expect are changed: a diamond has its type arguments (3 tests), a `Consumer<? super T>` is
now a `Consumer<? super Integer>`, and an expression of type `? extends Node` is a `Node`.

**MVEL.** The 5,370 tests of its core and the ones of its other modules pass with this version, compiling with javac and
straight to bytecode. The outcome of three programs in its tests had to be updated: they are now compiled or coerced, as
similar programs already were.

**Speed.** Every scenario of the benchmark was run with the three versions (`MILLIS=3000 ROUNDS=2`). "Now" takes as long as "after", within the
noise of the measure, or less: the visit of the method of 441 lines goes from 308 ms before, to 44 ms after, to 22 ms now. The
machine was slower than for the tables above, so that only the numbers of the same run can be compared.

### The target type

`List<Object> l = List.of("a")` is right in Java because the type of the call depends on where its result goes. The solver now
considers it, for a call whose result is assigned, returned or passed to another method. A target that does not fit the
arguments is ignored: `List.of("a")` is still a `List<String>` if it is assigned to a `List<Integer>`. Overloaded methods are
chosen as before.

Compared with the version before this change, over all the expressions of the three projects:

| | JavaParser | | commons-lang3 3.17.0 | | Guava 33.6.0 | |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| | without | with | without | with | without | with |
| Same type as javac | 129,999 | 130,942 | 52,174 | 52,210 | 109,953 | 110,284 |
| Other type arguments | 4,766 | 3,840 | 1,129 | 1,094 | 5,260 | 4,932 |
| **Better** | | 944 | | 36 | | 331 |
| **Worse** | | **0** | | **0** | | **0** |

It takes more time in two cases, measured when the JVM is warm: about 1.3 times as long for streams with lambdas whose result is
collected, and 2 to 8 times as long for a call with 50 to 1,000 arguments that are other generic calls, if each of them is edited
and then asked for its type (74 ms for 100 arguments, 2.2 s for 1,000). Without edits such a call takes as long as before. The
other scenarios of the benchmark do not change beyond the noise.

**What nothing determines.** A type parameter that neither the arguments nor the target give a type to is its bound, or `Object`,
as in Java: `var l = List.of()` is a `List<Object>` and not a `List<E>`. The types of several arguments are combined afterwards,
so that `Arrays.asList(List.of(), List.of(1))` is a `List<List<?>>`, whatever the order of the arguments. The common type of a
`List<Object>` and a `List<Integer>` was wrong too: it is a `List<?>`, and not a `List<Object>`.

A type parameter remains in the type if the solver only fails to know it, for example because it depends on a lambda. This makes
another 56 expressions of the three projects the same as with javac, and none worse.

**Diamonds.** The constructor of a diamond is inferred like a generic method, together with its arguments: in
`List<String> l = new ArrayList<>(List.of())` the types are `ArrayList<String>` and `List<String>`, and with `var` they are
`ArrayList<Object>` and `List<Object>`. It was `ArrayList`, without type arguments, and `List<E>`.
This makes another 1,110 expressions of the three projects the same as with javac, and none worse.

The lambdas and the method references among the arguments are considered too: `new Lazy<>(() -> 1)` is a `Lazy<Integer>`, and in
`new Pair<>("", s -> s.length())` the type of `s` is `String`. As in the specification there are two steps (JLS 18.5.2): the
types of the parameters of a lambda follow from the other arguments and from the target, and the rest from what the lambda
returns. The first step never looks into a lambda that needs it, hence it does not depend on what is asked first. Another
247 expressions of the three projects are the same as with javac, and none worse.

The parameters of a lambda that is passed to a method are found in the same way, as in
`Comparator<String> c = Comparator.comparing(s -> s.length())`, and `var s` is the same as `s` (JLS 15.27.1). If a parameter
depends on what another lambda of the call returns, as the last one of `toMap(s -> s, s -> s.length(), (m, n) -> m + n)`, that
one is considered first. The methods of a class are listed in the order of the source: which one is found for an argument
without a type, in code that does not compile, depended on their hash codes. Another 48 expressions of the three projects are
better, and none worse. 1,200 random sequences with such calls were successful.

A diamond that a lambda returns takes part in the inference of the call as well: with
`groupingBy(s -> s.length(), () -> new TreeMap<>(), toList())` strings are collected in a `TreeMap<Integer, List<String>>`. It was
a `TreeMap`, without type arguments. The same is true for `toCollection(ArrayDeque::new)`, and the type of a lambda or of a
method reference is now also the one that its place asks for. In `(Deque<E> z) -> new ArrayList<>(z)` the type of `z` is the
declared one; to look for it in the call could end in an endless recursion. Another 191 expressions of the three projects are
better, and none worse.

If that diamond has a lambda itself, as in `groupingBy(s -> s.length(), () -> new TreeMap<>((x, y) -> y - x), toList())`, the
bound of the type parameter that stands for the map says that `x` and `y` are integers. They were of type `Object`. The three
projects have no such code, and nothing changes in them.

A type parameter that is thrown, as in `<X extends Throwable> void run(Action<X> action) throws X`, is inferred from the
checked exceptions that the body of the lambda, or the method of the reference, can throw: `X` is `IOException` in
`run(() -> { throw new IOException(); })`, and `RuntimeException` if there are none. It was not known. What a `try` statement
catches, throws again, or closes is considered as the JLS says. A type parameter that a class without source throws was
replaced by its bound. The operands of a conditional expression such as `b ? new ArrayList<>() : null` are also typed with
their target now. Another 10 expressions of the three projects are better, and none worse.

A lambda or a method reference in a conditional expression that is passed to a method, as in `run(b ? () -> {} : r)`, has the
type of the parameter. It could not be resolved, and neither could the call. All the operands decide which overloaded method
is called.

### Edits compared with a fresh resolution

`IncrementalResolutionTest` and `DeclarationChangesTest` change an AST at random, resolve some types between the changes, and
compare all of them with the ones of the same code parsed again. The build runs 100 random sequences of each. Another 600 and
400 were run on "after", and all of them were successful.

Later, 2 of 3,400 other sequences of `IncrementalResolutionTest` were not. In one of them a class was visible outside of the
block that declares it, which was wrong also without a cache. In the other one a `var` was used in its own initializer, which is
not valid Java. Both are corrected, and 3,600 new sequences were successful. The code that is edited now also has generic calls
whose type depends on their place, and 1,500 more sequences were successful with it.

Each rule of the table of [what is discarded](#what-changes) was also broken on purpose, to check that at least one test fails.

## Known limits

- **Not tested:** concurrent use of the same AST, and the speed with other JDKs than 21. The patch
  has not been reviewed in full by another person.
- **Changes that bypass the setters** are not noticed. Moving or replacing a node with the API of JavaParser is.
- These bugs existed before, and remain:
  - a call cannot be resolved if one of its arguments is a switch expression with a lambda, as in
    `run(switch (n) { case 1 -> () -> {}; default -> r; })`;
  - a type parameter that only the body of a lambda determines can remain unknown, e.g. in `f(x -> 1)`;
  - in code that does not compile: if a lambda calls a method that does not exist, whether the parameters of the other lambdas of
    the same call have a type can depend on what was asked before;
  - `call.setArgument(0, new EnclosedExpr(x))`, where `x` is the current argument, leaves `x` without a parent.

## How to reproduce

It needs bash, Python 3 and the libraries that a build of the project downloads. The revisions are built in a temporary
directory; with `OUT=<directory>` they are kept there, and are not built again the next time.

Speed. The default settings are for a quick look, as the warm-up is too short for some scenarios. The tables come from
`MILLIS=4000 ROUNDS=2`, and `MILLIS=9000 ONLY='^cold'` for what is resolved once:

```bash
scripts/benchmark-resolution.sh 9f5b5a9 d3050bb
```

```bash
MILLIS=4000 ROUNDS=2 scripts/benchmark-resolution.sh 9f5b5a9 d3050bb
```

Types, for JavaParser itself (it takes about ten minutes) and for the sources of any other project. It fails if there is an
expression that is worse in all the runs, which can also happen by chance:

```bash
RUNS=4 scripts/compare-resolution.sh 9f5b5a9 d3050bb
```

```bash
RUNS=4 SOURCES=<sources> LIBS=<jars separated by colons> scripts/compare-resolution.sh 9f5b5a9 d3050bb
```

The tables of commons-lang3 and Guava use the sources that are published with their jars. The `module-info.java` of Guava has to be removed from its sources first.

More random edits:

```bash
./mvnw test -pl javaparser-symbol-solver-testing -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest='IncrementalResolutionTest,DeclarationChangesTest' -DrandomEditSeeds=1000 -DrandomEditFirstSeed=100000
```

The benchmark (`ResolutionBenchmark`) and the comparison (`ResolutionComparison`) are in the test sources of
`javaparser-symbol-solver-testing`. They are not tests, and the build does not run them.
