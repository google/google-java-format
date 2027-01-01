/*
 * Copyright 2015 Google Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except
 * in compliance with the License. You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the License
 * is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express
 * or implied. See the License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.googlejavaformat.java;

import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;
import static com.google.common.truth.TruthJUnit.assume;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.assertThrows;

import com.google.common.base.Enums;
import com.google.common.io.CharStreams;
import com.google.googlejavaformat.java.JavaFormatterOptions.Style;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.lang.model.element.Modifier;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/// Integration test for google-java-format.
@RunWith(JUnit4.class)
public final class FormatterTest {

  @Rule public TemporaryFolder testFolder = new TemporaryFolder();

  @Test
  public void separatesFileHeaderFromPackage() throws Exception {
    Formatter formatter = new Formatter();
    String header = "/* Copyright 2026 Example */\n";
    String body = "package p;\n\nclass A {}\n";
    String expected = header + "\n" + body;
    assertThat(formatter.formatSource(header + body)).isEqualTo(expected);
    assertThat(formatter.formatSource(expected)).isEqualTo(expected);
    assertThat(formatter.formatSource(header.stripTrailing() + " " + body)).isEqualTo(expected);
  }

  @Test
  public void keepsPackageDocumentationWithAnnotations() throws Exception {
    String header = "// Copyright Example\n// Licensed under the Apache License\n";
    String pkg = "/** Package documentation. */\n@Deprecated\npackage p;\n";
    assertThat(new Formatter().formatSource(header + pkg)).isEqualTo(header + "\n" + pkg);
    assertThat(new Formatter().formatSource(pkg)).isEqualTo(pkg);
  }

  @Test
  public void doesNotSeparatePackageNotesFromPackage() throws Exception {
    Formatter formatter = new Formatter();
    String header = "// Copyright Example\n";
    String documented = "/// Package documentation.\npackage p;\n";
    assertThat(formatter.formatSource(header + documented)).isEqualTo(header + "\n" + documented);
    String annotated = header + "\n// Package note\npackage p;\n";
    assertThat(formatter.formatSource(annotated)).isEqualTo(annotated);
    String block = "/* Copyright Example */\n";
    String note = "// Package note\npackage p;\n";
    assertThat(formatter.formatSource(block + note)).isEqualTo(block + "\n" + note);
  }

  @Test
  public void separatesSpdxHeaderButNotOrdinaryComments() throws Exception {
    Formatter formatter = new Formatter();
    String pkg = "package p;\r\n";
    String header = "// SPDX-License-Identifier: Apache-2.0\r\n";
    assertThat(formatter.formatSource(header + pkg)).isEqualTo(header + "\r\n" + pkg);
    String ordinary = "// See license details elsewhere.\r\n" + pkg;
    assertThat(formatter.formatSource(ordinary)).isEqualTo(ordinary);
  }

  @Test
  public void testFormatAosp() throws Exception {
    // don't forget to misspell "long", or you will be mystified for a while
    String input =
        "class A{void b(){while(true){weCanBeCertainThatThisWillEndUpGettingWrapped("
            + "because, it, is, just, so, very, very, very, very, looong);}}}";
    String expectedOutput =
        """
        class A {
            void b() {
                while (true) {
                    weCanBeCertainThatThisWillEndUpGettingWrapped(
                            because, it, is, just, so, very, very, very, very, looong);
                }
            }
        }
        """;

    Path tmpdir = testFolder.newFolder().toPath();
    Path path = tmpdir.resolve("A.java");
    Files.writeString(path, input);

    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();

    Main main = new Main(new PrintWriter(out, true), new PrintWriter(err, true), System.in);
    String[] args = {"--aosp", path.toString()};
    assertThat(main.format(args)).isEqualTo(0);
    assertThat(out.toString()).isEqualTo(expectedOutput);
  }

  @Test
  public void testFormatNonJavaFiles() throws Exception {
    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();
    Main main = new Main(new PrintWriter(out, true), new PrintWriter(err, true), System.in);

    // should succeed because non-Java files are skipped
    assertThat(main.format("foo.go")).isEqualTo(0);
    assertThat(err.toString()).contains("Skipping non-Java file: foo.go");

    // format still fails on missing files
    assertThat(main.format("Foo.java")).isEqualTo(1);
    assertThat(err.toString()).contains("Foo.java: could not read file: ");
  }

  @Test
  public void testFormatStdinStdoutWithDashFlag() throws Exception {
    String input =
        """
        class Foo{
        void f
        () {
        }
        }
        """;
    String expectedOutput =
        """
        class Foo {
          void f() {}
        }
        """;

    InputStream in = new ByteArrayInputStream(input.getBytes(UTF_8));
    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();

    InputStream oldIn = System.in;
    System.setIn(in);

    Main main = new Main(new PrintWriter(out, true), new PrintWriter(err, true), System.in);
    assertThat(main.format("-")).isEqualTo(0);
    assertThat(out.toString()).isEqualTo(expectedOutput);

    System.setIn(oldIn);
  }

  @Test
  public void testFormatLengthUpToEOF() throws Exception {
    String input =
        """
        class Foo{
        void f
        () {
        }
        }\n\n\n\n\n
        """;
    String expectedOutput =
        """
        class Foo {
          void f() {}
        }
        """;

    Path tmpdir = testFolder.newFolder().toPath();
    Path path = tmpdir.resolve("Foo.java");
    Files.writeString(path, input);

    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();

    Main main = new Main(new PrintWriter(out, true), new PrintWriter(err, true), System.in);
    String[] args = {"--offset", "0", "--length", String.valueOf(input.length()), path.toString()};
    assertThat(main.format(args)).isEqualTo(0);
    assertThat(out.toString()).isEqualTo(expectedOutput);
  }

  @Test
  public void testFormatLengthOutOfRange() throws Exception {
    String input = "class Foo{}\n";

    Path tmpdir = testFolder.newFolder().toPath();
    Path path = tmpdir.resolve("Foo.java");
    Files.writeString(path, input);

    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();

    Main main = new Main(new PrintWriter(out, true), new PrintWriter(err, true), System.in);
    String[] args = {"--offset", "0", "--length", "9999", path.toString()};
    assertThat(main.format(args)).isEqualTo(1);
    assertThat(err.toString())
        .contains("error: invalid offset (0) or length (9999); offset + length (9999)");
  }

  @Test
  public void testFormatOffsetOutOfRange() throws Exception {
    String input = "class Foo{}\n";

    Path tmpdir = testFolder.newFolder().toPath();
    Path path = tmpdir.resolve("Foo.java");
    Files.writeString(path, input);

    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();

    Main main = new Main(new PrintWriter(out, true), new PrintWriter(err, true), System.in);
    String[] args = {"--offset", "9998", "--length", "1", path.toString()};
    assertThat(main.format(args)).isEqualTo(1);
    assertThat(err.toString())
        .contains("error: invalid offset (9998) or length (1); offset + length (9999)");
  }

  @Test
  public void blankInClassBody() throws FormatterException {
    String input =
        """
        package test;
        class T {

        }
        """;
    String output = new Formatter().formatSource(input);
    String expect =
        """
        package test;

        class T {}
        """;
    assertThat(output).isEqualTo(expect);
  }

  @Test
  public void blankInClassBodyNoTrailing() throws FormatterException {
    String input =
        """
        package test;
        class T {

        }\
        """;
    String output = new Formatter().formatSource(input);
    String expect =
        """
        package test;

        class T {}
        """;
    assertThat(output).isEqualTo(expect);
  }

  @Test
  public void docCommentTrailingBlank() throws FormatterException {
    String input =
        """
        class T {
        /** asd */

        int x;
        }\
        """;
    String output = new Formatter().formatSource(input);
    String expect =
        """
        class T {
          /** asd */
          int x;
        }
        """;
    assertThat(output).isEqualTo(expect);
  }

  @Test
  public void blockCommentInteriorTrailingBlank() throws FormatterException {
    String input =
        """
        class T {
        /*
        * asd
        * fgh
        */

        int x;
        }\
        """;
    String output = new Formatter().formatSource(input);
    String expect =
        """
        class T {
          /*
           * asd
           * fgh
           */

          int x;
        }
        """;
    assertThat(output).isEqualTo(expect);
  }

  @Test
  public void blockCommentTrailingBlank() throws FormatterException {
    String input =
        """
        class T {
        /* asd */

        int x;
        }\
        """;
    String output = new Formatter().formatSource(input);
    String expect =
        """
        class T {
          /* asd */

          int x;
        }
        """;
    assertThat(output).isEqualTo(expect);
  }

  @Test
  public void lineCommentTrailingBlank() throws FormatterException {
    String input =
        """
        class T {
        // asd

        int x;
        }\
        """;
    String output = new Formatter().formatSource(input);
    String expect =
        """
        class T {
          // asd

          int x;
        }
        """;
    assertThat(output).isEqualTo(expect);
  }

  @Test
  public void lineCommentTrailingThinSpace() throws FormatterException {
    // The Unicode thin space is matched by CharMatcher.whitespace() but not trim().
    String input = "class T {\n  // asd\u2009\n}\n";
    String output = new Formatter().formatSource(input);
    String expect =
        """
        class T {
          // asd
        }
        """;
    assertThat(output).isEqualTo(expect);
  }

  @Test
  public void noBlankAfterLineCommentWithInteriorBlankLine() throws FormatterException {
    String input =
        """
        class T {
        // asd

        // dsa
        int x;
        }\
        """;
    String output = new Formatter().formatSource(input);
    String expect =
        """
        class T {
          // asd

          // dsa
          int x;
        }
        """;
    assertThat(output).isEqualTo(expect);
  }

  @Test
  public void badConstructor() throws FormatterException {
    String input = "class X { Y() {} }";
    String output = new Formatter().formatSource(input);
    String expect =
        """
        class X {
          Y() {}
        }
        """;
    assertThat(output).isEqualTo(expect);
  }

  @Test
  public void voidMethod() throws FormatterException {
    String input = "class X { void Y() {} }";
    String output = new Formatter().formatSource(input);
    String expect =
        """
        class X {
          void Y() {}
        }
        """;
    assertThat(output).isEqualTo(expect);
  }

  private static final String UNORDERED_IMPORTS =
      """
      import com.google.common.base.Preconditions;

      import static org.junit.Assert.fail;
      import static com.google.truth.Truth.assertThat;

      import org.junit.runners.JUnit4;
      import org.junit.runner.RunWith;

      import java.util.List;

      import javax.annotation.Nullable;
      """;

  @Test
  public void importsNotReorderedByDefault() throws FormatterException {
    String input =
        "package com.google.example;\n" + UNORDERED_IMPORTS + "public class ExampleTest {}\n";
    String output = new Formatter().formatSource(input);
    String expect =
        "package com.google.example;\n\n" + UNORDERED_IMPORTS + "\npublic class ExampleTest {}\n";
    assertThat(output).isEqualTo(expect);
  }

  @Test
  public void importsFixedIfRequested() throws FormatterException {
    String input =
        "package com.google.example;\n"
            + UNORDERED_IMPORTS
            + """
            public class ExampleTest {
              @Nullable List<?> xs;
            }
            """;
    String output = new Formatter().formatSourceAndFixImports(input);
    String expect =
        """
        package com.google.example;

        import java.util.List;
        import javax.annotation.Nullable;

        public class ExampleTest {
          @Nullable List<?> xs;
        }
        """;
    assertThat(output).isEqualTo(expect);
  }

  @Test
  public void importOrderingWithoutFormatting() throws IOException, UsageException {
    importOrdering(
        "--fix-imports-only", "com/google/googlejavaformat/java/testimports/A.imports-only");
  }

  @Test
  public void importOrderingAndFormatting() throws IOException, UsageException {
    importOrdering(null, "com/google/googlejavaformat/java/testimports/A.imports-and-formatting");
  }

  @Test
  public void formattingWithoutImportOrdering() throws IOException, UsageException {
    importOrdering(
        "--skip-sorting-imports",
        "com/google/googlejavaformat/java/testimports/A.formatting-and-unused-import-removal");
  }

  @Test
  public void formattingWithoutRemovingUnusedImports() throws IOException, UsageException {
    importOrdering(
        "--skip-removing-unused-imports",
        "com/google/googlejavaformat/java/testimports/A.formatting-and-import-sorting");
  }

  private void importOrdering(String sortArg, String outputResourceName)
      throws IOException, UsageException {
    Path tmpdir = testFolder.newFolder().toPath();
    Path path = tmpdir.resolve("Foo.java");

    String inputResourceName = "com/google/googlejavaformat/java/testimports/A.input";
    String input = getResource(inputResourceName);
    String expectedOutput = getResource(outputResourceName);
    Files.writeString(path, input);

    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();
    Main main = new Main(new PrintWriter(out, true), new PrintWriter(err, true), System.in);
    String[] args =
        sortArg != null
            ? new String[] {sortArg, "-i", path.toString()}
            : new String[] {"-i", path.toString()};
    main.format(args);

    assertThat(err.toString()).isEmpty();
    assertThat(out.toString()).isEmpty();
    String output = new String(Files.readAllBytes(path), UTF_8);
    assertThat(output).isEqualTo(expectedOutput);
  }

  private String getResource(String resourceName) throws IOException {
    try (InputStream stream = getClass().getClassLoader().getResourceAsStream(resourceName)) {
      assertWithMessage("Missing resource: %s", resourceName).that(stream).isNotNull();
      return CharStreams.toString(new InputStreamReader(stream, UTF_8));
    }
  }

  // regression test for google-java-format#47
  @Test
  public void testTrailingCommentWithoutTerminalNewline() throws Exception {
    assertThat(new Formatter().formatSource("/*\n * my comment */"))
        .isEqualTo("/*\n * my comment */\n");
  }

  @Test
  public void testEmptyArray() throws Exception {
    assertThat(new Formatter().formatSource("class T { int x[] = {,}; }"))
        .isEqualTo(
            """
            class T {
              int x[] = {,};
            }
            """);
  }

  @Test
  public void stringEscapeLength() throws Exception {
    assertThat(new Formatter().formatSource("class T {{ f(\"\\\"\"); }}"))
        .isEqualTo(
            """
            class T {
              {
                f(\"\\\"\");
              }
            }
            """);
  }

  @Test
  public void wrapLineComment() throws Exception {
    assertThat(
            new Formatter()
                .formatSource(
"""
class T {
  public static void main(String[] args) { // one long incredibly unbroken sentence moving from topic to topic so that no-one had a chance to interrupt;
  }
}
"""))
        .isEqualTo(
"""
class T {
  public static void main(
      String[]
          args) { // one long incredibly unbroken sentence moving from topic to topic so that no-one
                  // had a chance to interrupt;
  }
}
""");
  }

  @Test
  public void onlyWrapLineCommentOnWhitespace() throws Exception {
    assertThat(
            new Formatter()
                .formatSource(
"""
class T {
  public static void main(String[] args) { // one_long_incredibly_unbroken_sentence_moving_from_topic_to_topic_so_that_no-one_had_a_chance_to_interrupt;
  }
}
"""))
        .isEqualTo(
"""
class T {
  public static void main(
      String[]
          args) { // one_long_incredibly_unbroken_sentence_moving_from_topic_to_topic_so_that_no-one_had_a_chance_to_interrupt;
  }
}
""");
  }

  @Test
  public void onlyWrapLineCommentOnWhitespace_noLeadingWhitespace() throws Exception {
    assertThat(
            new Formatter()
                .formatSource(
"""
class T {
  public static void main(String[] args) { //one_long_incredibly_unbroken_sentence_moving_from_topic_to_topic_so_that_no-one_had_a_chance_to_interrupt;
  }
}
"""))
        .isEqualTo(
"""
class T {
  public static void main(
      String[]
          args) { // one_long_incredibly_unbroken_sentence_moving_from_topic_to_topic_so_that_no-one_had_a_chance_to_interrupt;
  }
}
""");
  }

  @Test
  public void throwsFormatterException() throws Exception {
    assertThrows(
        FormatterException.class,
        () -> new Formatter().formatSourceAndFixImports("package foo; public class {"));
  }

  @Test
  public void blankLinesImportComment() throws FormatterException {
    String withBlank =
        """
        package p;

        /** test */

        import a.A;

        class T {
          A a;
        }
        """;
    String withoutBlank =
        """
        package p;

        /** test */
        import a.A;

        class T {
          A a;
        }
        """;

    // Formatting deletes the blank line between the "javadoc" and the first import.
    assertThat(new Formatter().formatSource(withBlank)).isEqualTo(withoutBlank);
    assertThat(new Formatter().formatSourceAndFixImports(withBlank)).isEqualTo(withoutBlank);
    assertThat(new Formatter().formatSource(withoutBlank)).isEqualTo(withoutBlank);
    assertThat(new Formatter().formatSourceAndFixImports(withoutBlank)).isEqualTo(withoutBlank);

    // Just fixing imports preserves whitespace around imports.
    assertThat(RemoveUnusedImports.removeUnusedImports(withBlank)).isEqualTo(withBlank);
    assertThat(ImportOrderer.reorderImports(withBlank, Style.GOOGLE)).isEqualTo(withBlank);
    assertThat(RemoveUnusedImports.removeUnusedImports(withoutBlank)).isEqualTo(withoutBlank);
    assertThat(ImportOrderer.reorderImports(withoutBlank, Style.GOOGLE)).isEqualTo(withoutBlank);
  }

  @Test
  public void dontWrapMoeLineComments() throws Exception {
    assertThat(
            new Formatter()
                .formatSource(
"""
class T {
  // MOE: one long incredibly unbroken sentence moving from topic to topic so that no-one had a chance to interrupt;
}
"""))
        .isEqualTo(
"""
class T {
  // MOE: one long incredibly unbroken sentence moving from topic to topic so that no-one had a chance to interrupt;
}
""");
  }

  @Test
  public void removeTrailingTabsInComments() throws Exception {
    assertThat(
            new Formatter()
                .formatSource(
                    "class Foo {\n"
                        + "  void f() {\n"
                        + "    int x = 0; // comment\t\t\t\n"
                        + "    return;\n"
                        + "  }\n"
                        + "}\n"))
        .isEqualTo(
            """
            class Foo {
              void f() {
                int x = 0; // comment
                return;
              }
            }
            """);
  }

  @Test
  public void testI1205() throws Exception {
    String input =
        """
        public interface Foo {

          private static String foo =
              \"""
               foo\\
               bar \""";
        }
        """;
    String expected =
        """
        public interface Foo {

          private static String foo =
              \"""
              foo\\
              bar\\
              \""";
        }
        """;
    String formatted = new Formatter().formatSource(input);
    assertThat(formatted).isEqualTo(expected);
  }

  // Test that whitespace handling on text block lines only removes spaces, not other control
  // characters.
  @Test
  public void textBlockControlCharacter() throws Exception {
    // We want an actual control character in the Java source being formatted, not a unicode escape,
    // i.e. the escape below doesn't need to be double-escaped.
    String input =
        """
        package p;

        public class T {
          String s =
              \"""
              \u0007lorem
              \u0007
              ipsum
              \""";
        }
        """;
    String actual = new Formatter().formatSource(input);
    assertThat(actual).isEqualTo(input);
  }

  @Test
  public void textBlockTrailingWhitespace() throws Exception {
    String input =
        """
        public class T {
          String s =
              \"""
              lorem   \s
              ipsum
              \""";
        }
        """;
    String expected =
        """
        public class T {
          String s =
              \"""
              lorem
              ipsum
              \""";
        }
        """;
    String actual = new Formatter().formatSource(input);
    assertThat(actual).isEqualTo(expected);
  }

  // It would be neat if the formatter could remove the trailing whitespace here, but in general
  // it preserves unicode escapes from the original text.
  @Test
  public void textBlockTrailingWhitespaceUnicodeEscape() throws Exception {
    // We want a unicode escape in the Java source being formatted, so it needs to be escaped
    // in the string literal in this test.
    String input =
        """
        public class T {
          String s =
              \"""
              lorem\\u0020
              ipsum
              \""";
        }
        """;
    String expected =
        """
        public class T {
          String s =
              \"""
              lorem\\u0020
              ipsum
              \""";
        }
        """;
    String actual = new Formatter().formatSource(input);
    assertThat(actual).isEqualTo(expected);
  }

  @Test
  public void unicodeEscapesInLiteralAndCommentContents() throws Exception {
    // Unicode escapes in the contents of comments and literals are preserved. The input contains
    // Unicode escapes, so they need to be escaped in the string literal in this test.
    String input =
        """
        class T {
          // \\u221e
          /* \\u221e */
          String s = "\\u0041\\u005c\\u005c";
          char c = '\\u0041';
          String t =
              \"""
              \\\\u000a \\u0041
              \""";
        }
        """;
    assertThat(new Formatter().formatSource(input)).isEqualTo(input);
  }

  @Test
  public void textBlockSpaceTabMix() throws Exception {
    String input =
        """
        public class T {
          String s =
              \"""
              lorem
             \tipsum
              \""";
        }
        """;
    String expected =
        """
        public class T {
          String s =
              \"""
              lorem
              ipsum
              \""";
        }
        """;
    String actual = new Formatter().formatSource(input);
    assertThat(actual).isEqualTo(expected);
  }

  @Test
  public void textBlockLeadingBlankLine() throws Exception {
    String input =
        """
        public class T {
          String s =
              \"""

              lorem
              ipsum
              \""";
        }
        """;
    String expected =
        """
        public class T {
          String s =
              \"""

              lorem
              ipsum
              \""";
        }
        """;
    String actual = new Formatter().formatSource(input);
    assertThat(actual).isEqualTo(expected);
  }

  @Test
  public void textBlockInHuggedLambda() throws Exception {
    String input =
        """
        class T {
          void f() {
            foo(
                tree,
                "The following matches unexpectedly occurred in method `%s`".formatted(tree.getName()),
                unexpectedMatchesByLineNumber.entries().stream()
                    .map(
                        e ->
                            \"""
                            Rule `%s` matches on line %s, while it should match in a method named \\
                            `test%s`.\"""
                                .formatted(e.getValue(), e.getKey(), e.getValue()))
                    .collect(toImmutableSet()),
                state);
          }
        }
        """;
    String expected =
        """
        class T {
          void f() {
            foo(
                tree,
                "The following matches unexpectedly occurred in method `%s`".formatted(tree.getName()),
                unexpectedMatchesByLineNumber.entries().stream()
                    .map(e ->
                        \"""
                        Rule `%s` matches on line %s, while it should match in a method named \\
                        `test%s`.\\
                        \"""
                            .formatted(e.getValue(), e.getKey(), e.getValue()))
                    .collect(toImmutableSet()),
                state);
          }
        }
        """;
    assertThat(new Formatter().formatSource(input)).isEqualTo(expected);
  }

  @Test
  public void maxLineLength() throws Exception {
    String input =
        """
        class T {
          /** A javadoc comment that is longer than forty columns. */
          void f(int aaaaaaaaaa, int bbbbbbbbbb, int cccccccccc) {
            // A line comment that is longer than forty columns.
            int x = aaaaaaaaaa + bbbbbbbbbb + cccccccccc;
          }
        }
        """;
    Formatter formatter =
        new Formatter(
            JavaFormatterOptions.builder()
                .style(Style.GOOGLE.toBuilder().maxLineLength(40).build())
                .build());
    assertThat(formatter.formatSource(input))
        .isEqualTo(
            """
            class T {
              /**
               * A javadoc comment that is longer
               * than forty columns.
               */
              void f(
                  int aaaaaaaaaa,
                  int bbbbbbbbbb,
                  int cccccccccc) {
                // A line comment that is longer
                // than forty columns.
                int x =
                    aaaaaaaaaa
                        + bbbbbbbbbb
                        + cccccccccc;
              }
            }
            """);
  }

  @Test
  public void useTabsGoogleStyle() throws Exception {
    String input =
        """
        class T {
          /**
           * Multi-line javadoc
           * comment.
           */
          void f(int a, int b) {
            // multi-line
            // comment
            int x = aaaaaaaaaa + bbbbbbbbbb + cccccccccc;
          }
        }
        """;
    Formatter formatter =
        new Formatter(
            JavaFormatterOptions.builder()
                .style(Style.GOOGLE.toBuilder().useTabs(true).maxLineLength(30).build())
                .build());
    assertThat(formatter.formatSource(input))
        .isEqualTo(
            """
            class T {
            \t/**
            \t * Multi-line javadoc
            \t * comment.
            \t */
            \tvoid f(int a, int b) {
            \t\t// multi-line
            \t\t// comment
            \t\tint x =
            \t\t\t\taaaaaaaaaa
            \t\t\t\t\t\t+ bbbbbbbbbb
            \t\t\t\t\t\t+ cccccccccc;
            \t}
            }
            """);
  }

  @Test
  public void useTabsAospStyle() throws Exception {
    String input =
        """
        class T {
          /**
           * Multi-line javadoc
           * comment.
           */
          void f(int a, int b) {
            int x = aaaaaaaaaa + bbbbbbbbbb + cccccccccc;
          }
        }
        """;
    Formatter formatter =
        new Formatter(
            JavaFormatterOptions.builder()
                .style(Style.AOSP.toBuilder().useTabs(true).maxLineLength(30).build())
                .build());
    assertThat(formatter.formatSource(input))
        .isEqualTo(
            """
            class T {
            \t/**
            \t * Multi-line javadoc
            \t * comment.
            \t */
            \tvoid f(int a, int b) {
            \t\tint x =
            \t\t\t\taaaaaaaaaa
            \t\t\t\t\t\t+ bbbbbbbbbb
            \t\t\t\t\t\t+ cccccccccc;
            \t}
            }
            """);
  }

  @Test
  public void styleVisualLengthAndIndentString() {
    Style google = Style.GOOGLE;
    assertThat(google.tabWidth()).isEqualTo(2);
    assertThat(google.visualLength("abcd")).isEqualTo(4);
    assertThat(google.visualLength("\tab")).isEqualTo(3);

    Style googleTabs = Style.GOOGLE.toBuilder().useTabs(true).build();
    assertThat(googleTabs.tabWidth()).isEqualTo(2);
    assertThat(googleTabs.indentString(5)).isEqualTo("\t\t ");
    assertThat(googleTabs.visualLength(googleTabs.indentString(5))).isEqualTo(5);
    assertThat(googleTabs.visualLength("\t")).isEqualTo(2);
    assertThat(googleTabs.visualLength("\t\t")).isEqualTo(4);
    assertThat(googleTabs.visualLength(" \t")).isEqualTo(2);
    assertThat(googleTabs.visualLength("\tab")).isEqualTo(4);

    Style aospTabs = Style.AOSP.toBuilder().useTabs(true).build();
    assertThat(aospTabs.tabWidth()).isEqualTo(4);
    assertThat(aospTabs.indentString(10)).isEqualTo("\t\t  ");
    assertThat(aospTabs.visualLength(aospTabs.indentString(10))).isEqualTo(10);
    assertThat(aospTabs.visualLength("\t")).isEqualTo(4);
    assertThat(aospTabs.visualLength("  \t")).isEqualTo(4);
    assertThat(google.indentString(0)).isEmpty();
    assertThat(googleTabs.indentString(0)).isEmpty();
    assertThat(aospTabs.indentString(0)).isEmpty();
    assertThat(google.indentString(4)).isSameInstanceAs(google.indentString(4));
    assertThat(google.indentString(104)).isEqualTo(" ".repeat(104));
    assertThat(googleTabs.indentString(104)).isEqualTo("\t".repeat(52));
    assertThat(JavaOutput.spaces(4)).isSameInstanceAs(JavaOutput.spaces(4));
    assertThat(JavaOutput.spaces(0)).isEmpty();
    assertThat(JavaOutput.spaces(104)).isEqualTo(" ".repeat(104));
  }

  @Test
  public void maxLineLengthExactBoundary() throws Exception {
    // "class T extends S {}" is exactly 20 characters. At column 0 it fits within maxLineLength=20.
    // If Doc.State column was initialized > 0, it would break before 'extends'.
    String input = "class T extends S {}\n";
    Formatter formatter =
        new Formatter(
            JavaFormatterOptions.builder()
                .style(Style.GOOGLE.toBuilder().maxLineLength(20).build())
                .build());
    assertThat(formatter.formatSource(input)).isEqualTo("class T extends S {}\n");
  }

  @Test
  public void maxLineLengthOutOfRange() {
    IllegalArgumentException e =
        assertThrows(
            IllegalArgumentException.class, () -> Style.builder().maxLineLength(0).build());
    assertThat(e).hasMessageThat().contains("maxLineLength must be between 1 and 999, was: 0");

    e =
        assertThrows(
            IllegalArgumentException.class, () -> Style.builder().maxLineLength(-1).build());
    assertThat(e).hasMessageThat().contains("maxLineLength must be between 1 and 999, was: -1");

    e =
        assertThrows(
            IllegalArgumentException.class, () -> Style.builder().maxLineLength(1000).build());
    assertThat(e).hasMessageThat().contains("maxLineLength must be between 1 and 999, was: 1000");

    assertThat(Style.builder().maxLineLength(999).build().maxLineLength()).isEqualTo(999);
  }

  @Test
  public void valueClassAndRecord() throws Exception {
    assume().that(Enums.getIfPresent(Modifier.class, "VALUE").isPresent()).isTrue();
    String input =
        """
        value final public class PointValueClass {
          final int x;
          final int y;

          PointValueClass(int x, int y) {
            this.x = x;
            this.y = y;
          }
        }

        value public record PointValueRecord(int x, int y) {}
        """;
    String expected =
        """
        public final value class PointValueClass {
          final int x;
          final int y;

          PointValueClass(int x, int y) {
            this.x = x;
            this.y = y;
          }
        }

        public value record PointValueRecord(int x, int y) {}
        """;
    assertThat(new Formatter().formatSource(input)).isEqualTo(expected);
  }

  @Test
  public void valueLambdaParameter() throws Exception {
    String input =
        """
        import java.util.Map;

        class T {
          void f(Map<String, String> map) {
            map.forEach((key, value) -> System.err.println(key + value));
          }
        }
        """;
    assertThat(new Formatter().formatSource(input)).isEqualTo(input);
  }

  @Test
  public void fenceCommentsAssert() throws Exception {
    String input =
        """
        class T {
          void f(int x) {
            assert
              // comment
              x > 0 : "positive";
          }
        }
        """;
    String expected =
        """
        class T {
          void f(int x) {
            assert
                // comment
                x > 0
                : "positive";
          }
        }
        """;
    assertThat(new Formatter().formatSource(input)).isEqualTo(expected);
  }

  @Test
  public void fenceCommentsEnumSemicolon() throws Exception {
    String input =
        """
        enum E1 {
          A,
            // comment
            ;
        }

        enum E2 {
          A
            // comment
            ;
        }
        """;
    String expected =
        """
        enum E1 {
          A,
          // comment
          ;
        }

        enum E2 {
          A
          // comment
          ;
        }
        """;
    assertThat(new Formatter().formatSource(input)).isEqualTo(expected);
  }

  @Test
  public void fenceCommentsForInitializer() throws Exception {
    String input =
        """
        class T {
          void f(int n) {
            for (
              // comment
              int i = 0; i < n; i++) {}
            for (
              /* comment */
              int i = 0; i < n; i++) {}
          }
        }
        """;
    String expected =
        """
        class T {
          void f(int n) {
            for (
                // comment
                int i = 0;
                i < n;
                i++) {}
            for (
                /* comment */
                int i = 0;
                i < n;
                i++) {}
          }
        }
        """;
    assertThat(new Formatter().formatSource(input)).isEqualTo(expected);
  }

  @Test
  public void fenceCommentsTryWithResources() throws Exception {
    String input =
        """
        class T {
          void f(AutoCloseable a, AutoCloseable b) throws Exception {
            try (
              // comment
              AutoCloseable r1 = a; AutoCloseable r2 = b) {}
          }
        }
        """;
    String expected =
        """
        class T {
          void f(AutoCloseable a, AutoCloseable b) throws Exception {
            try (
                // comment
                AutoCloseable r1 = a;
                AutoCloseable r2 = b) {}
          }
        }
        """;
    assertThat(new Formatter().formatSource(input)).isEqualTo(expected);
  }

  @Test
  public void fenceCommentsMultiCatch() throws Exception {
    String input =
        """
        class T {
          void f() {
            try {
            } catch (
              // comment
              IllegalArgumentException | IllegalStateException e) {
            }
          }
        }
        """;
    String expected =
        """
        class T {
          void f() {
            try {
            } catch (
                // comment
                IllegalArgumentException | IllegalStateException e) {
            }
          }
        }
        """;
    assertThat(new Formatter().formatSource(input)).isEqualTo(expected);
  }

  @Test
  public void fenceCommentsTypeArguments() throws Exception {
    String input =
        """
        class T {
          <U> T() {}

          static <U> void g() {}

          void f() {
            new <
              // comment
              String>T();
            Runnable r =
                T
                    ::<
                      // comment
                      String>g;
          }
        }
        """;
    String expected =
        """
        class T {
          <U> T() {}

          static <U> void g() {}

          void f() {
            new <
                // comment
                String>T();
            Runnable r =
                T
                    ::<
                        // comment
                        String>g;
          }
        }
        """;
    assertThat(new Formatter().formatSource(input)).isEqualTo(expected);
  }

  @Test
  public void blockCommentBetweenImports() throws Exception {
    String input =
        """
        import java.util.Set;
        /**Javadoc*/
        import java.util.List;

        class T {
        List<String> xs;
        Set<String> ys;
        }
        """;
    String expected =
        """
        import java.util.Set;
        /** Javadoc */
        import java.util.List;

        class T {
          List<String> xs;
          Set<String> ys;
        }
        """;
    assertThat(new Formatter().formatSourceAndFixImports(input)).isEqualTo(expected);
  }

  @Test
  public void lineCommentNonBreakingSpace() throws Exception {
    String input =
        """
        class T {
          // Copyright (C) 2017 Interactive Brokers LLC. All rights reserved. This code is subject to the\u00a0terms and conditions of the IB API Non-Commercial License or the IB API Commercial License, as applicable.
          //\u00a0non-breaking space after comment prefix
        }
        """;
    String expected =
        """
        class T {
          // Copyright (C) 2017 Interactive Brokers LLC. All rights reserved. This code is subject to
          // the\u00a0terms and conditions of the IB API Non-Commercial License or the IB API Commercial License,
          // as applicable.
          //\u00a0non-breaking space after comment prefix
        }
        """;
    assertThat(new Formatter().formatSource(input)).isEqualTo(expected);
  }

  @Test
  public void shebangCommentLong() throws Exception {
    String input =
        """
        ///usr/bin/env jbang --java 25 --deps com.example.group:example-long-artifact-name:1.0.0 --fresh "$0" "$@" ; exit $?

        public class Hello {}
        """;
    assertThat(new Formatter().formatSource(input)).isEqualTo(input);
  }

  @Test
  public void leadingMarkdownJavadocWithoutSpace() throws Exception {
    String input =
        """
        ///Package javadoc.
        package p;
        """;
    String expected =
        """
        /// Package javadoc.
        package p;
        """;
    assertThat(new Formatter().formatSource(input)).isEqualTo(expected);
  }

  @Test
  public void shebangComment() throws Exception {
    String input =
        """
        ///usr/bin/env jbang "$0" "$@" ; exit $?

        public class hello {
          public static void main(String... args) {
            System.out.println("Hello World");
          }
        }
        """;
    String expected =
        """
        ///usr/bin/env jbang "$0" "$@" ; exit $?

        public class hello {
          public static void main(String... args) {
            System.out.println("Hello World");
          }
        }
        """;
    assertThat(new Formatter().formatSource(input)).isEqualTo(expected);
  }
}
