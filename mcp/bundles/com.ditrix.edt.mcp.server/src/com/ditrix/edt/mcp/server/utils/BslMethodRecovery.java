/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.BslModuleUtils.BSL_SPACE;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.xtext.nodemodel.ICompositeNode;
import org.eclipse.xtext.nodemodel.INode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.parser.IParseResult;
import org.eclipse.xtext.resource.XtextResource;
import org.eclipse.xtext.resource.XtextSyntaxDiagnostic;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.utils.BslModuleUtils.MethodSpan;

/** Saved-source evidence for method declarations missing from EDT's model. */
public final class BslMethodRecovery
{
    private BslMethodRecovery()
    {
    }

    private static IParseResult parseResult(Resource resource)
    {
        return resource instanceof XtextResource xtext ? xtext.getParseResult() : null;
    }

    /** Checks syntax only. Linking and validation diagnostics do not imply a partial tree. */
    public static boolean isParseUnverified(Resource resource)
    {
        return parseGap(resource) != null;
    }

    public record SyntaxIssue(int line, String message)
    {
    }

    /**
     * Why a module's tree may be partial.
     *
     * @param syntax the first syntax error, or {@code null} when there is no parse result
     */
    public record ParseGap(SyntaxIssue syntax)
    {
    }

    /**
     * Why the tree of a module may be partial, or {@code null} when it is whole. The raw grammar's error flag alone
     * is not a gap: it is also set where EDT accepts the text ({@link #firstSyntaxIssue}), and nothing is lost there.
     */
    public static ParseGap parseGap(Resource resource)
    {
        IParseResult parse = parseResult(resource);
        if (parse == null)
        {
            return new ParseGap(null);
        }
        if (!parse.hasSyntaxErrors())
        {
            return null;
        }
        SyntaxIssue issue = firstSyntaxIssue(resource);
        if (issue == null && ((XtextResource)resource).isValidationDisabled())
        {
            // Such a resource keeps no diagnostics, so their absence accepts nothing.
            INode error = parse.getSyntaxErrors().iterator().next();
            issue = new SyntaxIssue(error.getStartLine(), error.getSyntaxErrorMessage().getMessage());
        }
        return issue == null ? null : new ParseGap(issue);
    }

    /**
     * The first syntax diagnostic EDT keeps on the resource. Not the raw grammar's errors: EDT drops
     * the "expected ';'" before a method end or a preprocessor end (#EndRegion, #EndIf), as the platform does.
     */
    public static SyntaxIssue firstSyntaxIssue(Resource resource)
    {
        if (resource == null)
        {
            return null;
        }
        Resource.Diagnostic first = null;
        for (Resource.Diagnostic error : resource.getErrors())
        {
            if (error instanceof XtextSyntaxDiagnostic && (first == null || error.getLine() < first.getLine()))
            {
                first = error;
            }
        }
        return first == null ? null : new SyntaxIssue(first.getLine(), first.getMessage());
    }

    /** An ampersand annotation read from saved text: its name, unquoted argument, and whether it intercepts. */
    public record Annotation(String name, String value, boolean interception)
    {
    }

    /** {@code &Name} with an optional parenthesised argument, read on masked text. */
    private static final Pattern ANNOTATION = Pattern.compile(
        "&" + BSL_SPACE + "*([\\p{L}_][\\p{L}\\p{N}_]*)(?:" + BSL_SPACE + "*\\(([^)]*)\\))?", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Pattern.UNICODE_CASE);

