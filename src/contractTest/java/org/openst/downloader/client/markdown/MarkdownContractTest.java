package org.openst.downloader.client.markdown;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import org.openst.downloader.client.markdown.MarkdownRenderer.Alignment;
import org.openst.downloader.client.markdown.MarkdownRenderer.MdBlock;
import org.openst.downloader.client.markdown.MarkdownRenderer.MdBlock.CodeBlock;
import org.openst.downloader.client.markdown.MarkdownRenderer.MdBlock.ImageBlock;
import org.openst.downloader.client.markdown.MarkdownRenderer.MdBlock.TableBlock;
import org.openst.downloader.client.markdown.MarkdownRenderer.MdBlock.TextBlock;
import org.openst.downloader.client.platform.PlatformText;
import org.openst.downloader.util.Threads;

public final class MarkdownContractTest {
  public static void main(String[] args) throws Exception {
    // 保留解析的五秒截止时间，但不把 Minecraft 聊天组件和解析器类初始化算进去。
    Class.forName(MarkdownRenderer.class.getName());
    Component.literal("").getString();
    var worker = Executors.newSingleThreadExecutor(Threads.daemonFactory("markdown-contract-"));
    try {
      worker.submit(() -> {
        keepsListAndNestedInlineStyles();
        stylesEveryHeadingLevelAndSetext();
        keepsCaptionsAndImagesInSourceOrder();
        keepsHtmlImagesInSourceOrderWithoutActivatingOtherHtml();
        onlyMakesHttpLinksInteractive();
        preservesLiteralCodeAndHtml();
        separatesParagraphsAndQuotes();
        parsesRulesAndAlignedTablesWithoutLosingRows();
        preservesMalformedAndEmptyInput();
        parsesBundledDescriptions();
      }).get(5, TimeUnit.SECONDS);
    } finally {
      worker.shutdownNow();
    }
    System.out.println("Markdown contracts verified");
  }

  private static void keepsListAndNestedInlineStyles() {
    List<TextBlock> blocks = textBlocks(MarkdownRenderer.render("""
      - **核心** and **outer *inner* end**
        - ~~old~~ and \\*literal\\*

      7. **ordered**
      8. second

      - [x] **done**
      - [ ] pending
      """));
    TextBlock first = containing(blocks, "核心");
    equal("• 核心 and outer inner end", first.component().getString());
    styled(first.component(), "核心", Style::isBold);
    styled(first.component(), "inner", style -> style.isBold() && style.isItalic());
    styled(first.component(), " end", style -> style.isBold() && !style.isItalic());
    styled(first.component(), " and ", style -> !style.isBold() && !style.isItalic());
    TextBlock nested = containing(blocks, "old");
    equal(first.indent() + 1, nested.indent());
    styled(nested.component(), "old", Style::isStrikethrough);
    styled(nested.component(), "*literal*", style -> !style.isItalic());
    equal("7. ordered", containing(blocks, "ordered").component().getString());
    styled(containing(blocks, "ordered").component(), "ordered", Style::isBold);
    equal("8. second", containing(blocks, "second").component().getString());
    equal("• ☑ done", containing(blocks, "done").component().getString());
    equal("• ☐ pending", containing(blocks, "pending").component().getString());
    styled(containing(blocks, "done").component(), "done", Style::isBold);
  }

  private static void stylesEveryHeadingLevelAndSetext() {
    StringBuilder markdown = new StringBuilder();
    for (int level = 1; level <= 6; level++) {
      markdown.append("#".repeat(level)).append(" Title ").append(level)
        .append(" *detail*\n\n");
    }
    markdown.append("Setext **title**\n================\n");
    List<TextBlock> blocks = textBlocks(MarkdownRenderer.render(markdown.toString()));
    equal(7, blocks.size());
    for (int level = 1; level <= 6; level++) {
      Component heading = blocks.get(level - 1).component();
      equal("Title " + level + " detail", heading.getString());
      styled(heading, "Title", style -> style.isBold() && style.getColor() != null);
      styled(heading, "detail", style -> style.isBold() && style.isItalic());
    }
    equal("Setext title", blocks.get(6).component().getString());
    styled(blocks.get(6).component(), "Setext", Style::isBold);
  }

