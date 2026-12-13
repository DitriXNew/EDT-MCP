/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.KEY_BASED_ON;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.KEY_FILE_PATH;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Locale;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonFailures;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec;

/** Validates caller-supplied paths before any write. */
final class MergeRulesFiles
{
    private MergeRulesFiles()
    {
    }

    /**
     * Refuses a same-path update whose two paths are SEPARATE names for one file - hard links.
     * <p>
     * {@link #isSameFile} accepts them, and rightly so: they are one file, and the identity check
     * is asking whether the write replaces something the caller did not mean to lose. What the
     * identity check cannot see is that the write replaces a directory ENTRY rather than the
     * content behind it, so afterwards the two names are two different files - {@code filePath}
     * carrying the new rules and {@code basedOn} still carrying the old ones - while the report
     * says the ONE file they name was rewritten. A symbolic link is not this case and is not
     * refused: the codec follows it, so the file it names is the file that gets written and the
     * link survives.
     * <p>
     * The two are told apart WITHOUT any platform-specific attribute: one file reached through a
     * link resolves to one real path, whereas two hard links are two real paths of equal identity.
     * A filesystem that cannot answer is not evidence of anything and is left alone - the identity
     * was already established, and inventing a refusal from a failed question would refuse correct
     * input.
     *
     * @param file the target, known to exist and to be the same file as {@code base}
     * @param base the {@code basedOn} file, never {@code null} here
     * @return the refusal, or {@code null} when the two paths are one name for one file
     */
    static String separateNameRefusal(Path file, Path base)
    {
        Path realFile;
        Path realBase;
        try
        {
            realFile = file.toRealPath();
            realBase = base.toRealPath();
        }
        catch (IOException e)
        {
            return null;
        }
        if (realFile.equals(realBase))
        {
            return null;
        }
        return ToolResult.error(KEY_FILE_PATH + " " + realFile + " and " + KEY_BASED_ON + " " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + realBase + " are two names for ONE file (hard links). Nothing was written. A write " //$NON-NLS-1$
            + "replaces a directory entry, not the content behind it, so it would leave " + realFile //$NON-NLS-1$
            + " holding the new rules and " + realBase //$NON-NLS-1$
            + " still holding the old ones - the two names would stop being the same file, and " //$NON-NLS-1$
            + "this report would have called that ONE file rewritten. Pass the SAME path as " //$NON-NLS-1$
            + KEY_FILE_PATH + " and " + KEY_BASED_ON + " to update that one file, or write to a " //$NON-NLS-1$ //$NON-NLS-2$
            + "path that is not a second name for it.").toJson(); //$NON-NLS-1$
    }

    /**
     * Whether two paths name the same file on disk. Asked of the filesystem rather than of the
     * strings, because a case difference or a link makes two spellings of ONE file compare
     * unequal - and treating a rewrite of one file as a write over another file's decisions
     * would refuse correct input.
     *
     * @param left an existing file
     * @param right the file to compare it with, or {@code null}
     * @return {@code true} when both name one file
     */
    static boolean isSameFile(Path left, Path right)
    {
        if (right == null)
        {
            return false;
        }
        if (left.equals(right))
        {
            return true;
        }
        try
        {
            return Files.isSameFile(left, right);
        }
        catch (IOException e)
        {
            // The filesystem could not answer. "Different" is the safe reading: it refuses the
            // write rather than replacing a file whose identity was never established.
            return false;
        }
    }

    /**
     * Refuses a path that is not absolute, or {@code null} when it is. The schema has always said
     * "absolute path"; this is what makes that a contract rather than a hope.
     * <p>
     * The refusal itself is {@link ComparisonFailures#relativePath}, shared with the other tool
     * that takes a merge-rules path: the reasoning and the wording belong to the situation, not
     * to whichever tool observed it.
     *
     * @param parameter the parameter name, for the message
     * @param value the value exactly as the caller passed it
     * @param path that value parsed
     * @return the refusal, or {@code null} when the path is absolute
     */
    static String relativePathRefusal(String parameter, String value, Path path)
    {
        ToolResult refusal = ComparisonFailures.relativePath(parameter, value, path);
        return refusal == null ? null : refusal.toJson();
    }

    /**
     * Refuses a target whose extension is right but SPELLED in the wrong case.
     * <p>
     * Its own sentence, because the generic "name it .zip or .xml" refusal reads as nonsense over
     * a file already called {@code rules.ZIP}: the caller did name it that, and the part that
     * failed is invisible unless it is pointed at. What is being enforced here is the platform's
     * own test - EDT 2026.2 asserts {@code "zip".equals(FileUtil.getExtension(path))} and 2026.1
     * branches the same way - so this refusal is the whole cost of a rename, against a write that
     * would otherwise produce a perfectly valid archive the launch then refuses.
     *
     * @param name the target's file name, exactly as spelled
     * @return the refusal, or {@code null} when the name does not differ from an accepted one by
     *         case alone
     */
    static String wrongCaseExtensionRefusal(String name)
    {
        String lower = name.toLowerCase(Locale.ROOT);
        String extension;
        if (lower.endsWith(MergeRulesCodec.ZIP_EXTENSION))
        {
            extension = MergeRulesCodec.ZIP_EXTENSION;
        }
        else if (lower.endsWith(MergeRulesCodec.XML_EXTENSION))
        {
            extension = MergeRulesCodec.XML_EXTENSION;
        }
        else
        {
            return null;
        }
        String spelled = name.substring(name.length() - extension.length());
        return ToolResult.error("Nothing was written: " + KEY_FILE_PATH + " is '" + name //$NON-NLS-1$ //$NON-NLS-2$
            + "', and EDT's merge-settings reader compares the extension EXACTLY - '" + spelled //$NON-NLS-1$
            + "' is not '" + extension + "'. The file would be written and then refused inside " //$NON-NLS-1$
            + "the launch meant to apply it, with the platform's own assertion. Re-send with the " //$NON-NLS-1$
            + "extension in lower case.").toJson(); //$NON-NLS-1$
    }

    static String invalidPath(String parameter, String value, InvalidPathException e)
    {
        return ToolResult.error(parameter + " is not a usable file path: '" + value + "' (" //$NON-NLS-1$ //$NON-NLS-2$
            + describe(e) + ").").toJson(); //$NON-NLS-1$
    }

    static String describe(Exception e)
    {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }
}
