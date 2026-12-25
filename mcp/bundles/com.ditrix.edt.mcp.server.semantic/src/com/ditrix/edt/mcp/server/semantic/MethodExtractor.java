// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.eclipse.core.runtime.Platform;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.bsl.model.RegionPreprocessor;
import com._1c.g5.v8.dt.bsl.documentation.comment.BslCommentUtils;
import com._1c.g5.v8.dt.bsl.documentation.comment.BslDocumentationComment.Section;
import com.ditrix.edt.mcp.server.semantic.api.SemanticHost;
import com.ditrix.edt.mcp.server.semantic.api.SemanticHost.SourceMethod;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.ModuleKind;

final class MethodExtractor
{
    private record Region(String name, int start, int end) { }
    private record Declaration(int start, int end, String signature, String contentHash) { }

    /**
     * The versions of the bundles that turn a saved module into documents: this one, the host's, and EDT's BSL parser
     * and comment parser. Stored documents equal a fresh extraction only while these stay the same.
     */
    static String identity(SemanticHost host)
    {
        return String.join(";", version(FrameworkUtil.getBundle(MethodExtractor.class)), version(FrameworkUtil.getBundle(host.getClass())),
            version(Platform.getBundle("com._1c.g5.v8.dt.bsl")), version(FrameworkUtil.getBundle(BslCommentUtils.class)));
    }

    private static String version(Bundle bundle)
    {
        return bundle == null ? "" : bundle.getSymbolicName() + "_" + bundle.getVersion();
    }

    static String sourceHash(Module module)
    {
        INode root = NodeModelUtils.findActualNodeFor(module);
        if (root == null) { throw new IllegalArgumentException("Module has no saved source node"); }
        String source = root.getRootNode().getText();
        if (source.startsWith("\uFEFF")) { source = source.substring(1); }
        return hash(source);
    }

    /** Saved-text declarations for a module EDT parsed with syntax errors; null for a clean parse. */
    @FunctionalInterface
    interface SourceText
    {
        List<SourceMethod> methods(Module module, List<String> lines);
    }

    static final SourceText MODEL_ONLY = (module, lines) -> null;

    /** One method to index: its model node when EDT holds a usable one, its declaration either way. */
    private record Candidate(String name, Method method, Declaration declaration, boolean export) { }

    static List<MethodDocument> extract(String project, String path, String language, boolean oldFormat, Module module)
    {
        return extract(project, path, language, oldFormat, module, MODEL_ONLY, reason -> {});
    }

    static List<MethodDocument> extract(String project, String path, String language, boolean oldFormat, Module module,
        java.util.function.Consumer<String> skipped)
    {
        return extract(project, path, language, oldFormat, module, MODEL_ONLY, skipped);
    }

    static List<MethodDocument> extract(String project, String path, String language, boolean oldFormat, Module module,
        SourceText sourceText, java.util.function.Consumer<String> skipped)
    {
        INode root = NodeModelUtils.findActualNodeFor(module);
        if (root == null) { throw new IllegalArgumentException("Module has no source node: " + path); }
        String source = root.getRootNode().getText();
        List<String> lines = Arrays.asList(source.split("\\r\\n|\\r|\\n", -1));
        var kind = kind(path);
        var regions = regions(module, lines);
        List<SourceMethod> saved = sourceText.methods(module, lines);
        var candidates = saved == null ? modelCandidates(module.allMethods(), source, skipped)
            : savedCandidates(module, saved, source, skipped);
        candidates.sort(Comparator.comparingInt(c -> c.declaration().start()));
        var counts = new HashMap<String, Integer>();
        var ordinals = new HashMap<String, Integer>();
        for (Candidate candidate : candidates) { counts.merge(lower(candidate.name()), 1, Integer::sum); }
        var results = new ArrayList<MethodDocument>();
        for (Candidate candidate : candidates)
        {
            String name = candidate.name();
            Method method = candidate.method();
            Declaration declaration = candidate.declaration();
            int ordinal = ordinals.merge(lower(name), 1, Integer::sum) - 1;
            List<String> chain = chain(regions, declaration);
            var comments = comments(lines, commentAnchor(method, declaration.start));
            var doc = method != null ? BslCommentUtils.parseTemplateComment(comments, method, oldFormat)
                : BslCommentUtils.parseTemplateComment(comments, oldFormat);
            // The parser supplies section boundaries; preserve the original comment text, including type declarations.
            var sections = sortedSections(doc.getParametersSection(), doc.getReturnSection(),
                doc.getExampleSection(), doc.getCallOptionsSection());
            String description = slice(comments, 0, sections.isEmpty() ? comments.size() : sections.get(0).getLineNumber());
            String parameters = sectionText(comments, sections, doc.getParametersSection());
            String returns = sectionText(comments, sections, doc.getReturnSection());
            boolean deprecated = doc.isDeprecated() || deprecatedRegion(chain);
            results.add(new MethodDocument(project, path, name, ordinal, counts.get(lower(name)) > 1,
                prefix(path, kind, language) + "." + name, IdentifierSplitter.words(name), declaration.signature,
                description, parameters, returns, kind, candidate.export(), deprecated, chain,
                declaration.start, declaration.end,
                declaration.contentHash, language));
        }
        return results;
    }

