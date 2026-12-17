/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesFiles.describe;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesFiles.invalidPath;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesFiles.relativePathRefusal;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.KEY_FILE_PATH;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec.MergeRulesFormatException;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesDocument.Decision;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesDocument.TopObjectKey;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesDocument;

/** Loads the named rules file and reports the decisions it contains. */
final class MergeRulesRead
{
    private MergeRulesRead()
    {
    }

    /**
     * Parses a rules file and reports its decisions.
     *
     * <h2>No extension check, and that is deliberate</h2>
     * {@code hasReadableExtension} is a rule about what the PLATFORM will accept, and reading is
     * the one path that never hands the file to the platform. So this path asks nothing about the
     * name: {@code MergeRulesCodec.read} decides how to open the file with
     * {@code MergeRulesPaths#isZip}, which is case-INSENSITIVE, and anything else is parsed as the
     * XML document it is. {@code RULES.ZIP} therefore reads, and so does a rules file somebody
     * renamed. The lower-case rule applies to the two places where EDT itself opens the file -
     * a {@code write} target and {@code compare_configurations}'s {@code mergeRulesFile} - and
     * refusing it here as well would refuse a file that this call reads perfectly well.
     *
     * @param filePath the caller's path
     * @param limit the cap on reported rows
     * @return the report, or the refusal
     */
    static String read(String filePath, int limit)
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
        if (!Files.isRegularFile(file))
        {
            return ToolResult.error("Merge-rules file not found: " + file //$NON-NLS-1$
                + ". Point " + KEY_FILE_PATH + " at the '.xml' or '.zip' a comparison saved, or " //$NON-NLS-1$ //$NON-NLS-2$
                + "author one with mode 'write'.").toJson(); //$NON-NLS-1$
        }
        MergeRulesDocument document;
        try
        {
            document = MergeRulesCodec.read(file);
        }
        catch (MergeRulesFormatException e)
        {
            return ToolResult.error(e.getMessage()).toJson();
        }
        catch (IOException e)
        {
            return ToolResult.error("Could not read the merge-rules file " + file + ": " //$NON-NLS-1$ //$NON-NLS-2$
                + describe(e)).toJson();
        }
        return renderRead(document, limit);
    }

    private static String renderRead(MergeRulesDocument document, int limit)
    {
        List<Decision> decisions = document.rules().decisions();
        int unreachable = document.rules().unreachableRuleCount();
        // The heading is a CONSTANT, and the source is a field below it. It used to be
        // "# Merge rules: " + sourceLabel, and that label is not this server's text: for a zip it
        // ends in the ENTRY name, and a zip entry name is an arbitrary string that may legally
        // hold a line break followed by anything - a heading, a table, an instruction - where a
        // filesystem path could not. Concatenated into a heading, that is a second document
        // growing inside this one, indistinguishable from the real report. So the label goes
        // through MarkdownUtils.inlineCode, which cannot be read as markup at all, and it goes
        // into a field, where a break would at worst end a line rather than open a section.
        StringBuilder out = new StringBuilder("# Merge rules\n\n"); //$NON-NLS-1$
        out.append("- Source: ").append(MarkdownUtils.inlineCode(document.source().sourceLabel())).append('\n'); //$NON-NLS-1$
        out.append("- Format version: ").append(document.formatVersion()).append('\n'); //$NON-NLS-1$
        out.append("- Decisions: ").append(decisions.size()).append('\n'); //$NON-NLS-1$
        out.append("- Preserved sections this tool does not interpret: ") //$NON-NLS-1$
            .append(document.rules().preservedSectionCount())
            .append(" (kept verbatim by a rewrite)\n\n"); //$NON-NLS-1$
        if (decisions.isEmpty())
        {
            if (unreachable > 0)
            {
                // Saying "no merge rule" here would claim an absence the file
                // contradicts: the rules ARE in it, they just sit where no address
                // reaches them.
                out.append(unreachableRuleClause(unreachable));
                return out.toString();
            }
            out.append("The file records no merge rule. A merge-rules file is SPARSE - it holds only " //$NON-NLS-1$
                + "the decisions somebody made, so an empty one leaves every node on EDT's own " //$NON-NLS-1$
                + "default.\n"); //$NON-NLS-1$
            return out.toString();
        }
        out.append(MarkdownUtils.tableHeader("#", "Node", "Level", "Main", "Other", "Ancestor", "Rule", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
            "Order side")); //$NON-NLS-1$
        int shown = Math.min(limit, decisions.size());
        for (int i = 0; i < shown; i++)
        {
            Decision decision = decisions.get(i);
            Optional<TopObjectKey> key = decision.topObjectKey();
            out.append(MarkdownUtils.tableRow(String.valueOf(i + 1), String.join(" / ", decision.path()), //$NON-NLS-1$
                level(decision), side(key, TopObjectKey::mainComponent), side(key, TopObjectKey::otherComponent),
                side(key, TopObjectKey::ancestor), decision.rule(),
                decision.orderSide() == null ? "-" : decision.orderSide())); //$NON-NLS-1$
        }
        if (shown < decisions.size())
        {
            out.append('\n').append(Pagination.truncationNotice(shown, decisions.size())).append('\n');
        }
        if (unreachable > 0)
        {
            out.append('\n').append(unreachableRuleClause(unreachable));
        }
        out.append("\n> Levels: `root` = the whole configuration, `collection` = every object of one " //$NON-NLS-1$
            + "kind, `object` = one object keyed by its name on the three sides, `member` = below " //$NON-NLS-1$
            + "the object, where the platform keys nodes by a computed POSITION that shifts when " //$NON-NLS-1$
            + "other rules change - reported here, never authored.\n" //$NON-NLS-1$
            // Said once, here, rather than decided per cell: the side columns print the key
            // exactly as the file spells it, and this is what the one ambiguous spelling means.
            + "> A side column reading '" + MergeRulesDocument.SIDE_ABSENT //$NON-NLS-1$
            + "' is the platform's marker for 'the object does not exist on that side' - and is " //$NON-NLS-1$
            + "also what a side holding an object NAMED '" + MergeRulesDocument.SIDE_ABSENT //$NON-NLS-1$
            + "' looks like, that being a legal 1C name. The key cannot tell the two apart; a " //$NON-NLS-1$
            + "running comparison resolves it.\n"); //$NON-NLS-1$
        return out.toString();
    }

    /**
     * What the report says about the merge rules a file carries where no address reaches them.
     * <p>
     * Emitted ONLY when there are such rules, so an ordinary file reads exactly as before.
     * The sentence it replaces - "the file records no merge rule" - would be a false claim of
     * absence here: {@code decisions()} has no address to report such a rule under and the
     * preserved-section count does not cover it either, so without this the file would be
     * reported as holding nothing while holding a rule somebody wrote.
     * <p>
     * <b>Shared by BOTH reports, and it has to be.</b> The read report is not the only place the
     * fact is due: a write with {@code basedOn} carries such a rule into the file it writes, so
     * the write report's own counts understate the file for exactly the same reason. One clause
     * against one counter ({@code MergeRulesDocument.rules().unreachableRuleCount()}) keeps the two
     * halves from wording - or numbering - the same fact differently.
     * <p>
     * <b>The clause states the PARTITION and gives its places as examples, never as a list.</b>
     * Its counter is a subtraction - every {@code MergeRule} the file spells, minus the ones the
     * table above addresses - so a shape nobody has named yet is already inside this number, and
     * a sentence that read as an exhaustive inventory would be the one part of the report that
     * could still go stale.
     *
     * @param count how many such rules the file carries, always positive
     * @return the clause, ending in a newline
     */
    static String unreachableRuleClause(int count)
    {
        boolean one = count == 1;
        return "The file carries " + count + " merge rule" + (one ? "" : "s") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + " at no address: every 'MergeRule' this file spells is either one of the decisions " //$NON-NLS-1$
            + "counted above or one of these " + count + ". They sit where a key chain from the '" //$NON-NLS-1$ //$NON-NLS-2$
            + MergeRulesDocument.ROOT_KEY + "' marker never arrives - among such places: outside " //$NON-NLS-1$
            + "that marker's subtree (a second '<" + MergeRulesDocument.TAG_MERGE_SETTINGS //$NON-NLS-1$
            + ">' element included, because only the first one is read), below a node that " //$NON-NLS-1$
            + "carries no 'Key', and on an element that is not a '<" + MergeRulesDocument.TAG_NODE //$NON-NLS-1$
            + ">' at all. EDT resolves a node by its key chain from that marker, so " //$NON-NLS-1$
            + (one ? "that rule applies" : "those rules apply") //$NON-NLS-1$ //$NON-NLS-2$
            + " to nothing and no request here can address " //$NON-NLS-1$
            + (one ? "it" : "them") + ", which is why " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + (one ? "it is not counted as a decision" : "they are not counted as decisions") //$NON-NLS-1$ //$NON-NLS-2$
            + " above. A rewrite still carries " + (one ? "it" : "them") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + " through verbatim, as it carries any other payload this tool does not " //$NON-NLS-1$
            + "interpret.\n"; //$NON-NLS-1$
    }

    private static String level(Decision decision)
    {
        if (decision.depth() == 0)
        {
            return "root"; //$NON-NLS-1$
        }
        if (decision.depth() == 1)
        {
            return "collection"; //$NON-NLS-1$
        }
        if (decision.depth() == MergeRulesDocument.MAX_AUTHORABLE_DEPTH)
        {
            return "object"; //$NON-NLS-1$
        }
        return "member"; //$NON-NLS-1$
    }

    /**
     * One side's cell of the decisions table: the component EXACTLY as the file spells it.
     * <p>
     * It used to print "(absent)" wherever the component read {@link MergeRulesDocument#SIDE_ABSENT},
     * which is a statement about the configuration that the key does not support - {@code NONE} is
     * the platform's absence marker AND a legal 1C name, so the cell claimed an absence for a side
     * that may hold an object called {@code NONE} (see {@code MergeRulesDocument.TopObjectKey}).
     * Printing the spelling states only what the file says; what the two readings are is in the
     * legend under the table, once, instead of being decided per cell.
     *
     * @param key the parsed key, or empty when the decision does not address a top object
     * @param reader which of the three components to render
     * @return the cell
     */
    private static String side(Optional<TopObjectKey> key, Function<TopObjectKey, String> reader)
    {
        if (key.isEmpty())
        {
            return "-"; //$NON-NLS-1$
        }
        return reader.apply(key.get());
    }
}