    /** @param unaddressable {@link BslModuleUtils#unaddressable} of the text: when set, no span's bounds hold */
    public record TextScan(List<String> lines, List<String> masked, List<MethodSpan> spans,
        BslModuleUtils.Unaddressable unaddressable)
    {
        /** Whether the line scanner can delimit every method, so the spans' bounds hold. */
        public boolean addressable()
        {
            return unaddressable == null;
        }

        /** The span declaring {@code name}, or {@code null}: also when the text cannot delimit it ({@link #unbounded}). */
        public MethodSpan find(String name)
        {
            return addressable() ? declaration(name) : null;
        }

        private MethodSpan declaration(String name)
        {
            for (MethodSpan span : spans)
            {
                if (span.name.equalsIgnoreCase(name))
                {
                    return span;
                }
            }
            return null;
        }

        /**
         * Why a method the text declares cannot be read from it, for a name {@link #find} does not return: where it
         * is declared, the layout that hides its bounds, and what to change; {@code null} when the text does not
         * declare it or can delimit it.
         */
        public String unbounded(String name, String modulePath)
        {
            MethodSpan span = addressable() ? null : declaration(name);
            if (span == null)
            {
                return null;
            }
            return "Method '" + span.name + "' in " + modulePath + " is declared in saved source at line " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + (span.declarationLine + 1) + ", but its bounds cannot be read: EDT's model does not provide it, and " //$NON-NLS-1$
                + undelimited() + ", or fix the syntax error that keeps the method out of EDT's model."; //$NON-NLS-1$
        }

        /**
         * The layout that hides every span's bounds and its fix, as a clause; {@code null} when addressable. Quotes
         * no source: the line may hold literals or comments of code the answer does not return.
         */
        public String undelimited()
        {
            if (unaddressable == null)
            {
                return null;
            }
            return "the module has " + unaddressable.what + " at line " + (unaddressable.line + 1) //$NON-NLS-1$ //$NON-NLS-2$
                + ", which a line scan cannot delimit. To read it, " + unaddressable.fix; //$NON-NLS-1$
        }

        public boolean exported(MethodSpan span)
        {
            return BslExports.isExportDeclaration(masked, span.declarationLine, span.endLine);
        }

        public List<String> names()
        {
            return spans.stream().map(span -> span.name).toList();
        }

        public String region(MethodSpan span)
        {
            return BslRegions.findRegionForLine(masked, span.declarationLine + 1);
        }

        public Map<Integer, String> regions(List<MethodSpan> recovered)
        {
            return BslRegions.findMethodRegions(masked, recovered);
        }

        /** The span declaring {@code name} whose preamble or declaration line holds the model's 1-based start. */
        public MethodSpan matching(String name, int modelStartLine)
        {
            for (MethodSpan span : spans)
            {
                if (name != null && span.name.equalsIgnoreCase(name) && modelStartLine >= span.startLine + 1
                    && modelStartLine <= span.declarationLine + 1)
                {
                    return span;
                }
            }
            return null;
        }

        /**
         * The saved-text span to report instead of a model method's, or {@code null} to keep the model's: only
         * when EDT's parse is incomplete and the text closes the method on another line (a syntax error inside
         * the body, such as an extension marker within an expression, ends EDT's method node early), and the
         * text has no layout the line scanner cannot delimit, such as a terminator sharing its line.
         *
         * @param parseIncomplete {@link BslMethodRecovery#isParseUnverified} of the module's resource
         */
        public MethodSpan correctedSpan(boolean parseIncomplete, String name, int modelStartLine, int modelEndLine)
        {
            if (!parseIncomplete || !addressable())
            {
                return null;
            }
            MethodSpan span = matching(name, modelStartLine);
            return span != null && span.complete && span.endLine + 1 != modelEndLine ? span : null;
        }

        /** Saved-text declarations no model method accounts for, by {@link #matching}'s rule. */
        public List<MethodSpan> missing(Map<String, List<Integer>> modelStartsByName)
        {
            Map<String, List<Integer>> starts = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            starts.putAll(modelStartsByName);
            List<MethodSpan> missing = new ArrayList<>();
            for (MethodSpan span : spans)
            {
                List<Integer> lines = starts.getOrDefault(span.name, List.of());
                if (lines.stream().noneMatch(line -> line >= span.startLine + 1 && line <= span.declarationLine + 1))
                {
                    missing.add(span);
                }
            }
            return missing;
        }

        /** The 0-based line EDT's method node would start on: the first annotation, else the declaration. */
        public int firstCodeLine(MethodSpan span)
        {
            for (int line = span.startLine; line < span.declarationLine; line++)
            {
                if (!BslLiteralScanner.trim(masked.get(line)).isEmpty())
                {
                    return line;
                }
            }
            return span.declarationLine;
        }

        /** The ampersand annotations above the declaration, in source order. */
        public List<Annotation> annotations(MethodSpan span)
        {
            List<Annotation> annotations = new ArrayList<>();
            for (int line = span.startLine; line < span.declarationLine; line++)
            {
                Matcher matcher = ANNOTATION.matcher(masked.get(line));
                while (matcher.find())
                {
                    String value = matcher.group(2) == null ? null
                        : BslLiteralScanner.trim(lines.get(line).substring(matcher.start(2), matcher.end(2))
                            .replace("\"", "")); //$NON-NLS-1$ //$NON-NLS-2$
                    annotations.add(new Annotation(matcher.group(1), value,
                        BslMethodTransfer.INTERCEPTION_ANNOTATION.matcher(matcher.group()).lookingAt()));
                }
            }
            return annotations;
        }

        /**
         * The declaration as one line: from the method keyword (or its async modifier) through the parameter list
         * and the export modifier, comments dropped and whitespace outside literals collapsed to one space.
         *
         * @return the signature, or {@code null} when the parameter list does not close inside the span
         */
        public String signature(MethodSpan span)
        {
            BslExports.Position end = BslExports.declarationEnd(masked, span.declarationLine, span.endLine);
            if (end == null)
            {
                return null;
            }
            int first = firstCodeLine(span);
            while (first < span.declarationLine && BslLiteralScanner.trim(masked.get(first)).startsWith("&")) //$NON-NLS-1$
            {
                first++;
            }
            StringBuilder raw = new StringBuilder();
            for (int line = first; line <= end.line(); line++)
            {
                String source = lines.get(line);
                int to = line == end.line() ? end.column() : source.length();
                if (line > first)
                {
                    raw.append('\n');
                }
                raw.append(source, 0, Math.min(to, source.length()));
            }
            return collapse(raw.toString());
        }

        /** The text with comments dropped and whitespace outside literals collapsed to one space. */
        private static String collapse(String text)
        {
            BitSet literal = BslLiteralScanner.protectedCharacters(text);
            StringBuilder signature = new StringBuilder();
            boolean gap = false;
            boolean comment = false;
            for (int i = 0; i < text.length(); i++)
            {
                char ch = text.charAt(i);
                comment = ch != '\n' && (comment || !literal.get(i) && text.startsWith("//", i)); //$NON-NLS-1$
                if (comment || !literal.get(i) && Character.isWhitespace(ch))
                {
                    gap = signature.length() > 0;
                    continue;
                }
                if (gap)
                {
                    signature.append(' ');
                    gap = false;
                }
                signature.append(ch);
            }
            return signature.toString();
        }

        public List<String> availableNames(List<String> modelNames)
        {
            List<String> names = new ArrayList<>(modelNames);
            Set<String> seen = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            modelNames.stream().filter(Objects::nonNull).forEach(seen::add);
            for (MethodSpan span : spans)
            {
                if (seen.add(span.name))
                {
                    names.add(span.name);
                }
            }
            return names;
        }
    }

