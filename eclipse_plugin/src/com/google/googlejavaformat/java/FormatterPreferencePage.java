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

import org.eclipse.core.runtime.preferences.InstanceScope;
import org.eclipse.jface.preference.FieldEditorPreferencePage;
import org.eclipse.jface.preference.IntegerFieldEditor;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;
import org.eclipse.ui.preferences.ScopedPreferenceStore;

/** Workspace preferences for the Eclipse formatter. */
public final class FormatterPreferencePage extends FieldEditorPreferencePage
    implements IWorkbenchPreferencePage {

  public FormatterPreferencePage() {
    super(GRID);
    ScopedPreferenceStore preferences =
        new ScopedPreferenceStore(InstanceScope.INSTANCE, JavaFormatterBase.PLUGIN_ID);
    preferences.setDefault(
        JavaFormatterBase.MAX_LINE_LENGTH, JavaFormatterOptions.Style.GOOGLE.maxLineLength());
    setPreferenceStore(preferences);
  }

  @Override
  public void init(IWorkbench workbench) {}

  @Override
  protected void createFieldEditors() {
    IntegerFieldEditor maxLineLength =
        new IntegerFieldEditor(
            JavaFormatterBase.MAX_LINE_LENGTH, "Maximum line length", getFieldEditorParent());
    maxLineLength.setValidRange(1, JavaFormatterBase.MAX_LINE_LENGTH_LIMIT);
    addField(maxLineLength);
  }
}
