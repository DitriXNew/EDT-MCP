/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import static com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.KEY_MERGE_RULES_FILE;
import static com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.KEY_SCOPE;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;

import com.ditrix.edt.mcp.server.utils.WorkspacePaths;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonFailures;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesPaths;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

/** Validates scope, launch arguments and the optional merge settings path. */
final class ComparisonArguments
{
    private ComparisonArguments()
    {
    }

    /**
     * Checks the RAW 'scope' argument before it is parsed, because parsing is where the danger is.
     * <p>
     * {@code JsonArrayArguments.extractArrayArgument} keeps only the PRIMITIVE elements of a JSON array and
     * drops the rest without a word, so {@code [null]} and {@code [{}]} arrive here as an EMPTY
     * list - and an empty scope is not "nothing was asked for", it is
     * {@link com.ditrix.edt.mcp.server.utils.compare.ComparisonScopeBuilder}'s spelling of COMPARE THE WHOLE CONFIGURATION, the heaviest
     * run this tool can start and the one that takes EDT's single slot for minutes. A broken
     * request would therefore have been answered with the most expensive thing the tool does. The
     * same silent drop turns a comma-separated {@code ",,"} into no entries at all, which lands in
     * exactly the same place.
     * <p>
     * So every element the caller PASSED has to be a string, refused BY POSITION when it is not -
     * the shape {@code merge_rules} already uses for the segments of a decision path, and the shape
     * {@link com.ditrix.edt.mcp.server.utils.compare.ComparisonScopeBuilder} already uses for a blank entry. An explicitly EMPTY array
     * {@code []} is left alone: no element was dropped there, so it is read as the omitted scope it
     * looks like.
     * <p>
     * A BLANK argument is the third way into the same trap and the easiest one to send: a caller
     * whose variable resolved to nothing sends {@code scope: ""}, {@code extractArrayArgument}
     * hands back no entries, and {@link com.ditrix.edt.mcp.server.utils.compare.ComparisonScopeBuilder} reads that as compare-everything -
     * so a request that named no object took EDT's single slot for the heaviest run this tool can
     * start. It is refused through {@link #commaSeparatedScopeError}, the refusal {@code ",,"}
     * already gets, because it is the same fact: the parameter was sent and it names nothing.
     * <p>
     * WHETHER it was sent is read from the KEY's presence, exactly as the release form above reads
     * its own - and with the same limit, stated rather than glossed over.
     * {@code ToolInvocation.extractToolParams} drops every argument whose JSON value is null,
     * so {@code scope: null} arrives as no key at all and is read here as an omission: it compares
     * everything. That is the right reading of an explicit null for an optional array, and telling
     * it from a real omission would mean changing how arguments reach EVERY tool. The blank STRING
     * is the case worth catching, because it is the one a caller sends believing they sent a scope.
     * <p>
     * One place still reads this parameter the other way, deliberately: {@code namedArgumentsPresent},
     * which decides whether a RELEASE request also carries launch arguments, asks
     * {@code trimToNull} and so counts a blank scope - and, on the same rule, a blank
     * {@code mergeRulesFile} - as absent. A release alongside {@code scope: ""} therefore
     * proceeds instead of being refused as mixed intent. That is the
     * right reading there - a blank carries no launch intent, and refusing it would refuse a
     * release whose caller merely passed an empty variable - but it does mean "sent" is answered
     * by the key here and by the value there, and the two answers differ for exactly this input.
     *
     * @param present whether the caller sent the key at all, in the sense this map can answer
     * @param raw the argument exactly as it arrived, or {@code null} when it was omitted
     * @return an error result, or {@code null} when the argument can be parsed without losing
     *         anything
     */
    static String validateScopeArgument(boolean present, String raw)
    {
        String value = raw == null ? "" : raw.trim(); //$NON-NLS-1$
        if (value.isEmpty())
        {
            return present ? commaSeparatedScopeError(value) : null;
        }
        if (value.startsWith("[")) //$NON-NLS-1$
        {
            return validateScopeEntries(value);
        }
        return commaSeparatedScopeError(value);
    }

