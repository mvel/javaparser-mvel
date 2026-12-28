This project is a fork of javaparser (https://github.com/javaparser/javaparser).

This fork holds what [MVEL3](https://github.com/mvel/mvel) needs of the parser and the symbol solver: places where an AST can be extended, and corrections. The nodes of MVEL and DRL are **not** here.

## How MVEL extends the AST

The nodes, their metamodel, their visitors and the generators of these are in the MVEL repository, in the modules `mvel3-ast` and `mvel3-generators`. This fork must not contain a class of theirs, nor may they add one to a package of this fork: a package in two jars does not work on the module path, and a class in two jars is taken from whichever comes first.

What this fork offers to them:

- `visitExtensionNode` of `GenericVisitor` and `VoidVisitor`, which a node that JavaParser does not know calls in its `accept`
- `MetaModelRegistry`, where the metamodel of such nodes is registered
- `setFactory` of `CloneVisitor`, `EqualsVisitor` and `HashCodeVisitor`, to replace them by visitors that know such nodes
- the `protected` constructors of the metamodel classes and of `SourcePrinter`

The code generators (`javaparser-core-generators`, `javaparser-core-metamodel-generator`) know the nodes of JavaParser only. Other changes in generated files are made by hand and have to be ported when rebasing onto a newer JavaParser release.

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
