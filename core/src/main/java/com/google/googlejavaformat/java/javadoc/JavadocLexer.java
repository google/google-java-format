/*
 * Copyright 2016 Google Inc.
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

package com.google.googlejavaformat.java.javadoc;

import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Verify.verify;
import static com.google.common.collect.Iterators.peekingIterator;
import static java.lang.String.format;
import static java.util.regex.Pattern.CASE_INSENSITIVE;
import static java.util.regex.Pattern.COMMENTS;
import static java.util.regex.Pattern.DOTALL;
import static java.util.regex.Pattern.compile;

import com.google.common.base.CharMatcher;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.google.common.collect.PeekingIterator;
import com.google.googlejavaformat.java.javadoc.Token.BeginJavadoc;
import com.google.googlejavaformat.java.javadoc.Token.BlockQuoteCloseTag;
import com.google.googlejavaformat.java.javadoc.Token.BlockQuoteMarker;
import com.google.googlejavaformat.java.javadoc.Token.BlockQuoteOpenTag;
import com.google.googlejavaformat.java.javadoc.Token.BrTag;
import com.google.googlejavaformat.java.javadoc.Token.CodeCloseTag;
import com.google.googlejavaformat.java.javadoc.Token.CodeOpenTag;
import com.google.googlejavaformat.java.javadoc.Token.EndJavadoc;
import com.google.googlejavaformat.java.javadoc.Token.FooterJavadocTagStart;
import com.google.googlejavaformat.java.javadoc.Token.ForcedNewline;
import com.google.googlejavaformat.java.javadoc.Token.HeaderCloseTag;
import com.google.googlejavaformat.java.javadoc.Token.HeaderOpenTag;
import com.google.googlejavaformat.java.javadoc.Token.HtmlComment;
import com.google.googlejavaformat.java.javadoc.Token.ListCloseTag;
import com.google.googlejavaformat.java.javadoc.Token.ListItemCloseTag;
import com.google.googlejavaformat.java.javadoc.Token.ListItemOpenTag;
import com.google.googlejavaformat.java.javadoc.Token.ListOpenTag;
import com.google.googlejavaformat.java.javadoc.Token.Literal;
import com.google.googlejavaformat.java.javadoc.Token.MarkdownBlockQuoteClose;
import com.google.googlejavaformat.java.javadoc.Token.MarkdownBlockQuoteOpen;
import com.google.googlejavaformat.java.javadoc.Token.MarkdownCodeSpanEnd;
import com.google.googlejavaformat.java.javadoc.Token.MarkdownCodeSpanStart;
import com.google.googlejavaformat.java.javadoc.Token.MarkdownHardLineBreak;
import com.google.googlejavaformat.java.javadoc.Token.MoeBeginStripComment;
import com.google.googlejavaformat.java.javadoc.Token.MoeEndStripComment;
import com.google.googlejavaformat.java.javadoc.Token.OptionalLineBreak;
import com.google.googlejavaformat.java.javadoc.Token.ParagraphCloseTag;
import com.google.googlejavaformat.java.javadoc.Token.ParagraphOpenTag;
import com.google.googlejavaformat.java.javadoc.Token.PreCloseTag;
import com.google.googlejavaformat.java.javadoc.Token.PreOpenTag;
import com.google.googlejavaformat.java.javadoc.Token.SnippetBegin;
import com.google.googlejavaformat.java.javadoc.Token.SnippetEnd;
import com.google.googlejavaformat.java.javadoc.Token.TableCloseTag;
import com.google.googlejavaformat.java.javadoc.Token.TableOpenTag;
import com.google.googlejavaformat.java.javadoc.Token.Whitespace;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Pattern;

/// Lexer for the Javadoc formatter.
final class JavadocLexer {
  /// Takes a Javadoc comment, including ∕✱✱ and ✱∕, and returns tokens, including ∕✱✱ and ✱∕.
  static ImmutableList<Token> lex(String input, boolean classicJavadoc) throws LexException {
    input = normalizeLineEndings(input);
    MarkdownPositions markdownPositions;
    if (classicJavadoc) {
      markdownPositions = MarkdownPositions.EMPTY;
    } else {
      try {
        markdownPositions = MarkdownPositions.parse(input);
      } catch (UnsupportedOperationException e) {
        throw new LexException(e);
      }
    }
    return new JavadocLexer(new CharStream(input), markdownPositions, classicJavadoc)
        .generateTokens();
  }

  /// The lexer crashes on windows line endings, so for now just normalize to `\n`.
  // TODO(cushon): use the platform line separator for output
  private static String normalizeLineEndings(String input) {
    return NON_UNIX_LINE_ENDING.matcher(input).replaceAll("\n");
  }

  private static final Pattern NON_UNIX_LINE_ENDING = Pattern.compile("\r\n?");

  /// An element of the nested contexts we might be in. For example, if we are inside `<pre>{@code
  /// ...}</pre>` then the stack of nested contexts would be `PRE` plus `CODE_CONTEXT`.
  enum NestingContext {
    /// `<pre>...</pre>`.
    HTML_PRE_CONTEXT,

    /// `<code>...</code>`.
    HTML_CODE_CONTEXT,

    /// Markdown `` `...` ``.
    MARKDOWN_CODE_CONTEXT,

    /// `<table>...</table>`.
    TABLE,

    /// `{@snippet ...}`.
    SNIPPET_CONTEXT,

    /// Nested braces within one of the other contexts.
    BRACE_CONTEXT,

    /// An inline tag such as `{@link ...}` or `{@code ...}`, but not `{@snippet ...}`.
    INLINE_TAG_CONTEXT,

    /// Markdown `>`.
    BLOCKQUOTE
  }

  private final CharStream input;
  private final boolean classicJavadoc;
  private final MarkdownPositions markdownPositions;
  private final NestingStack<NestingContext> contextStack = new NestingStack<>();
  private boolean somethingSinceNewline;

  private JavadocLexer(
      CharStream input, MarkdownPositions markdownPositions, boolean classicJavadoc) {
    this.input = checkNotNull(input);
    this.markdownPositions = markdownPositions;
    this.classicJavadoc = classicJavadoc;
  }

  private ImmutableList<Token> generateTokens() throws LexException {
    ImmutableList.Builder<Token> tokens = ImmutableList.builder();

    Token token = new BeginJavadoc(classicJavadoc ? "/**" : "///");
    tokens.add(token);

    while (!input.isExhausted()) {
      boolean moreMarkdown;
      do {
        moreMarkdown = false;
        // If there are one or more markdown tokens at the current position, consume their text and
        // add them to the token list. If a token has non-empty text, consuming its text changes the
        // position, so we need to start looking for markdown tokens at the new position. It is
        // assumed that there are no other tokens (markdown or otherwise) in a non-empty text span
        // covered by a markdown token.
        for (Token markdownToken : markdownPositions.tokensAt(input.position())) {
          if (markdownToken instanceof Literal
              && (preserveExistingFormatting() || contextStack.containsAny(TAG_CONTEXTS))) {
            continue;
          }
          String rawValue = markdownToken.value();
          markdownToken = processMarkdownToken(markdownToken);
          tokens.add(markdownToken);
          if (!rawValue.isEmpty()) {
            boolean consumed = input.tryConsume(rawValue);
            verify(consumed, "Did not consume markdown token: %s", markdownToken);
            var unused = input.readAndResetRecorded();
            moreMarkdown = true;
          }
        }
      } while (moreMarkdown);
      if (input.isExhausted()) {
        break;
      }
      token = readToken();
      tokens.add(token);
    }

    for (Token markdownToken : markdownPositions.tokensAt(input.position())) {
      markdownToken = processMarkdownToken(markdownToken);
      tokens.add(markdownToken);
    }

    checkMatchingTags();

    token = new EndJavadoc(classicJavadoc ? "*/" : "");
    tokens.add(token);

    ImmutableList<Token> result = tokens.build();
    result = joinAdjacentLiteralsAndAdjacentWhitespace(result);
    result = joinLiteralsAcrossWhitespace(result, classicJavadoc);
    if (classicJavadoc) {
      result = inferParagraphTags(result);
    }
    result = optionalizeSpacesAfterLinks(result);
    result = deindentPreCodeBlocks(result);
    if (classicJavadoc) {
      result = removeTrailingEmptyParagraphTag(result);
    }
    return result;
  }

  private static ImmutableList<Token> removeTrailingEmptyParagraphTag(List<Token> input) {
    int end = input.size() - 1;

    if (end >= 0 && input.get(end) instanceof EndJavadoc) {
      end--;
    }

    while (end >= 0 && input.get(end) instanceof Whitespace) {
      end--;
    }

    if (end < 0 || !(input.get(end) instanceof ParagraphOpenTag)) {
      return ImmutableList.copyOf(input);
    }

    ImmutableList.Builder<Token> result = ImmutableList.builder();
    result.addAll(input.subList(0, end));
    result.addAll(input.subList(input.size() - 1, input.size()));

    return result.build();
  }

  private Token processMarkdownToken(Token markdownToken) {
    // For `...`, we switch to MARKDOWN_CODE_CONTEXT for the duration of the span, and we change the
    // start or end token to a Literal so it will get joined to adjacent Literal tokens. That
    // prevents line breaks adjacent to the backticks in "foo`bar`baz", but still allows them at the
    // spaces in "foo `bar` baz" or "foo` bar `baz".
    switch (markdownToken) {
      case MarkdownCodeSpanStart unused -> {
        contextStack.push(NestingContext.MARKDOWN_CODE_CONTEXT);
        somethingSinceNewline = true;
        return new Literal(markdownToken.value());
      }
      case MarkdownCodeSpanEnd unused -> {
        contextStack.popUntil(NestingContext.MARKDOWN_CODE_CONTEXT);
        somethingSinceNewline = true;
        return new Literal(markdownToken.value());
      }
      case Literal literal -> {
        somethingSinceNewline = true;
        String value = literal.value();
        if (contextStack.contains(NestingContext.BLOCKQUOTE)) {
          value = BLOCKQUOTE_LINE_PREFIX_PATTERN.matcher(value).replaceAll(" ");
        }
        return new Literal(WHITESPACE_PATTERN.matcher(value).replaceAll(" "));
      }
      case MarkdownBlockQuoteOpen unused -> {
        contextStack.push(NestingContext.BLOCKQUOTE);
      }
      case MarkdownBlockQuoteClose unused -> {
        contextStack.popUntil(NestingContext.BLOCKQUOTE);
      }
      default -> {}
    }
    return markdownToken;
  }

  private Token readToken() throws LexException {
    Function<String, Token> tokenFactory = consumeToken();
    String value = input.readAndResetRecorded();
    return tokenFactory.apply(value);
  }

  private Function<String, Token> consumeToken() throws LexException {
    boolean preserveExistingFormatting = preserveExistingFormatting();

    if ((classicJavadoc || preserveExistingFormatting)
        ? input.tryConsumeRegex(NEWLINE_PATTERN)
        : input.tryConsume("\n")) {
      somethingSinceNewline = false;
      return preserveExistingFormatting ? ForcedNewline::new : Whitespace::new;
    }

    if (!classicJavadoc
        && !somethingSinceNewline
        && contextStack.contains(NestingContext.BLOCKQUOTE)
        && input.tryConsumeRegex(BLOCKQUOTE_MARKER_PATTERN)) {
      return BlockQuoteMarker::new;
    }

    if (input.tryConsume(" ") || input.tryConsume("\t")) {
      // TODO(cpovirk): How about weird whitespace chars? Ideally we'd distinguish breaking vs. not.
      // Returning Literal here prevents us from breaking a <pre> line. For more info, see Literal.
      return preserveExistingFormatting ? Literal::new : Whitespace::new;
    }

    if (contextStack.contains(NestingContext.MARKDOWN_CODE_CONTEXT)) {
      // Consume one or more characters. We know the first character isn't a newline or space
      // because we've eliminated those possibilities, and it can't be the end of the `...` span
      // either because that would have caused us to pop MARKDOWN_CODE_CONTEXT from the stack. The
      // remaining characters being matched *could* be those things, so the regex stops at
      // whitespace or a backtick. The *first* character could be a backtick, in constructs like
      // `` `foo` ``, where the backticks adjacent to "foo" are part of the text of the code span.
      //
      // Backslash has no special meaning inside `...` so this code precedes the backslash code.
      verify(input.tryConsumeRegex(WORD_IN_CODE_SPAN_PATTERN));
      somethingSinceNewline = true;
      return Literal::new;
    }
    if (!classicJavadoc) {
      // Markdown backslash handling. \ at end of line, optionally followed by whitespace, is a hard
      // line break. \ elsewhere cancels any special meaning of the following character.
      if (input.tryConsumeRegex(MARKDOWN_HARD_LINE_BREAK_PATTERN)) {
        somethingSinceNewline = false;
        return MarkdownHardLineBreak::new;
      } else if (input.tryConsumeRegex(BACKSLASH_PLUS_CHARACTER_PATTERN)) {
        somethingSinceNewline = true;
        return Literal::new;
      }
    }

    /*
     * TODO(cpovirk): Maybe try to detect things like "{@code\n@GwtCompatible}" that aren't intended
     * as tags. But in the most likely case, in which that happens inside <pre>{@code, we have no
     * great options for fixing it.
     * https://github.com/google/google-java-format/issues/7#issuecomment-197383926
     */
    if (!somethingSinceNewline && input.tryConsumeRegex(FOOTER_TAG_PATTERN)) {
      checkMatchingTags();
      somethingSinceNewline = true;
      return value -> new FooterJavadocTagStart(WHITESPACE_PATTERN.matcher(value).replaceAll(" "));
    }
    somethingSinceNewline = true;

    if (input.tryConsumeRegex(SNIPPET_TAG_OPEN_PATTERN)) {
      // {@snippet ...}
      if (contextStack.containsAny(BRACE_CONTEXTS)) {
        contextStack.push(NestingContext.BRACE_CONTEXT);
        return Literal::new;
      } else {
        contextStack.push(NestingContext.SNIPPET_CONTEXT);
        return SnippetBegin::new;
      }
    } else if (input.tryConsumeRegex(INLINE_TAG_OPEN_PATTERN)) {
      // {@foo ...}. We recognize this even in something like {@code {@foo ...}}, but it doesn't
      // make any difference.
      contextStack.push(NestingContext.INLINE_TAG_CONTEXT);
      return Literal::new;
    } else if (input.tryConsume("{")) {
      // A left brace that is not the start of {@foo}. We record the brace, for cases like
      // `{@code foo{bar}}`, where the second right brace is the end of the tag.
      if (contextStack.containsAny(BRACE_CONTEXTS)) {
        contextStack.push(NestingContext.BRACE_CONTEXT);
      }
      return Literal::new;
    } else if (input.tryConsume("}")) {
      var popped = contextStack.popIfIn(BRACE_CONTEXTS);
      if (popped == NestingContext.SNIPPET_CONTEXT) {
        return SnippetEnd::new;
      }
      return Literal::new;
    }

    // Inside an inline tag, don't do any HTML interpretation.
    if (contextStack.containsAny(TAG_CONTEXTS)) {
      verify(input.tryConsumeRegex(literalPattern()));
      return Literal::new;
    }

    if (input.tryConsumeRegex(PRE_OPEN_PATTERN)) {
      contextStack.push(NestingContext.HTML_PRE_CONTEXT);
      return preserveExistingFormatting ? Literal::new : PreOpenTag::new;
    } else if (input.tryConsumeRegex(PRE_CLOSE_PATTERN)) {
      contextStack.popUntil(NestingContext.HTML_PRE_CONTEXT);
      return preserveExistingFormatting() ? Literal::new : PreCloseTag::new;
    }

    // In Markdown Javadoc, emit `<code>`/`</code>` as literals (while still tracking
    // HTML_CODE_CONTEXT) so they coalesce with adjacent literals and `joinLiteralsAcrossWhitespace`
    // can pin following block markers (e.g., `<code>end</code> -`) onto them. Classic Javadoc keeps
    // `CodeOpenTag`/`CodeCloseTag` because `inferParagraphTags` only inserts `<p>` between
    // `Literal` tokens.
    if (input.tryConsumeRegex(CODE_OPEN_PATTERN)) {
      contextStack.push(NestingContext.HTML_CODE_CONTEXT);
      return (!classicJavadoc || preserveExistingFormatting) ? Literal::new : CodeOpenTag::new;
    } else if (input.tryConsumeRegex(CODE_CLOSE_PATTERN)) {
      contextStack.popUntil(NestingContext.HTML_CODE_CONTEXT);
      return (!classicJavadoc || preserveExistingFormatting()) ? Literal::new : CodeCloseTag::new;
    }

    if (input.tryConsumeRegex(TABLE_OPEN_PATTERN)) {
      contextStack.push(NestingContext.TABLE);
      return preserveExistingFormatting ? Literal::new : TableOpenTag::new;
    } else if (input.tryConsumeRegex(TABLE_CLOSE_PATTERN)) {
      contextStack.popUntil(NestingContext.TABLE);
      return preserveExistingFormatting() ? Literal::new : TableCloseTag::new;
    }

    if (preserveExistingFormatting) {
      verify(input.tryConsumeRegex(literalPattern()));
      return Literal::new;
    }

    if (input.tryConsumeRegex(PARAGRAPH_OPEN_PATTERN)) {
      return ParagraphOpenTag::new;
    } else if (input.tryConsumeRegex(PARAGRAPH_CLOSE_PATTERN)) {
      return ParagraphCloseTag::new;
    } else if (input.tryConsumeRegex(LIST_OPEN_PATTERN)) {
      return ListOpenTag::new;
    } else if (input.tryConsumeRegex(LIST_CLOSE_PATTERN)) {
      return ListCloseTag::new;
    } else if (input.tryConsumeRegex(LIST_ITEM_OPEN_PATTERN)) {
      return ListItemOpenTag::new;
    } else if (input.tryConsumeRegex(LIST_ITEM_CLOSE_PATTERN)) {
      return ListItemCloseTag::new;
    } else if (input.tryConsumeRegex(BLOCKQUOTE_OPEN_PATTERN)) {
      return BlockQuoteOpenTag::new;
    } else if (input.tryConsumeRegex(BLOCKQUOTE_CLOSE_PATTERN)) {
      return BlockQuoteCloseTag::new;
    } else if (input.tryConsumeRegex(HEADER_OPEN_PATTERN)) {
      return HeaderOpenTag::new;
    } else if (input.tryConsumeRegex(HEADER_CLOSE_PATTERN)) {
      return HeaderCloseTag::new;
    } else if (input.tryConsumeRegex(BR_PATTERN)) {
      return BrTag::new;
    } else if (input.tryConsumeRegex(MOE_BEGIN_STRIP_COMMENT_PATTERN)) {
      return value -> new MoeBeginStripComment(WHITESPACE_PATTERN.matcher(value).replaceAll(" "));
    } else if (input.tryConsumeRegex(MOE_END_STRIP_COMMENT_PATTERN)) {
      return value -> new MoeEndStripComment(WHITESPACE_PATTERN.matcher(value).replaceAll(" "));
    } else if (input.tryConsumeRegex(HTML_COMMENT_PATTERN)) {
      return HtmlComment::new;
    } else if (input.tryConsumeRegex(literalPattern())) {
      return Literal::new;
    }
    throw new AssertionError();
  }

  private boolean preserveExistingFormatting() {
    return contextStack.containsAny(PRESERVE_FORMATTING_CONTEXTS);
  }

  private void checkMatchingTags() throws LexException {
    if (!contextStack.isEmpty()) {
      throw new LexException();
    }
  }

  /// Join together adjacent literal tokens, and join together adjacent whitespace tokens.
  ///
  /// For literal tokens, this means something like `["<b>", "foo", "</b>"] => ["<b>foo</b>"]`. See
  /// [#literalPattern()] for discussion of why those tokens are separate to begin with.
  ///
  /// Whitespace tokens are treated analogously. The joining of whitespace tokens allows our
  /// Markdown output to detect "loose lists" and our Traditional output to [infer where to place
  /// paragraph tags][#inferParagraphTags].
  ///
  /// Note that we do *not* merge a literal token and a whitespace token together.
  private static ImmutableList<Token> joinAdjacentLiteralsAndAdjacentWhitespace(List<Token> input) {
    /*
     * Note: Our final token is always END_JAVADOC. This saves us some trouble:
     *
     * - Our inner while() doesn't need a hasNext() check.
     *
     * - We don't need to check for leftover accumulated literals after we exit the loop.
     */
    ImmutableList.Builder<Token> output = ImmutableList.builder();
    StringBuilder accumulated = new StringBuilder();

    for (PeekingIterator<Token> tokens = peekingIterator(input.iterator()); tokens.hasNext(); ) {
      if (tokens.peek() instanceof Literal) {
        accumulated.append(tokens.next().value());
        continue;
      }

      if (!accumulated.isEmpty()) {
        output.add(new Literal(accumulated.toString()));
        accumulated.setLength(0);
      }

      if (tokens.peek() instanceof Whitespace) {
        output.add(new Whitespace(consumeAdjacentWhitespace(tokens)));
      } else {
        output.add(tokens.next());
      }
    }

    return output.build();
  }

  /// Join literal tokens separated by whitespace when breaking between them would change the
  /// meaning of the comment (for example, placing `@`, a Markdown block marker, or an OpenJDK
  /// paragraph-ending token at the start of a wrapped line) or when joining a hyphenated word
  /// broken across a line.
  ///
  /// This method must be called after [#joinAdjacentLiteralsAndAdjacentWhitespace], as it assumes
  /// that adjacent literal tokens and adjacent whitespace tokens (including ignored
  /// [BlockQuoteMarker] tokens) have already been merged.
  private static ImmutableList<Token> joinLiteralsAcrossWhitespace(
      List<Token> input, boolean classicJavadoc) {
    ImmutableList.Builder<Token> output = ImmutableList.builder();
    StringBuilder accumulated = new StringBuilder();

    for (int i = 0; i < input.size(); ) {
      Token token = input.get(i);
      if (token instanceof Literal) {
        accumulated.append(token.value());
        i++;
        continue;
      }

      if (accumulated.isEmpty()) {
        if (!classicJavadoc && token instanceof FooterJavadocTagStart) {
          StringBuilder tagText = new StringBuilder(token.value());
          i++;
          while (isSameParagraphWhitespace(input.get(i))
              && input.get(i + 1) instanceof Literal next
              && couldStartMarkdownBlockOrEndParagraph(input, i + 1)) {
            tagText.append(" ").append(next.value());
            i += 2;
          }
          output.add(new FooterJavadocTagStart(tagText.toString()));
          continue;
        }
        output.add(token);
        i++;
        continue;
      }

      if (isSameParagraphWhitespace(token) && input.get(i + 1) instanceof Literal next) {
        String nextValue = next.value();
        if (nextValue.startsWith("@")) {
          /*
           * If we see whitespace followed by a "@" literal, join it onto the previous literal so
           * we won't insert a line break before "@", turning it into a tag.
           */
          accumulated.append(" ").append(nextValue);
          i += 2;
          continue;
        }
        if (token.value().contains("\n")
            && isHyphenatedWordEnd(accumulated)
            && isWordStart(nextValue)
            && !isSuspendedHyphenConjunction(nextValue)) {
          accumulated.append(nextValue);
          i += 2;
          continue;
        }
        if (!classicJavadoc && couldStartMarkdownBlockOrEndParagraph(input, i + 1)) {
          /*
           * In Markdown Javadoc, joining a block-marker or paragraph-ending literal onto the
           * preceding literal prevents line wrapping from placing it at the start of a continuation
           * line, where CommonMark would parse it as a new block or OpenJDK's
           * DocTreeMaker.SentenceBreaker would end the summary paragraph early.
           */
          accumulated.append(" ").append(nextValue);
          i += 2;
          continue;
        }
      }

      output.add(new Literal(accumulated.toString()));
      accumulated.setLength(0);
      output.add(token);
      i++;
    }

    return output.build();
  }

  private static boolean isSameParagraphWhitespace(Token token) {
    return token instanceof Whitespace whitespace && !hasMultipleNewlines(whitespace.value());
  }

  private static boolean couldStartMarkdownBlockOrEndParagraph(List<Token> input, int index) {
    String s = input.get(index).value();
    return switch (s.charAt(0)) {
      // OpenJDK's DocTreeMaker.SentenceBreaker ends the first-sentence paragraph on
      // `\n {0,3}[-+*#=_>]`, and its normalizeMarkdown replaces `.` with `-` inside `<...>`,
      // `[...]`, `(...)`, and `` `...` `` before matching that regex. Pinning any token starting
      // with these characters avoids truncating method, type, and `@deprecated` summaries (and
      // leaving unclosed code spans), and also subsumes CommonMark bullet lists (`-`, `+`, `*`),
      // block quotes (`>`), ATX headings (`#`), setext heading underlines (`-`, `=`), thematic
      // breaks (`---`, `***`, `___`), and `-`-prefixed GFM table separators.
      case '-', '+', '*', '#', '=', '_', '>', '.' -> true;
      case '~' -> s.startsWith("~~~");
      case '<' -> MARKDOWN_HTML_BLOCK_START_PATTERN.matcher(s).lookingAt();
      case ':' -> MARKDOWN_TABLE_SEPARATOR_PATTERN.matcher(s).matches();
      case '|' ->
          s.equals("|")
              ? isFollowedByTableSeparator(input, index)
              : MARKDOWN_TABLE_SEPARATOR_PATTERN.matcher(s).matches();
      case '0', '1' -> MARKDOWN_ORDERED_LIST_ITEM_PATTERN.matcher(s).matches();
      case '`' -> MARKDOWN_BACKTICK_FENCE_PATTERN.matcher(s).matches();
      default -> false;
    };
  }

  private static boolean isFollowedByTableSeparator(List<Token> input, int pipeIndex) {
    return isSameParagraphWhitespace(input.get(pipeIndex + 1))
        && input.get(pipeIndex + 2) instanceof Literal next
        && MARKDOWN_TABLE_SEPARATOR_PATTERN.matcher(next.value()).matches();
  }

  private static boolean isHyphenatedWordEnd(CharSequence cs) {
    int length = cs.length();
    return length >= 2 && cs.charAt(length - 1) == '-' && isWordChar(cs.charAt(length - 2));
  }

  private static boolean isWordChar(char c) {
    return Character.isLetterOrDigit(c) || c == '_';
  }

  private static boolean isWordStart(String s) {
    return !s.isEmpty() && isWordChar(s.charAt(0));
  }

  private static boolean isSuspendedHyphenConjunction(String s) {
    return s.equals("and") || s.equals("or");
  }

  private static String consumeAdjacentWhitespace(PeekingIterator<Token> tokens) {
    StringBuilder seenWhitespace = new StringBuilder();
    while (tokens.peek() instanceof Whitespace || tokens.peek() instanceof BlockQuoteMarker) {
      Token token = tokens.next();
      if (token instanceof Whitespace) {
        seenWhitespace.append(token.value());
      }
    }
    return seenWhitespace.toString();
  }

  /// Where the input has two consecutive line breaks between literals, insert a `<p>` tag between
  /// the literals.
  ///
  /// This method must be called after [#joinAdjacentLiteralsAndAdjacentWhitespace], as it assumes
  /// that adjacent whitespace tokens have already been joined.
  private static ImmutableList<Token> inferParagraphTags(List<Token> input) {
    ImmutableList.Builder<Token> output = ImmutableList.builder();

    for (PeekingIterator<Token> tokens = peekingIterator(input.iterator()); tokens.hasNext(); ) {
      if (tokens.peek() instanceof Literal) {
        output.add(tokens.next());

        if (tokens.peek() instanceof Whitespace && hasMultipleNewlines(tokens.peek().value())) {
          output.add(tokens.next());

          if (tokens.peek() instanceof Literal) {
            output.add(new ParagraphOpenTag("<p>"));
          }
        }
      } else {
        // TODO(cpovirk): Or just `continue` from the <p> case and move this out of the `else`?
        output.add(tokens.next());
      }
    }

    return output.build();

    /*
     * Note: We do not want to insert <p> tags inside <pre>. Fortunately, the formatter gets that
     * right without special effort on our part. The reason: Line breaks inside a <pre> section are
     * of type FORCED_NEWLINE rather than WHITESPACE.
     */
  }

  /// Replaces whitespace after a `href=...>` token with an "optional link break." This allows us to
  /// output either `<a href=foo>foo</a>` or `<a href=foo>\nfoo</a>`, depending on how much space we
  /// have left on the line.
  ///
  /// This method must be called after [#joinAdjacentLiteralsAndAdjacentWhitespace], as it assumes
  /// that adjacent whitespace tokens have already been joined.
  private static ImmutableList<Token> optionalizeSpacesAfterLinks(List<Token> input) {
    ImmutableList.Builder<Token> output = ImmutableList.builder();

    for (PeekingIterator<Token> tokens = peekingIterator(input.iterator()); tokens.hasNext(); ) {
      if (tokens.peek() instanceof Literal && tokens.peek().value().matches("href=[^>]*>")) {
        output.add(tokens.next());

        if (tokens.peek() instanceof Whitespace) {
          output.add(new OptionalLineBreak(tokens.next().value()));
        }
      } else {
        output.add(tokens.next());
      }
    }

    return output.build();

    /*
     * Note: We do not want to insert <p> tags inside <pre>. Fortunately, the formatter gets that
     * right without special effort on our part. The reason: Line breaks inside a <pre> section are
     * of type FORCED_NEWLINE rather than WHITESPACE.
     */
  }

  /// Adjust indentation inside `<pre>{@code` blocks.
  ///
  /// Also trim leading and trailing blank lines, and move the trailing `}` to its own line.
  private static ImmutableList<Token> deindentPreCodeBlocks(List<Token> input) {
    // TODO: b/323389829 - De-indent {@snippet ...} blocks, too.
    ImmutableList.Builder<Token> output = ImmutableList.builder();
    for (PeekingIterator<Token> tokens = peekingIterator(input.iterator()); tokens.hasNext(); ) {
      if (!(tokens.peek() instanceof PreOpenTag)) {
        output.add(tokens.next());
        continue;
      }

      output.add(tokens.next());
      List<Token> initialNewlines = new ArrayList<>();
      while (tokens.hasNext() && tokens.peek() instanceof ForcedNewline) {
        initialNewlines.add(tokens.next());
      }
      if (!(tokens.peek() instanceof Literal) || !tokens.peek().value().matches("[ \t]*[{]@code")) {
        output.addAll(initialNewlines);
        output.add(tokens.next());
        continue;
      }

      deindentPreCodeBlock(output, tokens);
    }
    return output.build();
  }

  private static void deindentPreCodeBlock(
      ImmutableList.Builder<Token> output, PeekingIterator<Token> tokens) {
    Deque<Token> saved = new ArrayDeque<>();
    output.add(new Literal(tokens.next().value().trim()));
    while (tokens.hasNext() && !(tokens.peek() instanceof PreCloseTag)) {
      Token token = tokens.next();
      saved.addLast(token);
    }
    while (!saved.isEmpty() && saved.peekFirst() instanceof ForcedNewline) {
      saved.removeFirst();
    }
    while (!saved.isEmpty() && saved.peekLast() instanceof ForcedNewline) {
      saved.removeLast();
    }
    if (saved.isEmpty()) {
      return;
    }

    // move the trailing `}` to its own line
    Token last = saved.peekLast();
    boolean trailingBrace = false;
    if (last instanceof Literal && last.value().endsWith("}")) {
      saved.removeLast();
      if (last.length() > 1) {
        saved.addLast(new Literal(last.value().substring(0, last.value().length() - 1)));
        saved.addLast(new ForcedNewline(null));
      }
      trailingBrace = true;
    }

    int trim = -1;
    for (Token token : saved) {
      if (token instanceof Literal) {
        int idx = CharMatcher.isNot(' ').indexIn(token.value());
        if (idx != -1 && (trim == -1 || idx < trim)) {
          trim = idx;
        }
      }
    }

    output.add(new ForcedNewline("\n"));
    for (Token token : saved) {
      if (token instanceof Literal) {
        output.add(
            new Literal(
                trim > 0 && token.length() > trim ? token.value().substring(trim) : token.value()));
      } else {
        output.add(token);
      }
    }

    if (trailingBrace) {
      output.add(new Literal("}"));
    } else {
      output.add(new ForcedNewline("\n"));
    }
  }

  /// Contexts that imply that we should not do HTML interpretation.
  private static final ImmutableSet<NestingContext> TAG_CONTEXTS =
      ImmutableSet.of(NestingContext.SNIPPET_CONTEXT, NestingContext.INLINE_TAG_CONTEXT);

  /// Contexts that are opened by a left brace and closed by a matching right brace. These are the
  /// ones where a nested left brace should open a nested context.
  private static final ImmutableSet<NestingContext> BRACE_CONTEXTS =
      ImmutableSet.of(
          NestingContext.SNIPPET_CONTEXT,
          NestingContext.INLINE_TAG_CONTEXT,
          NestingContext.BRACE_CONTEXT);

  /// Contexts that preserve formatting, including line breaks and leading whitespace, within the
  /// context.
  private static final ImmutableSet<NestingContext> PRESERVE_FORMATTING_CONTEXTS =
      ImmutableSet.of(
          NestingContext.HTML_PRE_CONTEXT,
          NestingContext.TABLE,
          NestingContext.HTML_CODE_CONTEXT,
          NestingContext.SNIPPET_CONTEXT);

  private static final CharMatcher NEWLINE = CharMatcher.is('\n');

  static boolean hasMultipleNewlines(String s) {
    return NEWLINE.countIn(s) > 1;
  }

  /*
   * This also eats any trailing whitespace before the newline. We would be smart enough to ignore
   * that, anyway -- except in the case of <pre>/<table>, inside which we otherwise leave whitespace
   * intact.
   *
   * We'd remove the trailing whitespace later on (in JavaCommentsHelper.rewrite), but I feel safer
   * stripping it now: It otherwise might confuse our line-length count, which we use for wrapping.
   */
  /*
   * The leading `///` or `*` characters and shared initial whitespace have been removed at the
   * point where this pattern is applied.
   */
  private static final Pattern NEWLINE_PATTERN = compile("[ \t]*\n");
  private static final Pattern WHITESPACE_PATTERN = compile("\\s+");
  private static final Pattern BLOCKQUOTE_MARKER_PATTERN = compile("> ?");
  private static final Pattern BLOCKQUOTE_LINE_PREFIX_PATTERN = compile("\n(?:[ \t]*>[ \t]?)+");

  // We ensure elsewhere that we match this only at the beginning of a line.
  // Only match tags that start with a lowercase letter, to avoid false matches on unescaped
  // annotations inside code blocks.
  // Match "@param <T>" specially in case the <T> is a <P> or other HTML tag we treat specially.
  private static final Pattern FOOTER_TAG_PATTERN = compile("@(param\\s+<\\w+>|[a-z]\\w*)");
  private static final Pattern MOE_BEGIN_STRIP_COMMENT_PATTERN =
      compile("<!--\\s*M" + "OE:begin_intracomment_strip\\s*-->");
  private static final Pattern MOE_END_STRIP_COMMENT_PATTERN =
      compile("<!--\\s*M" + "OE:end_intracomment_strip\\s*-->");
  private static final Pattern HTML_COMMENT_PATTERN = compile("<!--.*?-->", DOTALL);
  private static final Pattern PRE_OPEN_PATTERN = openTagPattern("pre");
  private static final Pattern PRE_CLOSE_PATTERN = closeTagPattern("pre");
  private static final Pattern CODE_OPEN_PATTERN = openTagPattern("code");
  private static final Pattern CODE_CLOSE_PATTERN = closeTagPattern("code");
  private static final Pattern TABLE_OPEN_PATTERN = openTagPattern("table");
  private static final Pattern TABLE_CLOSE_PATTERN = closeTagPattern("table");
  private static final Pattern LIST_OPEN_PATTERN = openTagPattern("ul|ol|dl");
  private static final Pattern LIST_CLOSE_PATTERN = closeTagPattern("ul|ol|dl");
  private static final Pattern LIST_ITEM_OPEN_PATTERN = openTagPattern("li|dt|dd");
  private static final Pattern LIST_ITEM_CLOSE_PATTERN = closeTagPattern("li|dt|dd");
  private static final Pattern HEADER_OPEN_PATTERN = openTagPattern("h[1-6]");
  private static final Pattern HEADER_CLOSE_PATTERN = closeTagPattern("h[1-6]");
  private static final Pattern PARAGRAPH_OPEN_PATTERN = openTagPattern("p");
  private static final Pattern PARAGRAPH_CLOSE_PATTERN = closeTagPattern("p");
  private static final Pattern BLOCKQUOTE_OPEN_PATTERN = openTagPattern("blockquote");
  private static final Pattern BLOCKQUOTE_CLOSE_PATTERN = closeTagPattern("blockquote");
  private static final Pattern BR_PATTERN = openTagPattern("br");
  private static final Pattern SNIPPET_TAG_OPEN_PATTERN = compile("[{]@snippet\\b");
  private static final Pattern INLINE_TAG_OPEN_PATTERN = compile("[{]@\\w*");
  private static final Pattern WORD_IN_CODE_SPAN_PATTERN = compile(".[^ \t\n`]*");
  private static final Pattern MARKDOWN_HARD_LINE_BREAK_PATTERN = compile("\\\\[ \t]*\n");
  private static final Pattern BACKSLASH_PLUS_CHARACTER_PATTERN = compile("\\\\.");

  // GFM table separator tokens (`|-|`, `|---`, `:--`, `--:`, `---`, etc.).
  private static final Pattern MARKDOWN_TABLE_SEPARATOR_PATTERN = compile("[:|-]*-[:|-]*");

  // Ordered list items starting at 1 (only start number 1 can interrupt a paragraph).
  private static final Pattern MARKDOWN_ORDERED_LIST_ITEM_PATTERN = compile("0{0,8}1[.)]");

  // Backtick code fence openers (three or more backticks with no closing backtick in the token).
  private static final Pattern MARKDOWN_BACKTICK_FENCE_PATTERN = compile("`{3,}[^`]*");

  // CommonMark HTML block types 1-6, which can interrupt a paragraph (type 7 cannot).
  private static final Pattern MARKDOWN_HTML_BLOCK_START_PATTERN =
      compile(
          """
          <(?:script|pre|style|textarea)(?:>|$)
          |<!--
          |<\\?
          |<![a-z]
          |<!\\[CDATA\\[
          |</?(?:address|article|aside
            |base|basefont|blockquote|body
            |caption|center|col|colgroup
            |dd|details|dialog|dir|div|dl|dt
            |fieldset|figcaption|figure|footer|form|frame|frameset
            |h1|h2|h3|h4|h5|h6|head|header|hr|html
            |iframe
            |legend|li|link
            |main|menu|menuitem
            |nav|noframes
            |ol|optgroup|option
            |p|param
            |search|section|summary
            |table|tbody|td|tfoot|th|thead|title|tr|track
            |ul)(?:/?>|$)
          """,
          CASE_INSENSITIVE | COMMENTS);

  /*
   * We exclude < so that we don't swallow following HTML tags. This lets us fix up "foo<p>" (~400
   * hits in Google-internal code).
   *
   * TODO(cpovirk): might not need to exclude @ or *.
   */
  private static final Pattern CLASSIC_LITERAL_PATTERN = compile(".[^ \t\n@<{}*]*", DOTALL);

  /*
   * Many characters have special meaning in Markdown. Rather than list them all, we'll just match
   * a sequence of alphabetic characters. Even digits can have special meaning, for numbered lists.
   */
  private static final Pattern MARKDOWN_LITERAL_PATTERN = compile(".\\p{IsAlphabetic}*", DOTALL);

  /// The pattern used for "literals", things that do not have any special formatting meaning. This
  /// doesn't have to be a maximal sequence of literal characters, since adjacent literals will be
  /// joined together in a later step.
  private Pattern literalPattern() {
    return classicJavadoc ? CLASSIC_LITERAL_PATTERN : MARKDOWN_LITERAL_PATTERN;
  }

  private static Pattern openTagPattern(String namePattern) {
    return compile(format("<(?:%s)\\b[^>]*>", namePattern), CASE_INSENSITIVE);
  }

  private static Pattern closeTagPattern(String namePattern) {
    return compile(format("</(?:%s)\\b[^>]*>", namePattern), CASE_INSENSITIVE);
  }

  static class LexException extends Exception {
    LexException() {}

    LexException(Throwable cause) {
      super(cause);
    }
  }
}