    private static String validateScopeEntries(String value)
    {
        JsonArray array = asJsonArray(value);
        if (array == null)
        {
            // Not parseable as JSON: extractArrayArgument falls through to comma-separated
            // parsing, so this text is checked by the branch below rather than here.
            return commaSeparatedScopeError(value);
        }
        for (int i = 0; i < array.size(); i++)
        {
            JsonElement element = array.get(i);
            if (element == null || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isString())
            {
                return nonStringScopeEntryError(i, element);
            }
        }
        return null;
    }

    /**
     * The refusal for a sent {@code scope} that yields no entry - whether because every
     * comma-separated part is blank, or because the whole argument is. ONE refusal for both:
     * the caller's mistake is the same in either spelling, and it is the same one the message
     * already names.
     *
     * @param value the raw argument, already trimmed and known not to be a JSON array; the empty
     *     string when the argument itself was blank
     * @return the refusal when the value carries no usable entry, else {@code null}
     */
    private static String commaSeparatedScopeError(String value)
    {
        for (String part : value.split(",")) //$NON-NLS-1$
        {
            if (!part.trim().isEmpty())
            {
                return null;
            }
        }
        return ToolResult.error("'" + KEY_SCOPE + "' was sent but names no object: every entry in " //$NON-NLS-1$ //$NON-NLS-2$
            + "it is empty. Nothing was started. Each entry must be a metadata full name such as " //$NON-NLS-1$
            + "'Catalog.Products'. To compare the WHOLE configuration, omit '" + KEY_SCOPE //$NON-NLS-1$
            + "' entirely - an empty scope is never read that way, because a whole-configuration " //$NON-NLS-1$
            + "comparison is the heaviest run this tool can start and has to be asked for.") //$NON-NLS-1$
            .toJson();
    }

