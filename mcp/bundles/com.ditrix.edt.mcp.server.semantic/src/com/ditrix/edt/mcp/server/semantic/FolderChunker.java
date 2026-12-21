// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Source;

/** Provider-independent character budget shared with method embeddings. */
final class FolderChunker {
    static final String VERSION = "7";
    static final int BUDGET = 768;
    private static final Pattern TOKEN = Pattern.compile("[\\p{L}\\p{M}\\p{N}_]{1,24}|[^\\s]");
    private static final Pattern FENCE = Pattern.compile("^ {0,3}(`{3,}+|~{3,}+).*");
    private static final Pattern THEMATIC_BREAK = Pattern.compile(" {0,3}([-*_])(?:[ \t]*+\\1){2,}+[ \t]*");
    private static final String FEATURE = "Feature|Business Need|Ability|\\u0424\\u0443\\u043d\\u043a\\u0446\\u0438\\u044f|\\u0424\\u0443\\u043d\\u043a\\u0446\\u0438\\u043e\\u043d\\u0430\\u043b\\u044c\\u043d\\u043e\\u0441\\u0442\\u044c|\\u0424\\u0438\\u0447\\u0430|\\u0424\\u0443\\u043d\\u043a\\u0446\\u0438\\u043e\\u043d\\u0430\\u043b|\\u0421\\u0432\\u043e\\u0439\\u0441\\u0442\\u0432\\u043e";
    private static final String RULE = "Rule|\\u041f\\u0440\\u0430\\u0432\\u0438\\u043b\\u043e";
    private static final String BACKGROUND = "Background|\\u041a\\u043e\\u043d\\u0442\\u0435\\u043a\\u0441\\u0442|\\u041f\\u0440\\u0435\\u0434\\u044b\\u0441\\u0442\\u043e\\u0440\\u0438\\u044f";
    /** The Vanessa Automation tag of a step library: its scenarios are reusable steps, not tests. */
    static final String EXPORT_SCENARIOS = "@ExportScenarios";
    private static final int SCENARIO_TEXT_LIMIT = 4 * 768;
    private static final String SCENARIO = "Scenario Outline|Scenario Template|Scenario|Example|\\u0421\\u0442\\u0440\\u0443\\u043a\\u0442\\u0443\\u0440\\u0430 \\u0441\\u0446\\u0435\\u043d\\u0430\\u0440\\u0438\\u044f|\\u0428\\u0430\\u0431\\u043b\\u043e\\u043d \\u0441\\u0446\\u0435\\u043d\\u0430\\u0440\\u0438\\u044f|\\u0421\\u0446\\u0435\\u043d\\u0430\\u0440\\u0438\\u0439|\\u041f\\u0440\\u0438\\u043c\\u0435\\u0440";
    /** A step keyword and whitespace, or an Examples heading; one Pattern per keyword group keeps each one simple. */
    private static final List<Pattern> STEP = List.of(
        stepKeyword("Given|When|Then|And|But|\\*"),
        stepKeyword("\\u0414\\u0430\\u043d\\u043e|\\u041a\\u043e\\u0433\\u0434\\u0430|\\u0422\\u043e\\u0433\\u0434\\u0430|"
            + "\\u0418|\\u041d\\u043e|\\u0414\\u043e\\u043f\\u0443\\u0441\\u0442\\u0438\\u043c|\\u041f\\u0443\\u0441\\u0442\\u044c"),
        stepKeyword("\\u0415\\u0441\\u043b\\u0438|\\u0422\\u043e|\\u0417\\u0430\\u0442\\u0435\\u043c|\\u0422\\u0430\\u043a\\u0436\\u0435|"
            + "\\u041a \\u0442\\u043e\\u043c\\u0443 \\u0436\\u0435|\\u0410|\\u0418\\u043d\\u0430\\u0447\\u0435"),
        Pattern.compile("^\\s*(?:Examples|Scenarios|\\u041f\\u0440\\u0438\\u043c\\u0435\\u0440\\u044b|\\u0417\\u043d\\u0430\\u0447\\u0435\\u043d\\u0438\\u044f)\\s*:.*"));
    private static Pattern stepKeyword(String keywords) {
        return Pattern.compile("^\\s*(?:" + keywords + ")\\s++.*");
    }
    private static boolean isStep(String line) {
        return STEP.stream().anyMatch(step -> step.matcher(line).matches());
    }
    private static Pattern title(String keywords, String dialect) {
        var choices = java.util.Arrays.stream(keywords.split("\\|"))
            .filter(k -> dialect.isEmpty() || (dialect.equals("ru") == k.startsWith("\\u"))).toList();
        return Pattern.compile("^\\s*(?:" + String.join("|", choices) + ")\\s*:\\s*(.*)$");
    }
    private record Block(String text, int start, int end) {}
    private static String cap(String text, int limit) {
        var matcher = TOKEN.matcher(text);
        int end = 0;
        for (int i = 0; i < limit && matcher.find(); i++) { end = matcher.end(); }
        return text.substring(0, end);
    }
    static String language(String text) {
        long ru = text.codePoints().filter(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.CYRILLIC).count();
        long en = text.codePoints().filter(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.LATIN).count();
        long other = text.codePoints().filter(Character::isLetter).count() - ru - en;
        if (ru == 0 && en == 0 || other > Math.max(ru, en)) { return "other"; }
        return ru >= en ? "ru" : "en";
    }
    private static List<Block> paragraphs(String[] lines, int from, int to) {
        var out = new ArrayList<Block>();
        int start = from;
        String fence = null;
        for (int i = from; i < to; i++) {
            var marker = FENCE.matcher(lines[i]);
            if (marker.matches()) {
                String value = marker.group(1);
                if (fence == null) { fence = value; }
                else if (value.charAt(0) == fence.charAt(0) && value.length() >= fence.length()
                    && lines[i].strip().equals(value)) { fence = null; }
            } else if (fence == null && lines[i].isBlank() && (i + 1 == to || !lines[i + 1].isBlank())) {
                addBlock(out, lines, start, i + 1);
                start = i + 1;
            }
        }
        addBlock(out, lines, start, to);
        return out;
    }
    private static void addBlock(List<Block> out, String[] lines, int from, int to) {
        if (from >= to) { return; }
        String text = String.join("\n", java.util.Arrays.copyOfRange(lines, from, to));
        if (text.isBlank()) { return; }
        out.add(new Block(text, from + 1, to));
    }
    private static int newlines(String text) {
        return (int) text.chars().filter(c -> c == '\n').count();
    }
    private static List<Block> chunks(List<Block> paragraphs, boolean overlap, int budget) {
        var blocks = new ArrayList<Block>();
        for (Block paragraph : paragraphs) {
            String text = paragraph.text();
            int line = paragraph.start();
            int offset = 0;
            while (text.length() - offset > budget) {
                int newline = text.lastIndexOf('\n', offset + budget - 1);
                int end = newline >= offset ? newline : offset + budget;
                if (end == offset) { offset++; line++; continue; }
                if (Character.isHighSurrogate(text.charAt(end - 1))) { end--; }
                String piece = text.substring(offset, end);
                int last = line + newlines(piece);
                blocks.add(new Block(piece, line, last));
                line = last + (newline == end ? 1 : 0);
                offset = end + (newline == end ? 1 : 0);
            }
            if (offset < text.length()) { blocks.add(new Block(text.substring(offset), line, paragraph.end())); }
        }
        var result = new ArrayList<Block>();
        int i = 0;
        while (i < blocks.size()) {
            int start = i;
            var text = new StringBuilder();
            while (i < blocks.size()) {
                Block b = blocks.get(i);
                if (i > start && text.length() + 1 + b.text().length() > budget) { break; }
                if (i > start) { text.append('\n'); }
                text.append(b.text());
                i++;
            }
            String raw = text.toString();
            if (!raw.isBlank()) {
                int leading = raw.length() - raw.stripLeading().length();
                int trailing = raw.stripTrailing().length();
                result.add(new Block(raw.strip(), blocks.get(start).start() + newlines(raw.substring(0, leading)),
                    blocks.get(i - 1).end() - newlines(raw.substring(trailing))));
            }
            if (overlap && i < blocks.size() && i - start > 1 &&
                blocks.get(i - 1).text().length() + 1 + blocks.get(i).text().length() <= budget) { i--; }
        }
        return result;
    }
    static List<TextDocument> markdown(String project, String folder, String relative, String content) {
        var result = new ArrayList<TextDocument>();
        var ordinals = new java.util.HashMap<List<String>, Integer>();
        var file = new MarkdownFile(project, folder, relative);
        String[] lines = content.split("\\R", -1);
        int start = lines.length > 0 && lines[0].equals("---") ? frontMatterEnd(lines) : 0;
        var chain = new ArrayList<String>();
        chain.add(relative.substring(relative.lastIndexOf('/') + 1));
        var depths = new ArrayList<Integer>();
        depths.add(0);
        String fence = null;
        int section = start;
        boolean listParagraph = false;
        int i = start;
        while (i < lines.length) {
            var f = FENCE.matcher(lines[i]);
            if (f.matches()) {
                listParagraph = false;
                String marker = f.group(1);
                if (fence == null) { fence = marker; }
                else if (marker.charAt(0) == fence.charAt(0) && marker.length() >= fence.length()
                    && lines[i].strip().equals(marker)) { fence = null; }
                i++;
                continue;
            }
            AtxHeading heading = atxHeading(lines[i]);
            boolean atx = heading != null;
            boolean thematic = THEMATIC_BREAK.matcher(lines[i]).matches();
            // A list item's paragraph may have lazy, even unindented continuation
            // lines. A thematic break after it is not a setext underline.
            if (fence == null) {
                if (lines[i].isBlank() || atx || thematic || lines[i].strip().matches("[-=]+")) { listParagraph = false; }
                else if (lines[i].matches(" {0,3}(?:[-+*]|\\d{1,9}[.)])[ \t].*")) { listParagraph = true; }
            }
            boolean setext = !atx && !thematic && !listParagraph && !lines[i].isBlank() && !lines[i].startsWith("    ") && !lines[i].startsWith("\t") && !lines[i].stripLeading().startsWith("#")
                && !lines[i].strip().matches("[-=]+") && i + 1 < lines.length
                && lines[i + 1].matches(" {0,3}(=+|-+)[ \t]*");
            if (fence == null && (atx || setext)) {
                markdownSection(result, ordinals, file, chain, lines, section, i);
                int depth = atx ? heading.depth() : setextDepth(lines[i + 1]);
                while (depths.get(depths.size() - 1) >= depth) { chain.remove(chain.size() - 1); depths.remove(depths.size() - 1); }
                depths.add(depth);
                chain.add(atx ? heading.title() : lines[i].strip());
                section = i;
                listParagraph = false;
                if (setext) { i++; }
            }
            i++;
        }
        markdownSection(result, ordinals, file, chain, lines, section, lines.length);
        return result;
    }
    /** The heading depth a setext underline gives: 1 for a line of '=', else 2. */
    private static int setextDepth(String underline) {
        return underline.strip().startsWith("=") ? 1 : 2;
    }
    // The first line after a YAML front matter that opens on line 0, or 0 when it is not one.
    private static int frontMatterEnd(String[] lines) {
        boolean key = false;
        for (int i = 1; i < lines.length && i < 100; i++) {
            if (lines[i].equals("---") || lines[i].equals("...")) { return key ? i + 1 : 0; }
            // Before the first key a "#" line reads as a heading: keep the block as Markdown.
            if (lines[i].isBlank() || key && (lines[i].stripLeading().startsWith("#")
                || lines[i].startsWith(" ") || lines[i].startsWith("\t") || lines[i].matches("-[ \t].*"))) { continue; }
            if (!lines[i].matches("[\\p{L}\\p{N}_.-]+:(?:[ \t].*)?")) { return 0; }
            key = true;
        }
        return 0;
    }
    /** The project, folder and relative path every section of one Markdown file carries. */
    private record MarkdownFile(String project, String folder, String relative) {}
    private static void markdownSection(List<TextDocument> result, java.util.Map<List<String>, Integer> ordinals, MarkdownFile file,
        List<String> chain, String[] lines, int start, int end) {
        var key = List.copyOf(chain);
        int part = ordinals.getOrDefault(key, 0);
        for (var b : chunks(paragraphs(lines, start, end), true, TextDocument.bodyBudget(file.relative() + "\n" + String.join(" > ", chain) + "\n", ""))) {
            result.add(new TextDocument(Source.documentation, file.project(), file.folder(), file.relative(), chain, "", "", List.of(),
                0, part++, b.start(), b.end(), b.text(), "", language(b.text())));
        }
        ordinals.put(key, part);
    }

