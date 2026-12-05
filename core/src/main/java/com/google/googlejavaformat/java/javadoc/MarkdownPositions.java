/*
 * Copyright 2026 Google Inc.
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

import static com.google.common.base.Verify.verify;

import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableListMultimap;
import com.google.common.collect.ListMultimap;
import com.google.googlejavaformat.java.javadoc.Token.HeaderCloseTag;
import com.google.googlejavaformat.java.javadoc.Token.HeaderOpenTag;
import com.google.googlejavaformat.java.javadoc.Token.ListCloseTag;
import com.google.googlejavaformat.java.javadoc.Token.ListItemCloseTag;
import com.google.googlejavaformat.java.javadoc.Token.ListItemOpenTag;
import com.google.googlejavaformat.java.javadoc.Token.ListOpenTag;
import com.google.googlejavaformat.java.javadoc.Token.Literal;
import com.google.googlejavaformat.java.javadoc.Token.MarkdownBlockQuoteClose;
import com.google.googlejavaformat.java.javadoc.Token.MarkdownBlockQuoteOpen;
import com.google.googlejavaformat.java.javadoc.Token.MarkdownCodeSpanEnd;
import com.google.googlejavaformat.java.javadoc.Token.MarkdownCodeSpanStart;
import com.google.googlejavaformat.java.javadoc.Token.MarkdownFencedCodeBlock;
import com.google.googlejavaformat.java.javadoc.Token.MarkdownTable;
import com.google.googlejavaformat.java.javadoc.Token.ParagraphCloseTag;
import com.google.googlejavaformat.java.javadoc.Token.ParagraphOpenTag;
import java.util.Objects;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.commonmark.ext.gfm.tables.TableBlock;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.BlockQuote;
import org.commonmark.node.BulletList;
import org.commonmark.node.Code;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.Heading;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.Link;
import org.commonmark.node.LinkReferenceDefinition;
import org.commonmark.node.ListItem;
import org.commonmark.node.Node;
import org.commonmark.node.OrderedList;
import org.commonmark.node.Paragraph;
import org.commonmark.node.ThematicBreak;
import org.commonmark.parser.IncludeSourceSpans;
import org.commonmark.parser.Parser;
import org.commonmark.parser.SourceLines;
import org.commonmark.parser.beta.LinkResult;

/// Determines the locations in a Markdown string where Markdown constructs occur. For example, if
/// position 10 in the string looks like `# Heading\n`, the `positionToToken` map will contain an
/// entry for 10 with a `HeaderOpenTag` token and an entry for (10 + "#&nbsp;Heading".length()) with
/// a `HeaderCloseTag` token. These locations can then be inserted at the appropriate point in the
/// stream of [Token] instances that the lexer produces.
///
/// The text ([Token#value()]) of these inserted tokens is mostly not added to the output, since the
/// original Markdown characters are treated as literals.
final class MarkdownPositions {
  final ImmutableListMultimap<Integer, Token> positionToToken;

  private MarkdownPositions(ImmutableListMultimap<Integer, Token> positionToToken) {
    this.positionToToken = positionToToken;
  }

  static final MarkdownPositions EMPTY = new MarkdownPositions(ImmutableListMultimap.of());

  static MarkdownPositions parse(String input) {
    Node document = PARSER.parse(input);
    ListMultimap<Integer, Token> positionToToken = ArrayListMultimap.create();
    new TokenVisitor(input, positionToToken).visit(document);
    return new MarkdownPositions(ImmutableListMultimap.copyOf(positionToToken));
  }

  ImmutableList<Token> tokensAt(int position) {
    return positionToToken.get(position);
  }

  private static class TokenVisitor {
    private final String input;
    private final ListMultimap<Integer, Token> positionToToken;

    TokenVisitor(String input, ListMultimap<Integer, Token> positionToToken) {
      this.input = input;
      this.positionToToken = positionToToken;
    }

    void visit(Node node) {
      boolean alreadyVisitedChildren = false;
      switch (node) {
        case Heading heading -> visitHeading(heading);
        case Paragraph paragraph -> {
          // Do not insert blank lines after HTML comment blocks when the input had none.
          if (!(paragraph.getPrevious() instanceof HtmlBlock htmlBlock
              && htmlBlock.getLiteral().stripLeading().startsWith("<!--")
              && paragraph.getSourceSpans().getFirst().getLineIndex()
                  == htmlBlock.getSourceSpans().getLast().getLineIndex() + 1)) {
            addSpan(paragraph, PARAGRAPH_OPEN_TOKEN, PARAGRAPH_CLOSE_TOKEN);
          }
        }
        case BulletList bulletList -> addSpan(bulletList, LIST_OPEN_TOKEN, LIST_CLOSE_TOKEN);
        case OrderedList orderedList -> addSpan(orderedList, LIST_OPEN_TOKEN, LIST_CLOSE_TOKEN);
        case ListItem listItem -> alreadyVisitedChildren = visitListItem(listItem);
        case FencedCodeBlock fencedCodeBlock -> visitFencedCodeBlock(fencedCodeBlock);
        case TableBlock tableBlock -> {
          visitTableBlock(tableBlock);
          alreadyVisitedChildren = true;
        }
        case Code code -> visitCodeSpan(code);
        case CodeLink codeLink -> alreadyVisitedChildren = visitCodeLink(codeLink);
        case BlockQuote blockQuote -> alreadyVisitedChildren = visitBlockQuote(blockQuote);
        case IndentedCodeBlock indentedCodeBlock ->
            throw new UnsupportedOperationException("Indented code blocks not supported");
        case ThematicBreak thematicBreak ->
            throw new UnsupportedOperationException("Thematic breaks not supported");
        case LinkReferenceDefinition linkReferenceDefinition ->
            throw new UnsupportedOperationException("Link reference definitions not supported");
        // TODO: others
        default -> {}
      }
      if (!alreadyVisitedChildren) {
        visitNodeList(node.getFirstChild());
      }
    }

    // Returns true if this method visited the children of the given ListItem.
    private boolean visitListItem(ListItem listItem) {
      return visitListItemOrBlockQuote(
          listItem,
          startPosition(listItem) + listItem.getMarkerIndent(),
          LIST_ITEM_START_PATTERN,
          ListItemOpenTag::new,
          LIST_ITEM_CLOSE_TOKEN);
    }

    // Returns true if this method visited the children of the given BlockQuote.
    private boolean visitBlockQuote(BlockQuote blockQuote) {
      // CommonMark can include preceding indentation in the BlockQuote node.
      int start = input.indexOf('>', startPosition(blockQuote));
      return visitListItemOrBlockQuote(
          blockQuote,
          start,
          BLOCKQUOTE_START_PATTERN,
          MarkdownBlockQuoteOpen::new,
          BLOCKQUOTE_CLOSE_TOKEN);
    }

    private boolean visitListItemOrBlockQuote(
        Node node,
        int start,
        Pattern startPattern,
        Function<String, Token> openTokenFactory,
        Token closeToken) {
      Matcher matcher = startPattern.matcher(input).region(start, endPosition(node));
      verify(matcher.lookingAt());
      Token openToken = openTokenFactory.apply(matcher.group(1));
      addSpan(node, openToken, closeToken, matcher.start(1));
      if (node.getFirstChild() instanceof Paragraph paragraph) {
        // A ListItem or BlockQuote typically contains a Paragraph, but we don't want to visit that
        // Paragraph because that would lead us to introduce a line break after the list or quote
        // introduction (the `-` or whatever). So we visit the children and siblings of the
        // Paragraph instead.
        visitNodeList(paragraph.getFirstChild());
        visitNodeList(paragraph.getNext());
        return true;
      }
      return false;
    }

    private void visitHeading(Heading heading) {
      // There are two ways to spell a heading in Markdown:
      // 1. With hashes: `# Heading` `## Subheading`
      // 2. With dashes or underlines: `Heading\n=======` `Subheading\n-------`
      // We currently only support the first kind. We can distinguish the two cases by checking if
      // the heading text contains a newline.
      String s = nodeString(heading);
      if (s.contains("\n")) {
        throw new UnsupportedOperationException("Unsupported heading: " + s);
      }
      addSpan(heading, HEADER_OPEN_TOKEN, HEADER_CLOSE_TOKEN);
    }

    private void visitFencedCodeBlock(FencedCodeBlock fencedCodeBlock) {
      // Any indentation before the code block is part of FencedCodeBlock. This makes sense
      // because the lines inside the code block must also be indented by that amount. That
      // indentation gets subtracted from FencedCodeBlock.getLiteral(), which is the actual text
      // represented by the code block.
      int start = startPosition(fencedCodeBlock) + fencedCodeBlock.getFenceIndent();
      int closingLength =
          Objects.requireNonNullElse(
              fencedCodeBlock.getClosingFenceLength(), fencedCodeBlock.getOpeningFenceLength());
      // We have observed getClosingFenceLength() returning null in some cases.
      MarkdownFencedCodeBlock token =
          new MarkdownFencedCodeBlock(
              input.substring(start, endPosition(fencedCodeBlock)),
              fencedCodeBlock.getFenceCharacter().repeat(fencedCodeBlock.getOpeningFenceLength())
                  + fencedCodeBlock.getInfo(),
              fencedCodeBlock.getFenceCharacter().repeat(closingLength),
              fencedCodeBlock.getLiteral());
      positionToToken.get(start).addLast(token);
    }

    private void visitTableBlock(TableBlock tableBlock) {
      int start = startPosition(tableBlock);
      int end = endPosition(tableBlock);
      positionToToken.get(start).addLast(new MarkdownTable(input.substring(start, end)));
    }

    private void visitCodeSpan(Code code) {
      int start = startPosition(code);
      int end = endPosition(code);
      int count;
      for (count = 0; input.charAt(start + count) == '`'; count++) {
        verify(
            input.charAt(end - 1 - count) == '`',
            "Mismatched backticks: %s",
            input.substring(start, end));
      }
      verify(count > 0, "Code span does not start with backticks: %s", input.substring(start, end));
      String backticks = "`".repeat(count);
      positionToToken.get(start).addLast(new MarkdownCodeSpanStart(backticks));
      positionToToken.get(end - count).addFirst(new MarkdownCodeSpanEnd(backticks));
    }

    // Prevent wrapping inside JEP 467 reference link targets: a line break inside a shortcut link
    // causes javac's MarkdownTransformer to misclassify it as @linkplain (rendering plain text
    // instead of code font with the simplified label), and getRefSpan returns NOPOS for both
    // shortcut and full reference links whose target spans multiple lines.
    private boolean visitCodeLink(CodeLink link) {
      if (link.labelStart < 0) {
        positionToToken.get(startPosition(link)).addLast(new Literal(nodeString(link)));
        return true;
      }
      verify(
          input.charAt(link.labelStart) == '[',
          "Expected '[' at label start %s in %s",
          link.labelStart,
          nodeString(link));
      positionToToken
          .get(link.labelStart)
          .addLast(new Literal(input.substring(link.labelStart, endPosition(link))));
      return false;
    }

    /// Visits the given node and the other nodes that are reachable from it via the
    /// [Node#getNext()] references. Does nothing if `node` is null.
    private void visitNodeList(Node node) {
      for (; node != null; node = node.getNext()) {
        visit(node);
      }
    }

    /// Adds tokens for the given node, `startToken` at the point where the node starts in the
    /// input, and `endToken` at the point where it ends. The `startToken` goes after any other
    /// tokens at that position and the `endToken` goes before any other tokens at that position.
    /// That reflects the structure. For example, at the start of a bullet list, the visitor we will
    /// translate this into [ListOpenTag] then [ListItemOpenTag] at the start position, and
    /// [ListItemCloseTag] then [ListCloseTag] (in that order) at the end position.
    private void addSpan(Node node, Token startToken, Token endToken) {
      addSpan(node, startToken, endToken, startPosition(node));
    }

    private void addSpan(Node node, Token startToken, Token endToken, int startPosition) {
      // We could write the first part more simply as a `put`, but we do it this way for symmetry.
      positionToToken.get(startPosition).addLast(startToken);
      positionToToken.get(endPosition(node)).addFirst(endToken);
    }

    private int startPosition(Node node) {
      return node.getSourceSpans().getFirst().getInputIndex();
    }

    private int endPosition(Node node) {
      var last = node.getSourceSpans().getLast();
      return last.getInputIndex() + last.getLength();
    }

    private String nodeString(Node node) {
      return input.substring(startPosition(node), endPosition(node));
    }
  }

  @Override
  public String toString() {
    return positionToToken.toString();
  }

  private static final class CodeLink extends Link {
    final int labelStart;

    CodeLink(int labelStart) {
      this.labelStart = labelStart;
    }
  }

  private static final Pattern CODE_REFERENCE_PATTERN =
      Pattern.compile(
          "(?:[\\w$]+(?:\\.[\\w$]+)*/)?(?:"
              + "(?:[\\w$]+(?:\\.[\\w$]+)*(?:<[\\w$.,?<>\\\\\\[\\]\\s]+>)?#[\\w$]+|#[\\w$]+|[\\w$]+)"
              + "\\s*\\([\\w$.,?<>\\\\\\[\\]\\s]*\\)"
              + "|[\\w$]+(?:\\.[\\w$]+)*<[\\w$.,?<>\\\\\\[\\]\\s]+>)",
          Pattern.UNICODE_CHARACTER_CLASS);

  private static final Parser PARSER =
      Parser.builder()
          .includeSourceSpans(IncludeSourceSpans.BLOCKS_AND_INLINES)
          .extensions(ImmutableList.of(TablesExtension.create()))
          .linkProcessor((linkInfo, scanner, context) -> {
            if (linkInfo.destination() == null && linkInfo.marker() == null) {
              String label = linkInfo.label();
              String ref = label != null && !label.isEmpty() ? label : linkInfo.text(scanner);
              if (CODE_REFERENCE_PATTERN.matcher(ref).matches()) {
                int labelStart = -1;
                if (label != null && !label.isEmpty()) {
                  SourceLines labelSource =
                      scanner.getSource(linkInfo.afterTextBracket(), scanner.position());
                  labelStart = labelSource.getSourceSpans().getFirst().getInputIndex();
                }
                return LinkResult.wrapTextIn(new CodeLink(labelStart), scanner.position());
              }
            }
            return LinkResult.none();
          })
          .build();

  private static final HeaderOpenTag HEADER_OPEN_TOKEN = new HeaderOpenTag("");
  private static final HeaderCloseTag HEADER_CLOSE_TOKEN = new HeaderCloseTag("");
  private static final ParagraphOpenTag PARAGRAPH_OPEN_TOKEN = new ParagraphOpenTag("");
  private static final ParagraphCloseTag PARAGRAPH_CLOSE_TOKEN = new ParagraphCloseTag("");
  private static final ListOpenTag LIST_OPEN_TOKEN = new ListOpenTag("");
  private static final ListCloseTag LIST_CLOSE_TOKEN = new ListCloseTag("");
  private static final ListItemCloseTag LIST_ITEM_CLOSE_TOKEN = new ListItemCloseTag("");
  private static final MarkdownBlockQuoteClose BLOCKQUOTE_CLOSE_TOKEN =
      new MarkdownBlockQuoteClose("");
  private static final Pattern BLOCKQUOTE_START_PATTERN = Pattern.compile("(> ?)");

  private static final Pattern LIST_ITEM_START_PATTERN =
      Pattern.compile("(([-+*]|[0-9]+[.)])[ \\t]?)");
}
