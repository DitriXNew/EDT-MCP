/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesFiles.invalidPath;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesFiles.relativePathRefusal;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesFiles.wrongCaseExtensionRefusal;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.AUTHORABLE_RULES;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.KEY_BASED_ON;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.KEY_COMPARISON_ID;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.KEY_DECISIONS;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.KEY_FILE_PATH;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.ConsentRequester;
import com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.MergeRuleAuthoritySupplier;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesPaths;
import com.ditrix.edt.mcp.server.utils.compare.PathMutex;
import com.google.gson.JsonObject;

/** Validates the input and output paths and serializes writes to the same target. */
final class MergeRulesRequest
{
    private MergeRulesRequest()
    {
    }

    static String write(String filePath, String basedOn, String comparisonId, List<JsonObject> rawDecisions,
        int limit, MergeRuleAuthoritySupplier authoritySupplier, ConsentRequester consentRequester)
    {
        Path given;
        try
        {
            given = Paths.get(filePath);
        }
        catch (InvalidPathException e)
        {
            return invalidPath(KEY_FILE_PATH, filePath, e);
        }
        String relative = relativePathRefusal(KEY_FILE_PATH, filePath, given);
        if (relative != null)
        {
            return relative;
        }
        Path file = given.toAbsolutePath().normalize();
        Path fileName = file.getFileName();
        if (fileName == null)
        {
            // A root path ("C:\" / "/") names no file at all.
            return ToolResult.error(KEY_FILE_PATH + " must name a file, not a directory root: '" //$NON-NLS-1$
                + filePath + "'.").toJson(); //$NON-NLS-1$
        }
        if (!MergeRulesPaths.hasReadableExtension(file))
        {
            String wrongCase = wrongCaseExtensionRefusal(fileName.toString());
            if (wrongCase != null)
            {
                return wrongCase;
            }
            return ToolResult.error("mode 'write' produces '" + MergeRulesCodec.ZIP_EXTENSION //$NON-NLS-1$
                + "' or '" + MergeRulesCodec.XML_EXTENSION + "', but " + KEY_FILE_PATH + " is '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + fileName + "'. EDT's merge-settings reader takes no other name: 2026.2 reads a " //$NON-NLS-1$
                + "zip alone, 2026.1 reads either, so anything else would be refused inside the " //$NON-NLS-1$
                + "launch that was meant to apply it. Name the file '" //$NON-NLS-1$
                + MergeRulesCodec.ZIP_EXTENSION + "' and pass " + KEY_COMPARISON_ID //$NON-NLS-1$ //$NON-NLS-2$
                + " (a zip entry is named after the comparison's three projects), or '" //$NON-NLS-1$
                + MergeRulesCodec.XML_EXTENSION + "' to author it without one.").toJson(); //$NON-NLS-1$
        }
        if (rawDecisions.isEmpty())
        {
            return ToolResult.error("mode 'write' needs " + KEY_DECISIONS + ": [{path, rule}]. " //$NON-NLS-1$ //$NON-NLS-2$
                + "'path' is the key chain below the root ([] = the whole configuration), 'rule' is " //$NON-NLS-1$
                + "one of " + String.join(", ", AUTHORABLE_RULES) + ".").toJson(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }

        return writeFromBase(file, basedOn, comparisonId, rawDecisions, limit, authoritySupplier, consentRequester);
    }

    private static String writeFromBase(Path file, String basedOn, String comparisonId,
        List<JsonObject> rawDecisions, int limit, MergeRuleAuthoritySupplier authoritySupplier,
        ConsentRequester consentRequester)
    {
        Path base = null;
        // Presence, not content: a blank basedOn was refused in execute(), so anything that
        // reaches here and is not null is a path the caller meant. isSet would answer the same
        // today and would go back to lying the moment that refusal moved.
        if (basedOn != null)
        {
            Path givenBase;
            try
            {
                givenBase = Paths.get(basedOn);
            }
            catch (InvalidPathException e)
            {
                return invalidPath(KEY_BASED_ON, basedOn, e);
            }
            String relativeBase = relativePathRefusal(KEY_BASED_ON, basedOn, givenBase);
            if (relativeBase != null)
            {
                return relativeBase;
            }
            base = givenBase.toAbsolutePath().normalize();
            if (!Files.isRegularFile(base))
            {
                return ToolResult.error(KEY_BASED_ON + " file not found: " + base //$NON-NLS-1$
                    + ". Omit it to author a fresh rules file.").toJson(); //$NON-NLS-1$
            }
        }

        PathMutex mutex = PathMutex.take(file);
        try
        {
            return new MergeRulesWrite(file, authoritySupplier, consentRequester)
                .writeUnderMutex(base, basedOn, comparisonId, rawDecisions, limit);
        }
        finally
        {
            mutex.release();
        }
    }
}