    private enum Kind { FEATURE, RULE, BACKGROUND, SCENARIO }
    private record Title(int line, Kind kind, String name) {}
    private static final Pattern ANY_TITLE = title(FEATURE + "|" + RULE + "|" + BACKGROUND + "|" + SCENARIO, "");

    /** Compared by content; {@code toString} names only sizes, since the lines hold a whole feature file. */
    private record Outline(String[] lines, boolean[] docString, List<Title> titles, int[] boundaries) {
        @Override
        public boolean equals(Object other) {
            return other instanceof Outline that && Arrays.equals(lines, that.lines) && Arrays.equals(docString, that.docString)
                && titles.equals(that.titles) && Arrays.equals(boundaries, that.boundaries);
        }

        @Override
        public int hashCode() {
            return 31 * (31 * (31 * Arrays.hashCode(lines) + Arrays.hashCode(docString)) + titles.hashCode()) + Arrays.hashCode(boundaries);
        }

        @Override
        public String toString() {
            return "Outline[lines=" + lines.length + ", titles=" + titles.size() + ", boundaries=" + boundaries.length + "]";
        }
    }

    /** Titles of a feature file and where each one's block starts (its tags and comments above it). */
    private static Outline outline(String content) {
        String[] lines = content.split("\\R", -1);
        String dialect = dialect(lines);
        var patterns = new java.util.EnumMap<Kind, Pattern>(Kind.class);
        patterns.put(Kind.FEATURE, title(FEATURE, dialect));
        patterns.put(Kind.RULE, title(RULE, dialect));
        patterns.put(Kind.BACKGROUND, title(BACKGROUND, dialect));
        patterns.put(Kind.SCENARIO, title(SCENARIO, dialect));
        boolean[] docString = new boolean[lines.length];
        var titles = new ArrayList<Title>();
        String delimiterOpen = null;
        for (int i = 0; i < lines.length; i++) {
            String delimiter = docStringDelimiter(lines[i]);
            if (delimiterOpen != null) {
                docString[i] = true;
                if (delimiterOpen.equals(delimiter)) { delimiterOpen = null; }
            } else if (delimiter != null) {
                docString[i] = true;
                delimiterOpen = delimiter;
            } else {
                for (var entry : patterns.entrySet()) {
                    var m = entry.getValue().matcher(lines[i]);
                    if (m.matches()) { titles.add(new Title(i, entry.getKey(), m.group(1).strip())); break; }
                }
            }
        }
        int[] boundaries = new int[titles.size()];
        for (int t = 0; t < titles.size(); t++) {
            int floor = t == 0 ? 0 : titles.get(t - 1).line() + 1;
            int boundary = titles.get(t).line();
            while (boundary > floor && !docString[boundary - 1] && (lines[boundary - 1].stripLeading().startsWith("@")
                || lines[boundary - 1].stripLeading().startsWith("#") || lines[boundary - 1].isBlank())) { boundary--; }
            boundaries[t] = boundary;
        }
        return new Outline(lines, docString, titles, boundaries);
    }