    /**
     * The refusal for an array element that is not a string.
     * <p>
     * It names the POSITION and the JSON KIND that was found, and quotes neither the element nor
     * the array: the caller knows what they sent, and echoing arbitrary caller text back into a
     * Markdown answer is a defect family this tree has paid for once already.
     *
     * @param index the zero-based position of the offending element
     * @param element the offending element, or {@code null}
     * @return the actionable message
     */
    private static String nonStringScopeEntryError(int index, JsonElement element)
    {
        return ToolResult.error("Scope entry #" + (index + 1) + " is " + jsonKindOf(element) //$NON-NLS-1$ //$NON-NLS-2$
            + ", not a metadata full name. Nothing was started. Every '" + KEY_SCOPE //$NON-NLS-1$
            + "' entry must be a string such as 'Catalog.Products'; an entry that is not one is " //$NON-NLS-1$
            + "dropped when the array is read, and a scope that ends up empty means COMPARE THE " //$NON-NLS-1$
            + "WHOLE CONFIGURATION - the heaviest run this tool can start. To compare everything, " //$NON-NLS-1$
            + "omit '" + KEY_SCOPE + "' entirely.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * @param value the raw argument, known to start with {@code [}
     * @return the parsed array, or {@code null} when the text is not a JSON array
     */
    private static JsonArray asJsonArray(String value)
    {
        try
        {
            JsonElement parsed = JsonParser.parseString(value);
            return parsed.isJsonArray() ? parsed.getAsJsonArray() : null;
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    /**
     * @param element the element to describe
     * @return the JSON kind, in words, for a message that quotes no caller text
     */
    private static String jsonKindOf(JsonElement element)
    {
        if (element == null || element.isJsonNull())
        {
            return "null"; //$NON-NLS-1$
        }
        if (element.isJsonObject())
        {
            return "an object"; //$NON-NLS-1$
        }
        if (element.isJsonArray())
        {
            return "an array"; //$NON-NLS-1$
        }
        if (element.getAsJsonPrimitive().isBoolean())
        {
            return "a boolean"; //$NON-NLS-1$
        }
        return "a number"; //$NON-NLS-1$
    }

    /**
     * Checks a merge-rules path before anything is started, so a typo is a plain error rather
     * than a comparison that occupies the single slot and then fails.
     *
     * <h2>Readable is not the same as usable</h2>
     * {@code Files.isReadable} answers one question - may this process open it - and two things
     * that are not merge-rules files answer it with "yes". A DIRECTORY is readable, and so is a
     * file with any extension at all. Both used to pass and be handed to the platform, whose own
     * {@code deserializeMergeSettings} reads no other name: the comparison then failed deep
     * inside the launch, holding EDT's single comparison slot, with a message about a file the
     * caller believed had been checked.
     * <p>
     * The extension question is asked of {@link MergeRulesPaths#hasReadableExtension}, not
     * answered again here: the rule belongs to the platform's reader, {@code merge_rules} already
     * lives next to it, and a second copy of somebody else's rule is the copy that goes stale.
     * <p>
     * <b>What that check deliberately does NOT decide is the VERSION question.</b> The platform's
     * reader accepts {@code .xml} or {@code .zip} on EDT 2026.1 and {@code .zip} alone on 2026.2,
     * and the check answers the union of the two. Narrowing it to {@code .zip} here would refuse,
     * on every EDT, a file that half of them read perfectly well; passing an {@code .xml} to a
     * 2026.2 launch fails it with the platform's own assertion, which names the file and is not
     * silent. The one thing a wrong guess here would cost - a slot taken by a launch that was
     * always going to fail - is what the pre-flight exists to prevent, and it is prevented for
     * every name that NO supported version reads.
     * <p>
     * The SPELLING question it does decide, because the platform decides it the same way:
     * {@code "zip".equals(FileUtil.getExtension(path))} is an exact comparison, so
     * {@code rules.ZIP} is a name no version reads and refusing it here costs a rename instead of
     * a slot.
     *
     * <h2>What this check cannot answer, and where the rest is answered</h2>
     * A {@code .zip} of merge settings is addressed by the STRING
     * {@code <main>_<other>_<ancestor>} over the comparison's project names - EDT restores the
     * entry spelled that way and ignores every other entry - and those names exist only once the
     * descriptors are built. It is not addressed to one comparison RUN: any later comparison over
     * the same three projects restores the same entry, so the risk a stale zip carries is old
     * decisions applied again rather than decisions silently dropped. Nor is the string a unique
     * identity - {@code _} is legal inside a project name, so different triples can spell it (see
     * {@code MergeRulesSnapshot#mergeRulesEntryId}) - which is why nothing here promises that only
     * this comparison can restore the file. Whether a
     * zip holds an entry for THIS comparison is therefore asked in the launch, by
     * {@code ComparisonEngine.restoreMergeSettings}, and still before anything is handed to EDT.
     *
     * @param mergeRulesFile the caller's path, or {@code null}
     * @return an error result, or {@code null} when the path is usable
     */
    static String validateMergeRulesFile(String mergeRulesFile)
    {
        if (mergeRulesFile == null)
        {
            return null;
        }
        Path path;
        try
        {
            path = Paths.get(mergeRulesFile);
        }
        catch (InvalidPathException e)
        {
            return ToolResult.error("mergeRulesFile is not a valid path: '" + mergeRulesFile //$NON-NLS-1$
                + "'. Pass an absolute path to a merge-rules file, or omit the parameter.") //$NON-NLS-1$
                .toJson();
        }
        // BEFORE readability, and that order is the whole point: a relative path IS readable
        // whenever it happens to name a file under the working directory of the EDT process, so
        // asking the filesystem first accepts it and hands the platform a spelling that resolves
        // somewhere nobody named. An MCP client resolves the same text against ITS OWN directory,
        // so the comparison would silently apply a different file's rules and the report would
        // name the caller's spelling as the one that was used.
        ToolResult relative = ComparisonFailures.relativePath(KEY_MERGE_RULES_FILE, mergeRulesFile,
            path);
        if (relative != null)
        {
            return relative.toJson();
        }
        String pathProblem = WorkspacePaths.allowedRootProblem(path, KEY_MERGE_RULES_FILE);
        if (pathProblem != null)
        {
            return ToolResult.error(pathProblem).toJson();
        }
        if (!Files.isReadable(path))
        {
            return ToolResult.error("mergeRulesFile does not exist or cannot be read: '" //$NON-NLS-1$
                + mergeRulesFile + "'. Pass an absolute path to a merge-rules file, or omit " //$NON-NLS-1$
                + "the parameter to compare without pre-set rules.").toJson(); //$NON-NLS-1$
        }
        // AFTER readability, because a path that is not there has to be reported as not there:
        // isRegularFile answers "no" for a missing file just as it does for a directory, so
        // reaching this check first would tell a caller who mistyped a name that it names a
        // directory.
        if (!Files.isRegularFile(path))
        {
            return ToolResult.error(KEY_MERGE_RULES_FILE + " is readable but is not a file: '" //$NON-NLS-1$
                + mergeRulesFile + "'. A merge-rules file is the single '.xml' or '.zip' a " //$NON-NLS-1$
                + "comparison saves ('Save merge settings'), so name that file rather than the " //$NON-NLS-1$
                + "directory holding it - or omit the parameter to compare without pre-set " //$NON-NLS-1$
                + "rules.").toJson(); //$NON-NLS-1$
        }
        if (!MergeRulesPaths.hasReadableExtension(path))
        {
            return ToolResult.error(KEY_MERGE_RULES_FILE + " must end in '" //$NON-NLS-1$
                + MergeRulesCodec.ZIP_EXTENSION + "' or '" + MergeRulesCodec.XML_EXTENSION //$NON-NLS-1$
                + "', spelled in lower case, but is '" + mergeRulesFile //$NON-NLS-1$
                + "'. EDT's own merge-settings reader takes no other name - EDT 2026.2 reads a " //$NON-NLS-1$
                + "zip alone, EDT 2026.1 reads either, and both compare the extension exactly - " //$NON-NLS-1$
                + "so a file named otherwise would fail inside the launch after it had taken the " //$NON-NLS-1$
                + "single comparison slot. Write one with merge_rules, where the container is " //$NON-NLS-1$
                + "chosen by the filePath you give it: name it '" //$NON-NLS-1$
                + MergeRulesCodec.ZIP_EXTENSION + "' (which needs a live comparison, because the " //$NON-NLS-1$
                + "entry inside is named after its three projects) or '" //$NON-NLS-1$
                + MergeRulesCodec.XML_EXTENSION //$NON-NLS-1$
                + "' (which needs none, and which EDT 2026.2 will not read). Or rename the file " //$NON-NLS-1$
                + "you have, or omit the parameter to compare without pre-set rules.").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * @param value a caller value
     * @return the trimmed value, or {@code null} when it was absent or blank
     */
    static String trimToNull(String value)
    {
        if (value == null)
        {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * Names the given arguments that the caller actually supplied a value for.
     *
     * @param params the call arguments, may be {@code null}
     * @param names the argument names to look for
     * @return a comma-separated list of the names present, or {@code null} when none of them is
     */
    static String namedArgumentsPresent(Map<String, String> params, String... names)
    {
        if (params == null)
        {
            return null;
        }
        StringBuilder present = new StringBuilder();
        for (String name : names)
        {
            if (trimToNull(params.get(name)) == null)
            {
                continue;
            }
            if (present.length() > 0)
            {
                present.append(", "); //$NON-NLS-1$
            }
            present.append(name);
        }
        return present.length() == 0 ? null : present.toString();
    }
}
