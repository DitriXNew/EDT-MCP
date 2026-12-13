/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import java.nio.file.Path;
import java.util.List;

import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesPaths;

/** Builds the destructive consent preview from the exact file read. */
final class MergeRulesConsent
{
    private MergeRulesConsent()
    {
    }

    /**
     * What the human is asked to authorize before a same-path rewrite: the file that will be
     * replaced, what the replacement carries out of it, and what does not survive.
     * <p>
     * Shaped like {@code delete_project}'s preview - one named target, {@code totalCount} 1 - and
     * built from numbers this write has already computed for its own report, so the dialog costs
     * no extra work. It states the LOSS in the same terms the report states the gain: the rules
     * this call writes over are gone, and so is the file OBJECT, whose owner and access rights the
     * replacing move does not carry (see the guide's gotcha on that).
     *
     * <h2>The dialog may not list FEWER losses than the report</h2>
     * A zip rewrite whose merge-settings entry carried a comment or an extra field loses that too,
     * and {@link MergeRulesContainer#replacedEntryMetadataClause} tells the caller so AFTER the write. Leaving it out
     * here would have the operator consent to a shorter list than the one they are then shown -
     * the same shape of dishonesty this gate exists to remove. The sentence is the report's own,
     * word for word rather than paraphrased, so the two describe one fact in one wording; and it
     * appears only when the entry really carried something, because a clause printed
     * unconditionally would tell every caller they lost what they never had.
     *
     * <h2>What it still does NOT name</h2>
     * That the entry's NAME can change - the archive was read under whatever entry it held, and
     * the replacement is named after the live comparison's three projects, which need not be the
     * same. The report does not name it either: it prints the old label under {@code Based on:}
     * and the new one under {@code Container:} and leaves the caller to compare them. Saying it
     * here alone would make the dialog claim something the report never states, and stating it
     * honestly needs the entry NAME as a value - {@link com.ditrix.edt.mcp.server.utils.compare.MergeRulesDocument} keeps only the
     * composite {@code <file>!<entry>} label, and {@code !} is legal in both halves, so the name
     * cannot be recovered from it by splitting. That is a change to the document and to BOTH
     * texts, not a clause to add to one of them.
     *
     * @param file the absolute, normalised target that will be replaced
     * @param existingDecisions how many addressable decisions the file already holds
     * @param replaced how many of them this call writes over
     * @param requested how many decisions this call records
     * @param entryCarriedMetadata whether the zip entry read from carried a comment or an extra
     *            field, which the replacement does not carry
     * @return the preview
     */
    static ConsentPreview replacementPreview(Path file, int existingDecisions, int replaced,
        int requested, boolean entryCarriedMetadata, String entryAsRead, String entryToWrite)
    {
        // A rewrite may put the rules under a DIFFERENT entry name than the one they were read
        // from, and that changes which comparison can consume them - an address change the
        // operator must see BEFORE authorizing, not afterwards by diffing two report fields.
        // Compared through the READER's own normalization, which is what decides whether an
        // entry answers to an id at all: removeExtension drops the directory AND the extension,
        // so 'settings/A_B_C.xml' IS the entry 'A_B_C' - announcing that as a rename would be
        // false, exactly as the codec's own lookup test says. Comparing the raw values would
        // also fire on every ordinary rewrite, since one side carries the extension.
        // Compared as ADDRESSES (the reader's normalization), shown as NAMES: the operator reads
        // the entry that will exist in the archive, not the identifier the tool addresses it by.
        String readAddress = entryAsRead == null ? null : MergeRulesPaths.removeExtension(entryAsRead);
        String renameClause = readAddress != null && entryToWrite != null
            && !readAddress.equals(entryToWrite)
                ? " The rules also change address inside the archive: they were read from entry '" //$NON-NLS-1$
                    + entryAsRead + "' and will be written as '" //$NON-NLS-1$
                    + entryToWrite + MergeRulesCodec.XML_EXTENSION
                    + "', so a comparison looking for the old name will no longer find them." //$NON-NLS-1$
                : ""; //$NON-NLS-1$
        return new ConsentPreview("Replace merge-rules file", //$NON-NLS-1$
            "This replaces " + file + " with a new file. It carries " //$NON-NLS-1$ //$NON-NLS-2$
                + (existingDecisions - replaced) + " of the " + existingDecisions //$NON-NLS-1$
                + " decision(s) the file holds, plus its Properties, Correspondences and every " //$NON-NLS-1$
                + "section this tool does not interpret, and adds " + requested //$NON-NLS-1$
                + " decision(s) from this call, " + replaced //$NON-NLS-1$
                + " of which replace a rule the file holds. Lost: those " + replaced //$NON-NLS-1$
                + " previous rule(s), and the file object itself - its owner and access rights " //$NON-NLS-1$
                + "are not carried over." //$NON-NLS-1$
                + (entryCarriedMetadata
                    ? " Also lost: the merge-settings entry this write started from carried a zip " //$NON-NLS-1$
                        + "entry comment or an extra field, and that did not come across." //$NON-NLS-1$
                    : "") //$NON-NLS-1$
                + renameClause
                // A PROMISE, not a disclaimer: every number above was computed from the file as it
                // stood before this dialog opened, and the sentence says what happens if that
                // stops being true rather than warning that it might. See targetChangedRefusal.
                + " The file is described as it was read; if it changes before this dialog is " //$NON-NLS-1$
                + "answered, nothing is written.", //$NON-NLS-1$
            1, List.of(file.toString()));
    }
}