    // The "# language:" directive in the comments that open a feature file, or "" when there is none.
    private static String dialect(String[] lines) {
        for (String line : lines) {
            if (line.strip().matches("#\\s*language:\\s*(ru|en)")) { return line.substring(line.indexOf(':') + 1).strip(); }
            if (!line.isBlank() && !line.stripLeading().startsWith("#")) { break; }
        }
        return "";
    }

    /**
     * What a test hit shows: the feature header, the enclosing rule header, then the scenario lines
     * {@code startLine..endLine} (1-based) with their steps. Null when the range is outside the file.
     */
    static String scenarioPreview(String content, int startLine, int endLine) {
        var outline = outline(content);
        String[] lines = outline.lines();
        int from = startLine - 1, to = Math.min(lines.length, endLine);
        if (from < 0 || from >= to) { return null; }
        String featureHeader = "", ruleHeader = "";
        for (int t = 0; t < outline.titles().size() && outline.titles().get(t).line() < from; t++) {
            int end = Math.min(from, t + 1 < outline.titles().size() ? outline.boundaries()[t + 1] : lines.length);
            var title = outline.titles().get(t);
            switch (title.kind()) {
                case FEATURE -> { featureHeader = block(lines, outline.boundaries()[t], descriptionEnd(lines, title.line(), end)); ruleHeader = ""; }
                case RULE -> ruleHeader = block(lines, outline.boundaries()[t], descriptionEnd(lines, title.line(), end));
                default -> { /* a background or scenario title adds no header */ }
            }
        }
        var parts = new ArrayList<String>();
        for (String part : List.of(featureHeader, ruleHeader, block(lines, from, to))) { if (!part.isEmpty()) { parts.add(part); } }
        return String.join("\n\n", parts);
    }
    // Vanessa Automation's variables section and its import directive (import "file.feature").
    private static final Pattern VARIABLES = Pattern.compile("^\\s*(?:Variables|\\u041f\\u0435\\u0440\\u0435\\u043c\\u0435\\u043d\\u043d\\u044b\\u0435)\\s*:\\s*$");
    private static final Pattern IMPORT = Pattern.compile("^\\s*import\\s+\"[^\"]*\"\\s*$");
    // A header's description ends at the variables section, an import, a doc string, a table or a step.
    private static int descriptionEnd(String[] lines, int title, int end) {
        for (int i = title + 1; i < end; i++) {
            if (VARIABLES.matcher(lines[i]).matches() || IMPORT.matcher(lines[i]).matches() || docStringDelimiter(lines[i]) != null
                || lines[i].strip().startsWith("|") || isStep(lines[i])) { return i; }
        }
        return end;
    }
    private static String block(String[] lines, int from, int to) {
        while (from < to && lines[from].isBlank()) { from++; }
        while (to > from && lines[to - 1].isBlank()) { to--; }
        return String.join("\n", java.util.Arrays.copyOfRange(lines, from, to));
    }

