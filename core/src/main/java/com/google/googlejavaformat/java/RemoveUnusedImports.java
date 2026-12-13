/*
 * Copyright 2016 Google Inc. All Rights Reserved.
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

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.googlejavaformat.java.Trees.getEndPosition;
import static java.lang.Math.max;

import com.google.common.base.CharMatcher;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.Range;
import com.google.googlejavaformat.Newlines;
import com.sun.source.doctree.DocCommentTree;
import com.sun.source.doctree.ReferenceTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.DocTreeScanner;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.TreeScanner;
import com.sun.tools.javac.api.JavacTrees;
import com.sun.tools.javac.tree.DCTree.DCReference;
import com.sun.tools.javac.tree.JCTree;
import com.sun.tools.javac.tree.JCTree.JCCompilationUnit;
import com.sun.tools.javac.tree.JCTree.JCFieldAccess;
import com.sun.tools.javac.tree.JCTree.JCImport;
import com.sun.tools.javac.util.Context;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.tools.Diagnostic;
import javax.tools.JavaFileObject;
import org.jspecify.annotations.Nullable;

/// Removes unused imports from a source file. Imports that are only used in javadoc are
/// nevertheless kept.
public class RemoveUnusedImports {

  // Visits an AST, removing any candidate imported simple names that appear as identifiers.
  //
  // No attempt is made to determine whether simple names occur in contexts
  // where they are type names, so there will be false positives. For example,
  // `List` is not identified as unused import below:
  //
  // ```
  // import java.util.List;
  // class List {}
  // ```
  //
  // This is still reasonably effective in practice because type names differ
  // from other kinds of names in casing convention, and simple name
  // clashes between imported and declared types are rare.
  private static final class UsedNameScanner extends TreeScanner<Void, Void> {

    private final Set<String> remaining;

    private UsedNameScanner(Set<String> remaining) {
      this.remaining = remaining;
    }

    /// Skip the imports themselves when checking for usage.
    @Override
    public Void visitImport(ImportTree importTree, Void unused) {
      return null;
    }

    @Override
    public Void visitIdentifier(IdentifierTree tree, Void unused) {
      if (tree != null) {
        remaining.remove(tree.getName().toString());
      }
      return null;
    }

    @Override
    public Void scan(Tree tree, Void unused) {
      if (tree == null || remaining.isEmpty()) {
        return null;
      }
      return super.scan(tree, null);
    }
  }

  /// Scans javadoc comments for references to any remaining candidate imported simple names.
  private static final class JavadocUsageScanner extends TreePathScanner<Void, Void> {

    private final JavacTrees trees;
    private final Set<String> remaining;
    private final DocTreeSymbolScanner docTreeSymbolScanner;
    private final ReferenceScanner referenceScanner;

    private JavadocUsageScanner(JavacTrees trees, Set<String> remaining) {
      this.trees = trees;
      this.remaining = remaining;
      this.docTreeSymbolScanner = new DocTreeSymbolScanner();
      this.referenceScanner = new ReferenceScanner();
    }

    @Override
    public Void visitImport(ImportTree importTree, Void unused) {
      return null;
    }

    @Override
    public Void scan(Tree tree, Void unused) {
      if (tree == null || remaining.isEmpty()) {
        return null;
      }
      TreePath path =
          getCurrentPath() == null
              ? new TreePath((JCCompilationUnit) tree)
              : new TreePath(getCurrentPath(), tree);
      DocCommentTree commentTree = trees.getDocCommentTree(path);
      if (commentTree != null) {
        docTreeSymbolScanner.scan(commentTree, null);
      }
      if (remaining.isEmpty()) {
        return null;
      }
      return super.scan(tree, null);
    }

    // scan javadoc comments, checking for references to imported types
    private final class DocTreeSymbolScanner extends DocTreeScanner<Void, Void> {
      @Override
      public Void visitReference(ReferenceTree referenceTree, Void unused) {
        DCReference reference = (DCReference) referenceTree;
        if (reference.qualifierExpression != null) {
          referenceScanner.scan(reference.qualifierExpression, null);
        }
        // Record uses inside method parameters. The javadoc tool doesn't use these, but
        // IntelliJ does.
        if (reference.paramTypes != null) {
          for (JCTree param : reference.paramTypes) {
            referenceScanner.scan(param, null);
          }
        }
        return null;
      }
    }

    // scans the qualifier and parameters of a javadoc reference for possible type names
    private final class ReferenceScanner extends TreeScanner<Void, Void> {
      @Override
      public Void visitIdentifier(IdentifierTree node, Void unused) {
        remaining.remove(node.getName().toString());
        return super.visitIdentifier(node, null);
      }
    }
  }

  public static String removeUnusedImports(final String contents) throws FormatterException {
    Context context = new Context();
    JCCompilationUnit unit = parse(context, contents);
    if (unit == null) {
      // error handling is done during formatting
      return contents;
    }
    return applyReplacements(contents, findUnusedImports(context, unit, contents));
  }

  static ImmutableList<Replacement> findUnusedImports(
      Context context, JCCompilationUnit unit, String contents) {
    if (unit.getImports().isEmpty()) {
      return ImmutableList.of();
    }
    String packageName = unit.getPackageName() != null ? unit.getPackageName().toString() : null;
    Set<String> remainingCandidates = new HashSet<>();
    for (JCTree importTree : unit.getImports()) {
      if (isModuleImport(importTree)) {
        continue;
      }
      JCFieldAccess qualifiedIdentifier = getQualifiedIdentifier(importTree);
      if (isAlwaysUnused(qualifiedIdentifier, packageName)
          || qualifiedIdentifier.getIdentifier().contentEquals("*")) {
        continue;
      }
      remainingCandidates.add(qualifiedIdentifier.getIdentifier().toString());
    }
    if (!remainingCandidates.isEmpty()) {
      new UsedNameScanner(remainingCandidates).scan(unit, null);
    }
    if (!remainingCandidates.isEmpty()) {
      new JavadocUsageScanner(JavacTrees.instance(context), remainingCandidates).scan(unit, null);
    }
    return buildReplacements(contents, unit, packageName, remainingCandidates);
  }

  private static JCCompilationUnit parse(Context context, String javaInput)
      throws FormatterException {
    List<Diagnostic<? extends JavaFileObject>> errorDiagnostics = new ArrayList<>();
    JCTree.JCCompilationUnit unit =
        Trees.parse(context, errorDiagnostics, /* allowStringFolding= */ false, javaInput);
    if (!errorDiagnostics.isEmpty()) {
      // error handling is done during formatting
      throw FormatterException.fromJavacDiagnostics(errorDiagnostics);
    }
    return unit;
  }

  /// Construct replacements to fix unused imports.
  private static ImmutableList<Replacement> buildReplacements(
      String contents,
      JCCompilationUnit unit,
      @Nullable String packageName,
      Set<String> unusedSimpleNames) {
    ImmutableList.Builder<Replacement> replacements = ImmutableList.builder();
    String sep = null;
    for (JCTree importTree : unit.getImports()) {
      if (isModuleImport(importTree)) {
        continue;
      }
      JCFieldAccess qualifiedIdentifier = getQualifiedIdentifier(importTree);
      if (!isUnused(qualifiedIdentifier, packageName, unusedSimpleNames)) {
        continue;
      }
      // delete the import
      int endPosition = getEndPosition(importTree, unit);
      endPosition = max(CharMatcher.isNot(' ').indexIn(contents, endPosition), endPosition);
      if (sep == null) {
        sep = Newlines.guessLineSeparator(contents);
      }
      if (endPosition + sep.length() < contents.length()
          && contents.subSequence(endPosition, endPosition + sep.length()).toString().equals(sep)) {
        endPosition += sep.length();
      }
      replacements.add(Replacement.create(importTree.getStartPosition(), endPosition, ""));
    }
    return replacements.build();
  }

  private static boolean isAlwaysUnused(
      JCFieldAccess qualifiedIdentifier, @Nullable String packageName) {
    String qualifier = qualifiedIdentifier.getExpression().toString();
    if (qualifier.equals("java.lang")) {
      return true;
    }
    if (packageName != null && packageName.equals(qualifier)) {
      return true;
    }
    return false;
  }

  private static boolean isUnused(
      JCFieldAccess qualifiedIdentifier,
      @Nullable String packageName,
      Set<String> unusedSimpleNames) {
    if (isAlwaysUnused(qualifiedIdentifier, packageName)) {
      return true;
    }
    if (qualifiedIdentifier.getIdentifier().contentEquals("*")) {
      return false;
    }
    return unusedSimpleNames.contains(qualifiedIdentifier.getIdentifier().toString());
  }

  private static final Method GET_QUALIFIED_IDENTIFIER_METHOD = getQualifiedIdentifierMethod();

  private static @Nullable Method getQualifiedIdentifierMethod() {
    try {
      return JCImport.class.getMethod("getQualifiedIdentifier");
    } catch (NoSuchMethodException e) {
      return null;
    }
  }

  private static JCFieldAccess getQualifiedIdentifier(JCTree importTree) {
    checkArgument(!isModuleImport(importTree));
    // Use reflection because the return type is JCTree in some versions and JCFieldAccess in others
    try {
      return (JCFieldAccess) GET_QUALIFIED_IDENTIFIER_METHOD.invoke(importTree);
    } catch (ReflectiveOperationException e) {
      throw new LinkageError(e.getMessage(), e);
    }
  }

  private static final @Nullable Method IS_MODULE_METHOD = getIsModuleMethod();

  private static @Nullable Method getIsModuleMethod() {
    try {
      return ImportTree.class.getMethod("isModule");
    } catch (NoSuchMethodException ignored) {
      return null;
    }
  }

  private static boolean isModuleImport(JCTree importTree) {
    if (IS_MODULE_METHOD == null) {
      return false;
    }
    try {
      return (boolean) IS_MODULE_METHOD.invoke(importTree);
    } catch (ReflectiveOperationException e) {
      throw new LinkageError(e.getMessage(), e);
    }
  }

  /// Applies the replacements to the given source.
  private static String applyReplacements(String source, List<Replacement> replacements) {
    StringBuilder sb = new StringBuilder(source);
    int offset = 0;
    for (Replacement replacement : replacements) {
      Range<Integer> range = replacement.replaceRange();
      String replaceWith = replacement.replacementString();
      int start = offset + range.lowerEndpoint();
      int end = offset + range.upperEndpoint();
      sb.replace(start, end, replaceWith);
      offset += replaceWith.length() - (range.upperEndpoint() - range.lowerEndpoint());
    }
    return sb.toString();
  }

  private RemoveUnusedImports() {}
}
