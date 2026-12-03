This project is a fork of javaparser (https://github.com/javaparser/javaparser).

This fork contains custom mvel3 AST nodes and visitor modifications to support parsing and processing of MVEL3 (https://github.com/mvel/mvel).

## How MVEL customizations are maintained

The javaparser code generators (`javaparser-core-generators`, `javaparser-core-metamodel-generator`) are **not** used for the MVEL customizations.
The generators are not aware of the MVEL nodes (e.g. nodes in a different package `org.mvel3.parser.ast`), so running them would break or drop the MVEL-specific code.

Instead, MVEL nodes, metamodels, visitors and other related changes are written and modified by hand (in practice, with the help of AI coding assistants).
When rebasing onto a newer javaparser release, port the MVEL changes manually in the same way.

## `patches/` directory

`patches/` contains the MVEL diffs as of javaparser 3.25.5 (the previous base of this fork) for the following hand-written files:

- `ConcreteSyntaxModel.java`
- `DefaultPrettyPrinterVisitor.java`
- `PrettyPrintVisitor.java`
- `TypeExtractor.java`
- `DefaultVisitorAdapter.java`

They are kept for reference only. **Do not apply them**: they do not apply to the current code base, and their changes have already been ported manually.

## CI on JDK 21

CI (`.github/workflows/maven_tests.yml`) runs the tests on JDK 17 and 21.
On JDK 21, `javaparser-symbol-solver-testing` is skipped, because the upstream symbol solver tests support JDK 18 at most:

- `AbstractSymbolResolutionTest.TestJdk` only knows JDK 8-18 and throws `IllegalStateException` on newer JDKs
- Ancestor assertions (e.g. for `ArrayList` / `List`) do not expect `java.util.SequencedCollection`, which was added in JDK 21

These tests are kept as they are in upstream to avoid conflicts when rebasing onto newer javaparser releases.