  private static void keepsCaptionsAndImagesInSourceOrder() {
    List<MdBlock> blocks = withoutGaps(MarkdownRenderer.render(
      "> **流程图：**![a *diagram*](https://images.invalid/a_(b).png) trailing "
        + "![escaped](images/a\\(b\\).png) tail"));
    equal(5, blocks.size());
    TextBlock caption = (TextBlock) blocks.get(0);
    equal("流程图：", caption.component().getString());
    equal(true, caption.quote());
    styled(caption.component(), "流程图：", Style::isBold);
    ImageBlock absolute = (ImageBlock) blocks.get(1);
    equal("https://images.invalid/a_(b).png", absolute.url());
    equal("a diagram", absolute.alt());
    equal(caption.indent(), absolute.indent());
    equal(" trailing ", ((TextBlock) blocks.get(2)).component().getString());
    equal("images/a(b).png", ((ImageBlock) blocks.get(3)).url());
    equal(" tail", ((TextBlock) blocks.get(4)).component().getString());
    List<MdBlock> unsafe = MarkdownRenderer.render(
      "![bad](data:image/png;base64,AAAA) ![file](file:///tmp/x.png) "
        + "![script](javascript:alert(1)) ![net](//outside.invalid/a.png)");
    equal(0L, unsafe.stream().filter(ImageBlock.class::isInstance).count());
    String literal = joinedText(unsafe);
    check(literal.contains("data:image/png;base64,AAAA"), "Unsafe image source disappeared");
    check(literal.contains("javascript:alert(1)"), "Unsafe image source disappeared");
    equal("/content/图/a b.png", ((ImageBlock) withoutGaps(
      MarkdownRenderer.render("![relative](</content/图/a b.png>)")).get(0)).url());
  }

  private static void keepsHtmlImagesInSourceOrderWithoutActivatingOtherHtml() {
    List<MdBlock> inline = withoutGaps(MarkdownRenderer.render("""
      **流程图：**<IMG alt='a &amp; b > c' src="images/a%20b.png?raw=1&amp;size=full"> tail
      """));
    equal(3, inline.size());
    equal("流程图：", ((TextBlock) inline.get(0)).component().getString());
    styled(((TextBlock) inline.get(0)).component(), "流程图：", Style::isBold);
    equal(new ImageBlock("images/a%20b.png?raw=1&size=full", "a & b > c", 0), inline.get(1));
    equal(" tail", ((TextBlock) inline.get(2)).component().getString());

    List<MdBlock> block = withoutGaps(MarkdownRenderer.render("""
      <div align="center">
      <img src='/content/装置/shared/a%20b.png' alt="原图 &#35;1" width="640">
      <img src=../shared/diagram.png alt=diagram />
      </div>
      """));
    List<ImageBlock> images = block.stream().filter(ImageBlock.class::isInstance)
      .map(ImageBlock.class::cast).toList();
    equal(List.of(new ImageBlock("/content/装置/shared/a%20b.png", "原图 #1", 0),
      new ImageBlock("../shared/diagram.png", "diagram", 0)), images);
    String literal = joinedText(block);
    check(literal.contains("<div align=\"center\">") && literal.contains("</div>"),
      "Unsupported HTML around images must remain literal");

    String inert = """
      <script>const text = '<img src="https://images.invalid/script.png">';</script>

      <!-- <img src="https://images.invalid/comment.png"> -->

      `<img src="https://images.invalid/code.png">`

      before <script>'<img src="https://images.invalid/inline-script.png">'</script> after

      <img src="jav&#97;script:alert(1)" onerror="alert(1)">
      <img src="file:///secret">
      <img data-src="https://images.invalid/lazy.png">
      """;
    List<MdBlock> rejected = MarkdownRenderer.render(inert);
    equal(0L, rejected.stream().filter(ImageBlock.class::isInstance).count());
    check(joinedText(rejected).contains("onerror=\"alert(1)\""), "Unsafe image markup lost");
  }