    private static final String AND_ALSO = "\u041a \u0442\u043e\u043c\u0443 \u0436\u0435";
    /** Highlighting of Gherkin text: title and step keywords, tags and comments. */
    static List<BslHighlighter.Token> gherkinTokens(String text) {
        var tokens = new ArrayList<BslHighlighter.Token>();
        int offset = 0;
        String delimiter = null;
        for (String line : text.split("\n", -1)) {
            String strip = line.strip();
            int lead = line.indexOf(strip.isEmpty() ? line : strip);
            String open = docStringDelimiter(line);
            if (delimiter != null) {
                if (delimiter.equals(open)) { delimiter = null; }
            } else if (open != null) {
                delimiter = open;
            } else if (strip.startsWith("#")) {
                tokens.add(new BslHighlighter.Token(offset + lead, strip.length(), BslHighlighter.Kind.COMMENT));
            } else if (strip.startsWith("@")) {
                tokens.add(new BslHighlighter.Token(offset + lead, strip.length(), BslHighlighter.Kind.PREPROCESSOR));
            } else if (ANY_TITLE.matcher(line).matches()) {
                tokens.add(new BslHighlighter.Token(offset + lead, line.indexOf(':') + 1 - lead, BslHighlighter.Kind.KEYWORD));
            } else if (isStep(line)) {
                tokens.add(new BslHighlighter.Token(offset + lead, stepKeywordLength(strip), BslHighlighter.Kind.KEYWORD));
            } else if (strip.startsWith("|")) {
                for (int i = line.indexOf('|'); i >= 0; i = line.indexOf('|', i + 1)) {
                    tokens.add(new BslHighlighter.Token(offset + i, 1, BslHighlighter.Kind.OPERATOR));
                }
            }
            offset += line.length() + 1;
        }
        return tokens;
    }

