/*
 * Copyright 2026 Google Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.google.googlejavaformat.java;

import static org.junit.Assert.assertEquals;

import com.google.googlejavaformat.java.JavaFormatterOptions.Style;
import org.eclipse.jdt.core.formatter.CodeFormatter;
import org.eclipse.jface.preference.PreferenceStore;
import org.eclipse.jface.text.Document;
import org.eclipse.text.edits.TextEdit;
import org.junit.Test;

public class JavaFormatterBaseTest {
  private static final String WRAPPED =
      """
      class Example {
        void exampleMethodWithLongName(
            int firstLongParameterName, int secondLongParameterName, int thirdLongParameterName) {}
      }
      """;

  private static final String UNWRAPPED =
      """
      class Example {
        void exampleMethodWithLongName(int firstLongParameterName, int secondLongParameterName, int thirdLongParameterName) {}
      }
      """;

  @Test
  public void formatsAtConfiguredWidth() throws Exception {
    PreferenceStore preferences = new PreferenceStore();
    CodeFormatter formatter = new JavaFormatterBase(Style.GOOGLE, preferences);

    preferences.setValue(JavaFormatterBase.MAX_LINE_LENGTH, 120);

    assertEquals(UNWRAPPED, format(formatter, WRAPPED));
  }

  @Test
  public void formatsAtDefaultWidthWhenPreferenceIsUnset() throws Exception {
    CodeFormatter formatter = new JavaFormatterBase(Style.GOOGLE, new PreferenceStore());

    assertEquals(WRAPPED, format(formatter, UNWRAPPED));
  }

  @Test
  public void formatsAtDefaultWidthWhenPreferenceIsOutOfRange() throws Exception {
    PreferenceStore preferences = new PreferenceStore();
    preferences.setValue(JavaFormatterBase.MAX_LINE_LENGTH, 1000);
    CodeFormatter formatter = new JavaFormatterBase(Style.GOOGLE, preferences);

    assertEquals(WRAPPED, format(formatter, UNWRAPPED));
  }

  @Test
  public void preservesAospIndentationWhenWidthChanges() throws Exception {
    PreferenceStore preferences = new PreferenceStore();
    preferences.setValue(JavaFormatterBase.MAX_LINE_LENGTH, 130);
    CodeFormatter formatter = new JavaFormatterBase(Style.AOSP, preferences);

    assertEquals(
        """
        class Example {
            void exampleMethodWithLongName(int firstLongParameterName, int secondLongParameterName, int thirdLongParameterName) {}
        }
        """,
        format(formatter, WRAPPED));
  }

  private static String format(CodeFormatter formatter, String source) throws Exception {
    Document document = new Document(source);
    TextEdit edit =
        formatter.format(CodeFormatter.K_COMPILATION_UNIT, source, 0, source.length(), 0, "\n");
    if (edit != null) {
      edit.apply(document);
    }
    return document.get();
  }
}