  private static void onlyMakesHttpLinksInteractive() {
    Component component = textBlocks(MarkdownRenderer.render("""
      before [**site**](https://example.invalid/a_(b)?x=1&y=2) after [reference][id].

      [id]: http://example.invalid/reference
      """)).get(0).component();
    equal("before site after reference.", component.getString());
    styled(component, "site", style -> style.isBold() && style.isUnderlined()
      && url(style, "https://example.invalid/a_(b)?x=1&y=2"));
    styled(component, "reference", style -> url(style, "http://example.invalid/reference"));
    Component spaced = textBlocks(MarkdownRenderer.render(
      "[spaces](<https://example.invalid/a b>) [encoded](https://example.invalid/a%20b)"))
      .get(0).component();
    styled(spaced, "spaces", style -> url(style, "https://example.invalid/a%20b"));
    styled(spaced, "encoded", style -> url(style, "https://example.invalid/a%20b"));
    styled(component, "before ", style -> style.getClickEvent() == null);
    styled(component, " after ", style -> style.getClickEvent() == null);
    Component unsafe = textBlocks(MarkdownRenderer.render(
      "[a](javascript:alert(1)) [b](file:///tmp/x) [c](run_command:/op) "
        + "[d](https:///missing-host) [allowed](https://example.invalid/a)"))
      .get(0).component();
    styled(unsafe, "javascript:alert(1)", style -> style.getClickEvent() == null);
    styled(unsafe, "file:///tmp/x", style -> style.getClickEvent() == null);
    styled(unsafe, "run_command:/op", style -> style.getClickEvent() == null);
    styled(unsafe, "https:///missing-host", style -> style.getClickEvent() == null);
    styled(unsafe, "allowed", style -> url(style, "https://example.invalid/a"));
  }

  private static void preservesLiteralCodeAndHtml() {
    List<MdBlock> blocks = withoutGaps(MarkdownRenderer.render("""
      `**not bold** [not a link](https://example.invalid)` then **strong**

      ```java extra-info
      **literal** <script>x()</script>
        indented
      ```

          *indented code*

      <script>alert('inert')</script>

      inline <b>HTML</b> remains.
      """));
    Component inline = ((TextBlock) blocks.get(0)).component();
    equal("**not bold** [not a link](https://example.invalid) then strong", inline.getString());
    styled(inline, "**not bold**", style -> !style.isBold() && style.getColor() != null
      && style.getClickEvent() == null);
    styled(inline, "[not a link]", style -> style.getClickEvent() == null);
    styled(inline, "strong", Style::isBold);
    CodeBlock fenced = (CodeBlock) blocks.get(1);
    equal("java", fenced.language());
    equal("**literal** <script>x()</script>\n  indented\n", fenced.code());
    equal("*indented code*\n", ((CodeBlock) blocks.get(2)).code());
    equal("", ((CodeBlock) blocks.get(2)).language());
    check(joinedText(blocks).contains("<script>alert('inert')</script>"), "HTML block lost");
    check(joinedText(blocks).contains("inline <b>HTML</b> remains."), "Inline HTML lost");
  }

  private static void separatesParagraphsAndQuotes() {
    List<MdBlock> blocks = MarkdownRenderer.render("first\nsoft  \nhard\n\nsecond\n\n"
      + "> **quote**\n>\n> > *nested*\n\nlast");
    List<TextBlock> text = textBlocks(blocks);
    equal("first soft\nhard", text.get(0).component().getString());
    equal("second", text.get(1).component().getString());
    check(blocks.stream().anyMatch(MdBlock.GapBlock.class::isInstance), "Paragraph gap lost");
    TextBlock quote = containing(text, "quote");
    TextBlock nested = containing(text, "nested");
    equal(true, quote.quote());
    equal(true, nested.quote());
    equal(quote.indent() + 1, nested.indent());
    styled(quote.component(), "quote", Style::isBold);
    styled(nested.component(), "nested", Style::isItalic);
    equal(false, containing(text, "last").quote());
  }

  private static void parsesRulesAndAlignedTablesWithoutLosingRows() {
    List<MdBlock> blocks = withoutGaps(MarkdownRenderer.render("""
      ---
      ***
      ___

      | **Left** | Center | Right |
      | :--- | :---: | ---: |
      | a\\|b | *middle* | 7 |
      | short | row |

      after
      """));
    for (int i = 0; i < 3; i++) {
      check(blocks.get(i) instanceof MdBlock.RuleBlock, "Thematic break lost");
    }
    TableBlock table = (TableBlock) blocks.get(3);
    equal(List.of(Alignment.LEFT, Alignment.CENTER, Alignment.RIGHT), table.alignments());
    equal(List.of("Left", "Center", "Right"), strings(table.header()));
    equal(List.of("a|b", "middle", "7"), strings(table.rows().get(0)));
    equal(List.of("short", "row", ""), strings(table.rows().get(1)));
    styled(table.header().get(0), "Left", Style::isBold);
    styled(table.rows().get(0).get(1), "middle", Style::isItalic);
    equal("after", ((TextBlock) blocks.get(4)).component().getString());
  }