    /** The length of a step's keyword: the "and also" phrase, the text through a colon before the first space, or the first word. */
    private static int stepKeywordLength(String strip) {
        if (strip.startsWith(AND_ALSO)) { return AND_ALSO.length(); }
        int space = strip.indexOf(' ');
        int colon = strip.indexOf(':');
        if (colon >= 0 && (space < 0 || colon < space)) { return colon + 1; }
        return space < 0 ? strip.length() : space;
    }

    /**
     * One document per scenario: the feature and rule headers, the scenario title, tags, description
     * and comments. Steps, tables and doc strings are not indexed; a hit's line range covers the whole
     * scenario for the reader. Scenarios tagged {@value #EXPORT_SCENARIOS} are skipped.
     */
    static List<TextDocument> gherkin(String project, String folder, String relative, String content) {
        var result = new ArrayList<TextDocument>();
        var outline = outline(content);
        String[] lines = outline.lines();
        boolean[] docString = outline.docString();
        var titles = outline.titles();
        int[] boundaries = outline.boundaries();
        String feature = "";
        String featureHeader = "", ruleHeader = "";
        List<String> featureTags = List.of(), ruleTags = List.of();
        int ordinal = 0;
        boolean inRule = false;
        for (int t = 0; t < titles.size(); t++) {
            var title = titles.get(t);
            int end = t + 1 < titles.size() ? boundaries[t + 1] : lines.length;
            var own = tags(lines, boundaries[t], title.line());
            String text = headerText(lines, docString, boundaries[t], title.line(), end);
            switch (title.kind()) {
                case FEATURE -> {
                    feature = title.name(); featureTags = own; ruleTags = List.of(); ruleHeader = ""; inRule = false;
                    featureHeader = join(lines[title.line()].strip(), text);
                }
                case RULE -> { ruleTags = own; ruleHeader = join(lines[title.line()].strip(), text); inRule = true; }
                case BACKGROUND -> {
                    // Its steps are not indexed; comments above it still describe the feature or rule.
                    String above = headerText(lines, docString, boundaries[t], title.line(), title.line() + 1);
                    if (!above.isEmpty()) {
                        if (inRule) { ruleHeader = join(ruleHeader, above); } else { featureHeader = join(featureHeader, above); }
                    }
                }
                case SCENARIO -> {
                    int ordinalOfScenario = ordinal++;
                    var all = new java.util.LinkedHashSet<String>(featureTags);
                    all.addAll(ruleTags); all.addAll(own);
                    if (all.stream().anyMatch(EXPORT_SCENARIOS::equalsIgnoreCase)) { continue; }
                    int first = boundaries[t], last = end - 1;
                    while (first < title.line() && lines[first].isBlank()) { first++; }
                    while (last > title.line() && lines[last].isBlank()) { last--; }
                    String body = join(lines[title.line()].strip(), text);
                    if (body.length() > SCENARIO_TEXT_LIMIT) {
                        int cut = body.lastIndexOf('\n', SCENARIO_TEXT_LIMIT);
                        body = body.substring(0, cut > 0 ? cut : SCENARIO_TEXT_LIMIT);
                    }
                    result.add(new TextDocument(Source.tests, project, folder, relative, List.of(), feature, title.name(),
                        List.copyOf(all), ordinalOfScenario, 0, first + 1, last + 1, body,
                        cap(featureHeader + "\n" + ruleHeader, 64), language(body)));
                }
            }
        }
        return result;
    }

