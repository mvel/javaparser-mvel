/*
 * Copyright (C) 2007-2010 Júlio Vilmar Gesser.
 * Copyright (C) 2011, 2013-2026 The JavaParser Team.
 *
 * This file is part of JavaParser.
 *
 * JavaParser can be used either under the terms of
 * a) the GNU Lesser General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 * b) the terms of the Apache License
 *
 * You should have received a copy of both licenses in LICENCE.LGPL and
 * LICENCE.APACHE. Please refer to those files for details.
 *
 * JavaParser is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 */
package com.github.javaparser;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.printer.DefaultPrettyPrinterVisitor;
import com.github.javaparser.printer.SourcePrinter;
import com.github.javaparser.printer.configuration.DefaultPrinterConfiguration;
import com.github.javaparser.printer.configuration.PrinterConfiguration;
import org.junit.jupiter.api.Test;

/** MVEL maps the lines that it prints to those of its source with a printer of its own, in a package of its own. */
class SourcePrinterExtensionTest {

    private static class CountingPrinter extends SourcePrinter {

        int lines;

        CountingPrinter(PrinterConfiguration configuration) {
            super(configuration);
        }

        @Override
        public SourcePrinter println() {
            lines++;
            return super.println();
        }
    }

    private static class Visitor extends DefaultPrettyPrinterVisitor {

        Visitor(PrinterConfiguration configuration, SourcePrinter printer) {
            super(configuration, printer);
        }
    }

    @Test
    void aPrinterInAnotherPackageSeesWhatIsPrinted() {
        CompilationUnit cu = StaticJavaParser.parse("class Order { int total() { return 3; } }");
        PrinterConfiguration configuration = new DefaultPrinterConfiguration();
        CountingPrinter printer = new CountingPrinter(configuration);
        cu.accept(new Visitor(configuration, printer), null);
        assertEquals(cu.toString(), printer.toString());
        assertEquals(cu.toString().lines().count(), printer.lines);
    }
}