  private static void preservesMalformedAndEmptyInput() {
    equal(List.of(), MarkdownRenderer.render(""));
    equal(List.of(), MarkdownRenderer.render(" \n\t\n"));
    String malformed = "![unfinished](https://example.invalid/a_(b) **open [x](broken";
    equal(malformed, joinedText(MarkdownRenderer.render(malformed)));
    equal("||||", joinedText(MarkdownRenderer.render("||||")));
    equal("unmatched ** _ [ ] ( ) !",
      joinedText(MarkdownRenderer.render("unmatched ** _ [ ] ( ) !")));
    List<MdBlock> unclosed = withoutGaps(MarkdownRenderer.render("```txt\nliteral **code**"));
    equal("literal **code**\n", ((CodeBlock) unclosed.get(0)).code());
  }

  private static void parsesBundledDescriptions() {
    String path = "/assets/openst_downloader/archive/database.json";
    try (InputStream input = MarkdownContractTest.class.getResourceAsStream(path)) {
      if (input == null) {
        throw new AssertionError("Bundled descriptions not on contract-test classpath");
      }
      JsonArray entries = JsonParser.parseReader(
        new InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonArray();
      for (JsonElement element : entries) {
        String description = element.getAsJsonObject().get("description").getAsString();
        List<MdBlock> blocks = MarkdownRenderer.render(description);
        String text = joinedText(blocks);
        for (String phrase : List.of("机器概览", "核心功能", "使用说明", "流程图：")) {
          if (description.contains(phrase)) {
            check(text.contains(phrase), "Description lost " + phrase);
          }
        }
        if (description.contains("**核心功能**")) {
          styled(containing(textBlocks(blocks), "核心功能").component(), "核心功能", Style::isBold);
        }
        if (!description.isBlank()) {
          check(!blocks.isEmpty(), "Nonempty description disappeared");
        }
      }
    } catch (java.io.IOException error) {
      throw new AssertionError("Cannot read bundled descriptions", error);
    }
  }

  private static boolean url(Style style, String destination) {
    return destination.equals(PlatformText.linkTarget(style.getClickEvent()));
  }

  private static List<TextBlock> textBlocks(List<MdBlock> blocks) {
    return blocks.stream().filter(TextBlock.class::isInstance).map(TextBlock.class::cast).toList();
  }

  private static List<MdBlock> withoutGaps(List<MdBlock> blocks) {
    return blocks.stream().filter(block -> !(block instanceof MdBlock.GapBlock)).toList();
  }

  private static List<String> strings(List<Component> components) {
    return components.stream().map(Component::getString).toList();
  }

  private static String joinedText(List<MdBlock> blocks) {
    StringBuilder text = new StringBuilder();
    for (TextBlock block : textBlocks(blocks)) {
      text.append(block.component().getString());
    }
    return text.toString();
  }

  private static TextBlock containing(List<TextBlock> blocks, String text) {
    return blocks.stream().filter(block -> block.component().getString().contains(text))
      .findFirst().orElseThrow(() -> new AssertionError("Missing text: " + text));
  }

  private static void styled(Component component, String text, Predicate<Style> predicate) {
    List<Style> styles = new ArrayList<>();
    component.visit((style, part) -> {
      for (int i = 0; i < part.length(); i++) {
        styles.add(style);
      }
      return Optional.<Void>empty();
    //? if >=26.4 {
    /*}, null, Style.EMPTY);
    *///?} else {
    }, Style.EMPTY);
    //?}
    int start = component.getString().indexOf(text);
    check(start >= 0, "Missing styled text: " + text);
    for (int i = start; i < start + text.length(); i++) {
      check(predicate.test(styles.get(i)), "Wrong style for '" + text + "' at " + i);
    }
  }

  private static void equal(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("Expected <" + expected + ">, got <" + actual + ">");
    }
  }

  private static void check(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }
}