    private static String join(String first, String rest) { return rest.isEmpty() ? first : first + "\n" + rest; }

    /** Comments above a title, then the description and comments below it; steps end the description. */
    private static String headerText(String[] lines, boolean[] docString, int boundary, int title, int end) {
        var kept = new ArrayList<String>();
        for (int i = boundary; i < title; i++) {
            if (comment(lines[i])) { kept.add(lines[i].strip()); }
        }
        boolean steps = false;
        for (int i = title + 1; i < end; i++) {
            String line = lines[i].strip();
            if (docString[i] || line.isEmpty() || line.startsWith("@") || line.startsWith("|")) { continue; }
            if (line.startsWith("#")) {
                if (comment(line)) { kept.add(line); }
            } else if (isStep(line)) {
                steps = true;
            } else if (!steps) {
                kept.add(line);
            }
        }
        return String.join("\n", kept);
    }

    /** A human comment: not the dialect line and not a commented-out step, table row, tag or title. */
    private static boolean comment(String line) {
        String strip = line.strip();
        if (!strip.startsWith("#")) { return false; }
        String body = strip.substring(1).strip();
        return !body.isEmpty() && !body.matches("language:.*") && !body.startsWith("|") && !body.startsWith("@")
            && !isStep(body) && !ANY_TITLE.matcher(body).matches();
    }