    /** The names of the regions that enclose the declaration, outermost first. */
    private static List<String> chain(List<Region> regions, Declaration declaration)
    {
        return regions.stream().filter(r -> r.start < declaration.start && r.end >= declaration.end)
            .map(Region::name).toList();
    }

    /** The line the method's comment ends above: its first pragma's line, or the declaration's start. */
    private static int commentAnchor(Method method, int start)
    {
        int commentAnchor = start;
        if (method != null) {
            for (var pragma : method.getPragmas()) {
                INode pragmaNode = NodeModelUtils.findActualNodeFor(pragma);
                if (pragmaNode != null) { commentAnchor = Math.min(commentAnchor, pragmaNode.getStartLine()); }
            }
        }
        return commentAnchor;
    }

    /** The present sections in line order. */
    private static List<Section> sortedSections(Section... all)
    {
        var sections = new ArrayList<Section>();
        for (Section section : all) {
            if (section != null) { sections.add(section); }
        }
        sections.sort(Comparator.comparingInt(Section::getLineNumber));
        return sections;
    }

    private static boolean deprecatedRegion(List<String> chain)
    {
        return chain.stream().anyMatch(r ->
            r.equalsIgnoreCase("Deprecated") || r.equalsIgnoreCase("УстаревшиеПроцедурыИФункции"));
    }

    /** The model's methods: the whole module after a clean parse, the ones the saved text does not see otherwise. */
    private static List<Candidate> modelCandidates(List<Method> methods, String source,
        java.util.function.Consumer<String> skipped)
    {
        var candidates = new ArrayList<Candidate>();
        for (Method method : methods)
        {
            if (method.getName() == null || method.getName().isBlank() || NodeModelUtils.findActualNodeFor(method) == null) {
                skipped.accept("Incomplete method declaration");
                continue;
            }
            try { candidates.add(new Candidate(method.getName(), method, declaration(method, source), method.isExport())); }
            catch (IllegalArgumentException e) { skipped.accept(e.getMessage()); }
        }
        return candidates;
    }

    /**
     * The saved text's methods, for a module EDT parsed with syntax errors: the model's declaration while it reaches
     * the text's terminator, the text's otherwise; model methods the text scan does not see stay as they are.
     */
    private static List<Candidate> savedCandidates(Module module, List<SourceMethod> saved, String source,
        java.util.function.Consumer<String> skipped)
    {
        var candidates = new ArrayList<Candidate>();
        var covered = new java.util.HashSet<Method>();
        for (SourceMethod method : saved)
        {
            if (method.model() != null) { covered.add(method.model()); }
            if (!method.complete()) {
                skipped.accept("Incomplete method declaration: " + method.name() + " (no "
                    + (method.function() ? "EndFunction" : "EndProcedure") + " in the saved source)");
                continue;
            }
            Declaration declaration = modelDeclaration(method, source);
            if (declaration != null && declaration.end == method.endLine()) {
                candidates.add(new Candidate(method.name(), method.model(), declaration, method.model().isExport()));
            } else if (method.signature() == null) {
                skipped.accept("Incomplete method declaration: " + method.name() + " (unclosed parameter list)");
            } else {
                candidates.add(new Candidate(method.name(), method.model(), textDeclaration(method, source), method.export()));
            }
        }
        var uncovered = new ArrayList<Method>(module.allMethods());
        uncovered.removeAll(covered);
        candidates.addAll(modelCandidates(uncovered, source, skipped));
        return candidates;
    }

    /** The model's declaration of a saved-text method; null without a usable model node. */
    private static Declaration modelDeclaration(SourceMethod method, String source)
    {
        if (method.model() == null || NodeModelUtils.findActualNodeFor(method.model()) == null) { return null; }
        try { return declaration(method.model(), source); }
        catch (IllegalArgumentException e) { return null; }
    }