    public static TextScan scan(List<String> lines)
    {
        List<String> masked = BslSyntaxChecker.maskLiteralsAndComments(lines);
        return new TextScan(lines, masked, BslModuleUtils.findMethodSpansViaText(lines, masked),
            BslModuleUtils.unaddressableMasked(masked));
    }

    /**
     * A scan of the text EDT parsed for {@code element}'s module, read from its node model, so no file is opened.
     *
     * @return the scan, or {@code null} when that parse is complete or has no node model
     */
    public static TextScan scanParsedText(EObject element)
    {
        if (element == null || !isParseUnverified(element.eResource()))
        {
            return null;
        }
        ICompositeNode node = NodeModelUtils.getNode(element);
        return node == null ? null : scan(node.getRootNode().getText().lines().toList());
    }

    /**
     * The 1-based end line of {@code method}: the text's terminator when EDT's parse ended the method's node early
     * ({@link TextScan#correctedSpan}), else the model's.
     *
     * @param text {@link #scanParsedText} of the method's module, or {@code null}
     */
    public static int endLine(Method method, TextScan text)
    {
        int modelEnd = BslSourceLocations.getEndLine(method);
        MethodSpan span = text == null ? null
            : text.correctedSpan(true, method.getName(), BslSourceLocations.getStartLine(method), modelEnd);
        return span == null ? modelEnd : span.endLine + 1;
    }

