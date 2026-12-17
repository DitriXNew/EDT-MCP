/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.Function;

import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.resource.XtextResource;
import org.eclipse.xtext.resource.XtextResourceSet;
import org.eclipse.xtext.resource.XtextSyntaxDiagnostic;

/** Synchronous, detached EDT BSL syntax diagnostics; never waits for project validation (#1011). */
public final class BslSyntaxDiagnostics
{
    /** The caller's diagnostic selection; independent of the blocking text guards and marker observation. */
    public enum Mode
    {
        NEW, ALL, NONE;

        /** Null means the default; an unknown supplied value is refused before any write. */
        public static Mode fromWire(String value)
        {
            if (value == null || "new".equals(value)) //$NON-NLS-1$
            {
                return NEW;
            }
            if ("all".equals(value)) //$NON-NLS-1$
            {
                return ALL;
            }
            return "none".equals(value) ? NONE : null; //$NON-NLS-1$
        }
    }

    /** A parser diagnostic with its exact source line for identity; positions are 1-based. */
    public record Error(int line, int column, String message, String lineText)
    {
        /** Only positions and message cross the wire; source text is internal comparison data. */
        public Map<String, Object> location()
        {
            return Map.of("line", line, "column", column, "message", message); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
    }

    private record Key(String message, String lineText)
    {
    }

    /** The immutable errors selected after the write, or an honest skipped/unavailable result. */
    public record Report(Mode mode, List<Error> errors, String failure)
    {
        /** The parser report never changes status: success, and joins existing warnings. */
        public String warning()
        {
            if (failure != null)
            {
                return "Module written, but EDT syntax diagnostics are unavailable: " + failure //$NON-NLS-1$
                    + ". Check get_project_errors for this module."; //$NON-NLS-1$
            }
            if (errors.isEmpty())
            {
                return null;
            }
            return "Module written, but EDT reports " + errors.size() //$NON-NLS-1$
                + (mode == Mode.NEW ? " new syntax error" : " syntax error") //$NON-NLS-1$ //$NON-NLS-2$
                + (errors.size() == 1 ? "" : "s") //$NON-NLS-1$ //$NON-NLS-2$
                + (mode == Mode.ALL ? " in the module." : "."); //$NON-NLS-1$ //$NON-NLS-2$
        }

        /** Keep the markdown action response; a YAML flow sequence carries structured positions. */
        public void putFrontMatter(FrontMatter fm)
        {
            String parser;
            if (mode == Mode.NONE)
            {
                parser = "notChecked"; //$NON-NLS-1$
            }
            else
            {
                parser = failure == null ? "checked" : "unavailable"; //$NON-NLS-1$ //$NON-NLS-2$
            }
            fm.put("syntaxParser", parser); //$NON-NLS-1$
            if (mode != Mode.NONE && failure == null)
            {
                fm.putObjectList("syntaxErrors", errors.stream().map(Error::location).toList()); //$NON-NLS-1$
            }
        }
    }

    /** Baseline text captured before the write; both texts are parsed after the write. */
    public static final class Check
    {
        private final Mode mode;
        private final Function<String, List<Error>> parser;
        private String before;
        private String failure;

        private Check(Mode mode, String source, Function<String, List<Error>> parser)
        {
            this.mode = mode;
            this.parser = parser;
            this.before = source;
        }

        /**
         * Re-read at the final pre-write point, without parsing under the workspace rule. A failed observation
         * makes diagnostics unavailable; it must not block a write or silently reuse a stale baseline.
         * None and all do not need a baseline and never invoke the reader.
         */
        public void captureBaseline(Callable<String> reader)
        {
            if (mode == Mode.NEW)
            {
                try
                {
                    String current = reader.call();
                    if (!current.equals(before))
                    {
                        before = current;
                    }
                    failure = null;
                }
                catch (Exception e)
                {
                    failure = PlatformFailures.describe(e);
                }
            }
        }

