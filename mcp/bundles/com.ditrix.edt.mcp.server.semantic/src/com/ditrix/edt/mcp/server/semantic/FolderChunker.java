// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Source;

/** Provider-independent character budget shared with method embeddings. */
final class FolderChunker {
    static final String VERSION = "5";
    static final int BUDGET = 768;
    private static final Pattern TOKEN = Pattern.compile("[\\p{L}\\p{M}\\p{N}_]{1,24}|[^\\s]");
    private static final Pattern HEADING = Pattern.compile("^ {0,3}(#{1,3})[ \\t]+(.+?)\\s*$");
    private static final Pattern FENCE = Pattern.compile("^ {0,3}(`{3,}|~{3,}).*");
    private static final Pattern THEMATIC_BREAK = Pattern.compile(" {0,3}([-*_])(?:[ \t]*\\1){2,}[ \t]*");
    private static final String FEATURE = "Feature|Business Need|Ability|\\u0424\\u0443\\u043d\\u043a\\u0446\\u0438\\u044f|\\u0424\\u0443\\u043d\\u043a\\u0446\\u0438\\u043e\\u043d\\u0430\\u043b\\u044c\\u043d\\u043e\\u0441\\u0442\\u044c|\\u0424\\u0438\\u0447\\u0430|\\u0424\\u0443\\u043d\\u043a\\u0446\\u0438\\u043e\\u043d\\u0430\\u043b|\\u0421\\u0432\\u043e\\u0439\\u0441\\u0442\\u0432\\u043e";
    private static final String RULE = "Rule|\\u041f\\u0440\\u0430\\u0432\\u0438\\u043b\\u043e";
    private static final String SCENARIO = "Scenario Outline|Scenario Template|Scenario|Example|\\u0421\\u0442\\u0440\\u0443\\u043a\\u0442\\u0443\\u0440\\u0430 \\u0441\\u0446\\u0435\\u043d\\u0430\\u0440\\u0438\\u044f|\\u0428\\u0430\\u0431\\u043b\\u043e\\u043d \\u0441\\u0446\\u0435\\u043d\\u0430\\u0440\\u0438\\u044f|\\u0421\\u0446\\u0435\\u043d\\u0430\\u0440\\u0438\\u0439|\\u041f\\u0440\\u0438\\u043c\\u0435\\u0440";
    private static final Pattern STEP = Pattern.compile("^\\s*(?:(?:Given|When|Then|And|But|\\*|"
        + "\\u0414\\u0430\\u043d\\u043e|\\u041a\\u043e\\u0433\\u0434\\u0430|\\u0422\\u043e\\u0433\\u0434\\u0430|"
        + "\\u0418|\\u041d\\u043e|\\u0414\\u043e\\u043f\\u0443\\u0441\\u0442\\u0438\\u043c|"
        + "\\u041f\\u0443\\u0441\\u0442\\u044c|\\u0415\\u0441\\u043b\\u0438|\\u0422\\u043e|\\u0417\\u0430\\u0442\\u0435\\u043c|\\u0422\\u0430\\u043a\\u0436\\u0435|\\u041a \\u0442\\u043e\\u043c\\u0443 \\u0436\\u0435|\\u0410|\\u0418\\u043d\\u0430\\u0447\\u0435)\\s+|"
        + "(?:Examples|Scenarios|\\u041f\\u0440\\u0438\\u043c\\u0435\\u0440\\u044b|\\u0417\\u043d\\u0430\\u0447\\u0435\\u043d\\u0438\\u044f)\\s*:).*");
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
        return ru == 0 && en == 0 || other > Math.max(ru, en) ? "other" : ru >= en ? "ru" : "en";
    }
    private static List<Block> paragraphs(String[] lines, int from, int to, boolean steps) {
        var out = new ArrayList<Block>();
        int start = from;
        String fence = null;
        for (int i = from; i < to; i++) {
            if (steps) {
                String delimiter = docStringDelimiter(lines[i]);
                if (fence != null) {
                    if (fence.equals(delimiter)) { fence = null; }
                    continue;
                }
                if (delimiter != null) { fence = delimiter; continue; }
            }
            if (!steps) {
                var marker = FENCE.matcher(lines[i]);
                if (marker.matches()) {
                    String value = marker.group(1);
                    if (fence == null) { fence = value; }
                    else if (value.charAt(0) == fence.charAt(0) && value.length() >= fence.length()
                        && lines[i].strip().equals(value)) { fence = null; }
                    continue;
                }
                if (fence != null) { continue; }
            }
            if (steps ? i > start && STEP.matcher(lines[i]).matches()
                : lines[i].isBlank() && (i + 1 == to || !lines[i + 1].isBlank())) {
                addBlock(out, lines, start, steps ? i : i + 1);
                start = steps ? i : i + 1;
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
        for (int i = 0; i < blocks.size();) {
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
        String[] lines = content.split("\\R", -1);
        int start = 0;
        if (lines.length > 0 && lines[0].equals("---")) {
            boolean key = false;
            boolean leadingComment = false;
            for (int i = 1; i < lines.length && i < 100; i++) {
                if (lines[i].equals("---") || lines[i].equals("...")) { if (key) { start = i + 1; } break; }
                if (lines[i].isBlank()) { continue; }
                if (lines[i].stripLeading().startsWith("#")) {
                    if (!key) { leadingComment = true; }
                    continue;
                }
                if (key && (lines[i].startsWith(" ") || lines[i].startsWith("\t")
                    || lines[i].matches("-[ \t]+.*"))) { continue; }
                if (!lines[i].matches("[\\p{L}\\p{N}_.-]+:(?:[ \t]+.*)?")) { break; }
                // A leading YAML comment is indistinguishable from an ATX heading.
                // Require a nonempty first key value in that case rather than
                // treating a heading followed by "Requirements:" and a list as YAML.
                if (!key && leadingComment && lines[i].substring(lines[i].indexOf(':') + 1).isBlank()) { break; }
                key = true;
            }
        }
        var chain = new ArrayList<String>();
        chain.add(relative.substring(relative.lastIndexOf('/') + 1));
        var depths = new ArrayList<Integer>();
        depths.add(0);
        String fence = null;
        int section = start;
        boolean listParagraph = false;
        for (int i = start; i < lines.length; i++) {
            var f = FENCE.matcher(lines[i]);
            if (f.matches()) {
                listParagraph = false;
                String marker = f.group(1);
                if (fence == null) { fence = marker; }
                else if (marker.charAt(0) == fence.charAt(0) && marker.length() >= fence.length()
                    && lines[i].strip().equals(marker)) { fence = null; }
                continue;
            }
            var heading = HEADING.matcher(lines[i]);
            boolean atx = heading.matches();
            boolean thematic = THEMATIC_BREAK.matcher(lines[i]).matches();
            // A list item's paragraph may have lazy, even unindented continuation
            // lines. A thematic break after it is not a setext underline.
            if (fence == null) {
                if (lines[i].isBlank() || atx || thematic || lines[i].strip().matches("[-=]+")) { listParagraph = false; }
                else if (lines[i].matches(" {0,3}(?:[-+*]|[0-9]{1,9}[.)])[ \t]+.*")) { listParagraph = true; }
            }
            boolean setext = !atx && !thematic && !listParagraph && !lines[i].isBlank() && !lines[i].startsWith("    ") && !lines[i].startsWith("\t") && !lines[i].stripLeading().startsWith("#")
                && !lines[i].strip().matches("[-=]+") && i + 1 < lines.length
                && lines[i + 1].matches(" {0,3}(=+|-+)[ \t]*");
            if (fence == null && (atx || setext)) {
                markdownSection(result, ordinals, project, folder, relative, chain, lines, section, i);
                int depth = atx ? heading.group(1).length() : lines[i + 1].strip().startsWith("=") ? 1 : 2;
                while (depths.get(depths.size() - 1) >= depth) { chain.remove(chain.size() - 1); depths.remove(depths.size() - 1); }
                depths.add(depth);
                chain.add(atx ? heading.group(2).replaceFirst("\\s+#+\\s*$", "").strip() : lines[i].strip());
                section = i;
                listParagraph = false;
                if (setext) { i++; }
            }
        }
        markdownSection(result, ordinals, project, folder, relative, chain, lines, section, lines.length);
        return result;
    }
    private static void markdownSection(List<TextDocument> result, java.util.Map<List<String>, Integer> ordinals, String project, String folder, String relative,
        List<String> chain, String[] lines, int start, int end) {
        var key = List.copyOf(chain);
        int part = ordinals.getOrDefault(key, 0);
        for (var b : chunks(paragraphs(lines, start, end, false), true, TextDocument.bodyBudget(relative + "\n" + String.join(" > ", chain) + "\n", ""))) {
            result.add(new TextDocument(Source.documentation, project, folder, relative, chain, "", "", List.of(),
                0, part++, b.start(), b.end(), b.text(), "", language(b.text())));
        }
        ordinals.put(key, part);
    }

    static List<TextDocument> gherkin(String project, String folder, String relative, String content) {
        var result = new ArrayList<TextDocument>();
        String[] lines = content.split("\\R", -1);
        String dialect = "";
        for (String line : lines) {
            if (line.strip().matches("#\\s*language:\\s*(ru|en)")) { dialect = line.substring(line.indexOf(':') + 1).strip(); break; }
            if (!line.isBlank() && !line.stripLeading().startsWith("#")) { break; }
        }
        var featurePattern = title(FEATURE, dialect);
        var rulePattern = title(RULE, dialect);
        var scenarioPattern = title(SCENARIO, dialect);
        String feature = "", scenario = "";
        var ruleHeader = new StringBuilder();
        StringBuilder header = new StringBuilder();
        List<String> featureTags = List.of(), ruleTags = List.of(), tags = List.of();
        int start = -1, ordinal = 0;
        boolean rule = false;
        String docString = null;
        for (int i = 0; i < lines.length; i++) {
            String delimiter = docStringDelimiter(lines[i]);
            if (docString != null) {
                if (docString.equals(delimiter)) { docString = null; }
                if (start < 0) { (rule ? ruleHeader : header).append(lines[i]).append('\n'); }
                continue;
            }
            if (delimiter != null) {
                docString = delimiter;
                if (start < 0) { (rule ? ruleHeader : header).append(lines[i]).append('\n'); }
                continue;
            }
            var f = featurePattern.matcher(lines[i]);
            var r = rulePattern.matcher(lines[i]);
            var s = scenarioPattern.matcher(lines[i]);
            if (f.matches() || r.matches() || s.matches()) {
                int boundary = i;
                while (boundary > 0 && (lines[boundary-1].stripLeading().startsWith("@")
                    || lines[boundary-1].stripLeading().startsWith("#") || lines[boundary-1].isBlank())) { boundary--; }
                if (start < 0) {
                    // Tags and comments immediately above the new boundary are not header text.
                    var currentHeader = rule ? ruleHeader : header;
                    for (int j = i - 1; j >= boundary; j--) {
                        int length = lines[j].length() + 1;
                        if (currentHeader.length() >= length) { currentHeader.setLength(currentHeader.length() - length); }
                    }
                }
                if (start >= 0) {
                    scenarioParts(result, project, folder, relative, feature, scenario, tags,
                        cap(header + "\n" + ruleHeader, 64), ordinal++, lines, start, boundary);
                }
                start = -1;
                var own = tags(lines, boundary, i);
                if (f.matches()) {
                    feature = f.group(1); featureTags = own; rule = false; ruleHeader.setLength(0); ruleTags = List.of();
                    header.setLength(0); header.append(lines[i]).append('\n');
                } else if (r.matches()) {
                    rule = true; ruleHeader.setLength(0); ruleHeader.append(lines[i]).append('\n'); ruleTags = own;
                } else {
                    start = boundary; scenario = s.group(1);
                    var all = new java.util.LinkedHashSet<String>(featureTags);
                    all.addAll(ruleTags); all.addAll(own); tags = List.copyOf(all);
                }
            } else if (start < 0) {
                (rule ? ruleHeader : header).append(lines[i]).append('\n');
            }
        }
        if (start >= 0) {
            scenarioParts(result, project, folder, relative, feature, scenario, tags,
                cap(header + "\n" + ruleHeader, 64), ordinal, lines, start, lines.length);
        }
        return result;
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
    private static void scenarioParts(List<TextDocument> result, String project, String folder, String relative,
        String feature, String scenario, List<String> tags, String header, int ordinal, String[] lines, int start, int end) {
        int part = 0;
        for (var b : chunks(paragraphs(lines, start, end, true), false, TextDocument.bodyBudget(relative + "\n" + feature + "\n" + scenario + "\n" + String.join(" ", tags) + "\n", "\n" + header))) {
            result.add(new TextDocument(Source.tests, project, folder, relative, List.of(), feature, scenario, tags,
                ordinal, part++, b.start(), b.end(), b.text(), header, language(b.text())));
        }
    }
}
