/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.DcsPresentationParser;
import com.ditrix.edt.mcp.server.utils.MetadataLanguageUtils;
import com.ditrix.edt.mcp.server.utils.ProjectContext;

/** Resolves language preferences and reports unused user-supplied locales. */
final class DcsWriteLanguage
{
    private DcsWriteLanguage() { }

    /**
     * The "you just wrote into a language nothing else uses" prompt, carrying the same rule as the
     * {@code localeUnusedInConfiguration} flag {@code create_metadata} / {@code modify_metadata}
     * return - this tool answers in Markdown, so it says it in prose instead of a JSON field.
     * <p>
     * NOT an error: the language IS declared, so the text will display. It is a prompt to ASK the
     * user, because the configuration's own synonym has no text in that language - it may be a
     * single-language build, or a language this configuration does not support yet. A payload
     * writes many titles at once, so this reports the languages rather than a per-property list.
     *
     * @param context the resolved project/configuration
     * @param languages the parse context, whose used codes are the ones this call actually wrote
     * @return the Markdown note, or an empty string when every written language is in use
     */
    static String localeUnusedNote(ProjectContext.ConfigurationResult context,
        DcsPresentationParser.LanguageContext languages)
    {
        if (context == null || languages == null) return "";
        return ReadToolExecution.readOnHost(context.project(), "Read written DCS locales",
            () -> localeUnusedNoteInRead(context, languages));
    }

    private static String localeUnusedNoteInRead(ProjectContext.ConfigurationResult context,
        DcsPresentationParser.LanguageContext languages)
    {
        if (context == null || languages == null)
        {
            return ""; //$NON-NLS-1$
        }
        List<String> unused = new ArrayList<>();
        for (String code : languages.usedCodes())
        {
            if (MetadataLanguageUtils.isDeclaredButUnused(currentRoot(context).configuration(), code))
            {
                unused.add(code);
            }
        }
        if (unused.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        Collections.sort(unused);
        return "\n\n**localeUnusedInConfiguration:** `true` (" + String.join(", ", unused) //$NON-NLS-1$ //$NON-NLS-2$
            + "). The text will display - the language is declared - but the configuration's own " //$NON-NLS-1$
            + "synonym has no text in it. Ask the user before translating further."; //$NON-NLS-1$
    }

    /** Used only inside a BM boundary; callbacks retain the project handle, not its earlier configuration. */
    static ProjectContext.ConfigurationResult currentRoot(ProjectContext.ConfigurationResult context)
    {
        return com.ditrix.edt.mcp.server.host.HostKind.current() == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS
            ? ProjectContext.of(context.project().getName()).resolveMetadataRootInTransaction() : context;
    }

    static String resolveLanguage(ProjectContext.ConfigurationResult context, String requested)
    {
        List<String> declared = currentRoot(context).scope().declaredLanguageCodes();
        if (requested != null && !requested.isEmpty() && !declared.isEmpty())
        {
            for (String code : declared)
            {
                if (code.equalsIgnoreCase(requested))
                {
                    return code;
                }
            }
            return "ERROR:Unknown language '" + requested + "'. This project declares: " //$NON-NLS-1$ //$NON-NLS-2$
                + String.join(", ", declared) //$NON-NLS-1$
                + ". Pass one of those codes, or omit language to use the default."; //$NON-NLS-1$
        }
        return currentRoot(context).scope().resolveLanguageCode(requested);
    }
}