    static String scenarioBody(String text, int part) {
        if (part != 0) { return text; }
        String[] lines = text.split("\\R", -1);
        var title = title(SCENARIO, "");
        for (int i = 0; i < lines.length; i++) {
            if (title.matcher(lines[i]).matches()) {
                return String.join("\n", java.util.Arrays.copyOfRange(lines, i + 1, lines.length)).strip();
            }
        }
        return text;
    }
    private static String docStringDelimiter(String line) {
        String trimmed = line.stripLeading();
        if (trimmed.startsWith("\"\"\"")) { return "\"\"\""; }
        if (trimmed.startsWith("```")) { return "```"; }
        return null;
    }
    private static List<String> tags(String[] lines, int from, int to) {
        var tags = new ArrayList<String>();
        for (int i = from; i < to; i++) {
            if (lines[i].stripLeading().startsWith("@")) {
                for (String token : lines[i].strip().split("\\s+")) { if (token.startsWith("@")) { tags.add(token); } }
            }
        }
        return tags;
    }

    /** An ATX heading of level 1 to 3: its level and its title without the closing hashes. */
    record AtxHeading(int depth, String title) { }

    /**
     * Reads {@code line} as an ATX heading of level 1 to 3, or returns null. It reads the line by hand,
     * in one pass, because a regex with a lazy title and trailing blanks takes quadratic time on a long line.
     * The line never holds a line break: the callers split on them.
     */
    static AtxHeading atxHeading(String line) {
        int n = line.length();
        int i = 0;
        while (i < 3 && i < n && line.charAt(i) == ' ') { i++; }
        int hashes = i;
        while (i < n && line.charAt(i) == '#') { i++; }
        int depth = i - hashes;
        if (depth < 1 || depth > 3) { return null; }
        int blanks = i;
        while (i < n && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) { i++; }
        if (i == blanks || (i == n && i - blanks < 2)) { return null; }
        int end = n;
        while (end > i && isRegexSpace(line.charAt(end - 1))) { end--; }
        if (end == i) { return new AtxHeading(depth, ""); }
        int closing = end;
        while (closing > i && line.charAt(closing - 1) == '#') { closing--; }
        if (closing < end && closing > i && isRegexSpace(line.charAt(closing - 1))) { end = closing; }
        return new AtxHeading(depth, line.substring(i, end).strip());
    }

    /** The characters of the regex class {@code \s}. */
    private static boolean isRegexSpace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\f' || c == '\r';
    }
}