    /** The declaration as the saved text gives it: the declaration line through the terminator line. */
    private static Declaration textDeclaration(SourceMethod method, String source)
    {
        int from = lineOffset(source, method.declarationLine());
        int to = lineOffset(source, method.endLine() + 1);
        while (to > from && (source.charAt(to - 1) == '\r' || source.charAt(to - 1) == '\n')) { to--; }
        return new Declaration(method.declarationLine(), method.endLine(), method.signature(),
            hash(source.substring(from, to)));
    }

    // The offset where a 1-based line starts, splitting as extract does; the source length past the last line.
    private static int lineOffset(String source, int line)
    {
        int offset = 0;
        for (int current = 1; current < line && offset < source.length(); current++)
        {
            while (offset < source.length() && source.charAt(offset) != '\r' && source.charAt(offset) != '\n') { offset++; }
            if (offset < source.length() && source.charAt(offset) == '\r' && offset + 1 < source.length()
                && source.charAt(offset + 1) == '\n') { offset++; }
            offset++;
        }
        return Math.min(offset, source.length());
    }

    private static Declaration declaration(Method method, String source)
    {
        INode node = NodeModelUtils.findActualNodeFor(method);
        var scan = new DeclarationScan();
        for (var leaf : node.getLeafNodes())
        {
            if (!leaf.isHidden()) { scan.accept(leaf); }
        }
        int start = scan.start;
        int signatureEnd = scan.signatureEnd;
        int line = scan.line;
        int end = scan.end;
        int endOffset = scan.endOffset;
        if (line < 1 || signatureEnd < start || end < line) {
            throw new IllegalArgumentException("Incomplete method declaration: " + method.getName());
        }
        int lineStart = start;
        while (lineStart > 0 && source.charAt(lineStart - 1) != '\r' && source.charAt(lineStart - 1) != '\n') {
            lineStart--;
        }
        while (endOffset < source.length() && source.charAt(endOffset) != '\r' && source.charAt(endOffset) != '\n') {
            endOffset++;
        }
        return new Declaration(line, end, signature(node, start, signatureEnd),
            hash(source.substring(lineStart, endOffset)));
    }

    /** The declaration's tokens from start to signatureEnd, hidden ones left out, spaced as in the source. */
    private static String signature(INode node, int start, int signatureEnd)
    {
        StringBuilder signature = new StringBuilder();
        int previous = start;
        for (var leaf : node.getLeafNodes()) {
            if (leaf.getOffset() < start || leaf.getEndOffset() > signatureEnd || leaf.isHidden()) { continue; }
            if (leaf.getOffset() > previous && signature.length() > 0) { signature.append(' '); }
            signature.append(leaf.getText());
            previous = leaf.getEndOffset();
        }
        return signature.toString();
    }

    /** The bounds of a method declaration, read from its visible leaf tokens in order. */
    private static final class DeclarationScan
    {
        private int start = -1;
        private int signatureEnd = -1;
        private int depth;
        private int line = -1;
        private int end = -1;
        private int endOffset = -1;
        private boolean started;
        private boolean closed;
        private boolean checkedExport;

        void accept(INode leaf)
        {
            String token = lower(leaf.getText());
            if (!started) { opening(leaf, token); }
            // Tokens before the function or procedure keyword are not part of the declaration.
            if (started) { body(leaf, token); }
        }

        private void opening(INode leaf, String token)
        {
            if (token.equals("async") || token.equals("асинх")) {
                start = leaf.getOffset(); line = leaf.getStartLine();
            }
            if (List.of("function", "procedure", "функция", "процедура").contains(token))
            {
                if (start < 0) { start = leaf.getOffset(); line = leaf.getStartLine(); }
                started = true;
            }
        }

        private void body(INode leaf, String token)
        {
            if (!closed)
            {
                if (token.equals("(")) { depth++; }
                else if (token.equals(")") && --depth == 0) {
                    signatureEnd = leaf.getEndOffset(); closed = true;
                }
            }
            else if (!checkedExport) {
                checkedExport = true;
                if (token.equals("export") || token.equals("экспорт")) {
                    signatureEnd = leaf.getEndOffset();
                }
            }
            if (List.of("endfunction", "endprocedure", "конецфункции", "конецпроцедуры").contains(token)) {
                end = leaf.getEndLine(); endOffset = leaf.getEndOffset();
            }
        }
    }

    private static List<String> comments(List<String> lines, int start)
    {
        var result = new ArrayList<String>();
        int i = Math.min(start - 2, lines.size() - 1);
        while (i >= 0 && lines.get(i).stripLeading().startsWith("&")) { i--; }
        while (i >= 0 && lines.get(i).stripLeading().startsWith("//")) {
            result.add(0, lines.get(i--).stripLeading());
        }
        return result;
    }