        /** Parse the captured baseline and the written text, outside the workspace modify rule. */
        public Report finish(String source)
        {
            if (mode == Mode.NONE || failure != null)
            {
                return new Report(mode, List.of(), failure);
            }
            try
            {
                List<Error> baseline = mode == Mode.NEW ? List.copyOf(parser.apply(before)) : List.of();
                List<Error> after = List.copyOf(parser.apply(source));
                return new Report(mode, mode == Mode.NEW ? newErrors(baseline, after) : after, null);
            }
            catch (RuntimeException e)
            {
                return new Report(mode, List.of(), PlatformFailures.describe(e));
            }
        }
    }

    private BslSyntaxDiagnostics()
    {
        // Utility class.
    }

    /** Retain baseline text before a write; parsing is deferred until finish, outside the workspace rule. */
    public static Check start(Mode mode, String source)
    {
        return start(mode, source, BslSyntaxDiagnostics::parse);
    }

    /** Parser seam for failure/opt-out tests; production always uses the EDT parser. */
    static Check start(Mode mode, String source, Function<String, List<Error>> parser)
    {
        return new Check(mode, source, parser);
    }

    /** Multiset subtraction: a line shift is old, a second identical occurrence is new. */
    public static List<Error> newErrors(List<Error> before, List<Error> after)
    {
        Map<Key, Integer> remaining = new HashMap<>();
        for (Error error : before)
        {
            remaining.merge(new Key(error.message(), error.lineText()), 1, Integer::sum);
        }
        List<Error> added = new ArrayList<>();
        for (Error error : after)
        {
            Key key = new Key(error.message(), error.lineText());
            int count = remaining.getOrDefault(key, 0);
            if (count == 0)
            {
                added.add(error);
            }
            else
            {
                remaining.put(key, count - 1);
            }
        }
        return List.copyOf(added);
    }

    /**
     * Parse a detached resource using EDT's BSL services, without linking the live BM model.
     * Use resource syntax diagnostics: EDT filters raw parser errors for legal preprocessor boundaries (#923).
     */
    public static List<Error> parse(String source)
    {
        IResourceServiceProvider provider = IResourceServiceProvider.Registry.INSTANCE
            .getResourceServiceProvider(BslModuleUtils.BSL_LOOKUP_URI);
        XtextResource resource = provider == null ? null : provider.get(XtextResource.class);
        XtextResourceSet set = provider == null ? null : provider.get(XtextResourceSet.class);
        if (resource == null || set == null)
        {
            throw new IllegalStateException("BSL parser is unavailable; install EDT BSL support"); //$NON-NLS-1$
        }
        resource.setURI(BslModuleUtils.BSL_LOOKUP_URI);
        set.getResources().add(resource);
        try (var input = new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8)))
        {
            resource.load(input, Map.of(XtextResource.OPTION_ENCODING, StandardCharsets.UTF_8.name()));
            if (resource.getParseResult() == null)
            {
                throw new IllegalStateException("EDT returned no BSL parse result"); //$NON-NLS-1$
            }
            String[] lines = source.split("\\r\\n|\\r|\\n", -1); //$NON-NLS-1$
            List<Error> errors = new ArrayList<>();
            for (Resource.Diagnostic diagnostic : resource.getErrors())
            {
                if (diagnostic instanceof XtextSyntaxDiagnostic)
                {
                    int line = diagnostic.getLine();
                    errors.add(new Error(line, diagnostic.getColumn(), diagnostic.getMessage(),
                        line > 0 && line <= lines.length ? lines[line - 1] : "")); //$NON-NLS-1$
                }
            }
            return List.copyOf(errors);
        }
        catch (IOException e)
        {
            throw new IllegalStateException("Could not parse BSL text", e); //$NON-NLS-1$
        }
        finally
        {
            resource.unload();
            set.getResources().remove(resource);
        }
    }
}