    public static TextScan scanSavedModule(IProject project, String modulePath)
    {
        return scanSavedModule(BslModuleFiles.resolveModuleFile(project, modulePath), modulePath);
    }

    /**
     * The saved text of a resolved module file, scanned for method spans.
     *
     * @param file the module file, may be {@code null} or missing
     * @param label how the module is named in the log, e.g. its address
     * @return the scan, or {@code null} when the file is absent or unreadable
     */
    public static TextScan scanSavedModule(IFile file, String label)
    {
        if (file == null || !file.exists())
        {
            return null;
        }
        try
        {
            return scan(BslModuleText.readFileLines(file));
        }
        catch (Exception e)
        {
            Log.warning("Could not scan saved BSL module '" + label + "': " + e.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$
            return null;
        }
    }

    public static String recoveredSpanNotice(MethodSpan span)
    {
        return "Span recovered from saved source text because EDT's parse of the module is incomplete." //$NON-NLS-1$
            + (span.complete ? "" : " The matching method terminator was not found."); //$NON-NLS-1$ //$NON-NLS-2$
    }

    public static String missingMethodForAnalysis(Module module, IProject project, String modulePath, String name)
    {
        return missingMethodInScan(module, modulePath, name, scanSavedModule(project, modulePath));
    }

    /**
     * {@link #missingMethodForAnalysis(Module, IProject, String, String)} for a resolved module file, named in the
     * answer by {@code label} (its address, not a path).
     */
    public static String missingMethodForAnalysis(Module module, IFile file, String label, String name)
    {
        return missingMethodInScan(module, label, name, scanSavedModule(file, label));
    }

    public static String missingMethodInScan(Module module, String modulePath, String name, TextScan text)
    {
        List<String> names = BslMethodDescription.methodNames(module);
        if (text == null)
        {
            return BslMethodDescription.buildTextMethodNotFoundResponse(name, modulePath, names);
        }
        MethodSpan span = text.find(name);
        List<String> available = text.availableNames(names);
        String unbounded = span == null ? text.unbounded(name, modulePath) : null;
        if (unbounded != null)
        {
            StringBuilder message = new StringBuilder(unbounded).append("\n\n"); //$NON-NLS-1$
            BslMethodDescription.appendAvailableMethods(message, available);
            return message.toString();
        }
        if (span == null)
        {
            return BslMethodDescription.buildTextMethodNotFoundResponse(name, modulePath, available);
        }
        StringBuilder message = new StringBuilder("Method '").append(name).append("' in ").append(modulePath) //$NON-NLS-1$ //$NON-NLS-2$
            .append(" was found in saved source at lines ").append(span.startLine + 1).append('-') //$NON-NLS-1$
            .append(span.endLine + 1).append(". ").append(recoveredSpanNotice(span)) //$NON-NLS-1$
            .append(" Use read_method_source to inspect it, then fix or refresh the EDT parse and retry the analysis.\n\n"); //$NON-NLS-1$
        BslMethodDescription.appendAvailableMethods(message, available);
        return message.toString();
    }
}