    private static String slice(List<String> lines, int from, int to)
    {
        return String.join("\n", lines.subList(Math.max(0, Math.min(from, lines.size())),
            Math.max(0, Math.min(to, lines.size()))).stream()
            .map(s -> s.startsWith("//") ? s.substring(2).strip() : s.strip())
            .filter(s -> !s.chars().allMatch(c -> Character.isWhitespace(c) || "/-=*".indexOf(c) >= 0))
            .toList()).strip();
    }

    private static String sectionText(List<String> comments, List<Section> sections, Section section)
    {
        if (section == null) { return ""; }
        int index = sections.indexOf(section);
        int end = index + 1 < sections.size() ? sections.get(index + 1).getLineNumber() : comments.size();
        return slice(comments, Math.min(section.getLineNumber() + 1, end), end);
    }

    private static List<Region> regions(Module module, List<String> lines)
    {
        var result = new ArrayList<Region>();
        for (var iter = module.eAllContents(); iter.hasNext();)
        {
            if (!(iter.next() instanceof RegionPreprocessor region)) { continue; }
            INode node = NodeModelUtils.findActualNodeFor(region);
            if (node != null && region.getName() != null)
            {
                int start = node.getStartLine();
                int end = regionEnd(lines, start);
                if (end > 0) { result.add(new Region(region.getName(), start, end)); }
            }
        }
        result.sort(Comparator.comparingInt(Region::start));
        return result;
    }

    // The line of the end marker that closes a region opened on the start line; -1 when none does.
    private static int regionEnd(List<String> lines, int start)
    {
        int depth = 0;
        for (int i = start - 1; i < lines.size(); i++)
        {
            String marker = lower(lines.get(i).stripLeading());
            if (!marker.startsWith("#")) { continue; }
            marker = marker.substring(1).stripLeading();
            if (markerKeyword(marker).equals("region") || markerKeyword(marker).equals("область")) { depth++; }
            else if ((markerKeyword(marker).equals("endregion") || markerKeyword(marker).equals("конецобласти")) && --depth == 0) {
                return i + 1;
            }
        }
        return -1;
    }

    private static String markerKeyword(String text)
    {
        int end = 0;
        while (end < text.length() && !Character.isWhitespace(text.charAt(end))) { end++; }
        return text.substring(0, end);
    }

    static ModuleKind kind(String path)
    {
        if (path.startsWith("CommonModules/")) { return ModuleKind.common; }
        if (path.startsWith("CommonForms/") || path.contains("/Forms/")) { return ModuleKind.form; }
        if (path.endsWith("/ManagerModule.bsl")) { return ModuleKind.manager; }
        if (List.of("ObjectModule.bsl", "RecordSetModule.bsl", "ValueManagerModule.bsl")
            .contains(path.substring(path.lastIndexOf('/') + 1))) { return ModuleKind.object; }
        return ModuleKind.other;
    }

    private static final Map<String, String> MANAGER_RU = Map.ofEntries(
        Map.entry("Catalogs", "Справочники"), Map.entry("Documents", "Документы"),
        Map.entry("DocumentJournals", "ЖурналыДокументов"), Map.entry("Enums", "Перечисления"),
        Map.entry("Reports", "Отчеты"), Map.entry("DataProcessors", "Обработки"),
        Map.entry("ChartsOfCharacteristicTypes", "ПланыВидовХарактеристик"),
        Map.entry("ChartsOfAccounts", "ПланыСчетов"), Map.entry("ChartsOfCalculationTypes", "ПланыВидовРасчета"),
        Map.entry("InformationRegisters", "РегистрыСведений"), Map.entry("AccumulationRegisters", "РегистрыНакопления"),
        Map.entry("AccountingRegisters", "РегистрыБухгалтерии"), Map.entry("CalculationRegisters", "РегистрыРасчета"),
        Map.entry("BusinessProcesses", "БизнесПроцессы"), Map.entry("Tasks", "Задачи"),
        Map.entry("ExchangePlans", "ПланыОбмена"), Map.entry("Constants", "Константы"),
        Map.entry("FilterCriteria", "КритерииОтбора"), Map.entry("SettingsStorages", "ХранилищаНастроек"));

    private static String prefix(String path, ModuleKind kind, String language)
    {
        String[] parts = path.split("/");
        if (kind == ModuleKind.common) { return parts[1]; }
        if (kind == ModuleKind.manager) {
            return ("Russian".equals(language) ? MANAGER_RU.getOrDefault(parts[0], parts[0]) : parts[0]) + "." + parts[1];
        }
        return path.substring(0, path.length() - 4).replace('/', '.');
    }

    static String lower(String text) { return text.toLowerCase(Locale.ROOT); }
    static String hash(String text)
    {
        return SemanticHash.text(text);
    }
}
