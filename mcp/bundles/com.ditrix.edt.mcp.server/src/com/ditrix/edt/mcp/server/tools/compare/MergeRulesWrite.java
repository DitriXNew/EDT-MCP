/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesConsent.replacementPreview;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesContainer.sidecarEntriesRefusal;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesReport.fullPathOf;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesReport.renderWrite;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.KEY_BASED_ON;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.KEY_FILE_PATH;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.MODE_READ;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.NAME;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.compare.MergeRuleDecisions.RequestedDecision;
import com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.ConsentRequester;
import com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.MergeRuleAuthoritySupplier;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec.MergeRulesFormatException;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesDocument;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesPaths;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesWriter;
import com.google.gson.JsonObject;

/** One write request. A fresh instance is created for every validated target path. */
final class MergeRulesWrite
{
    private final Path file;
    private final MergeRuleAuthoritySupplier authoritySupplier;
    private final ConsentRequester consentRequester;
    private final boolean zipped;
    private MergeRulesCodec.Target targetPolicy = MergeRulesCodec.Target.MUST_NOT_EXIST;
    private BasicFileAttributes targetAsRead;
    private String targetDigestAsRead;
    // Separate from the content digest, and only for an archive: the content digest binds
    // the RULES, this one binds everything around them - the entry name and metadata, the
    // archive comment, the entries beside it, every structural detail this code does not
    // model. One value could not do both, because only one of them can be window-free.
    private String targetArchiveDigestAsRead;
    private MergeRulesDocument document;
    private int existingDecisions;
    private final List<RequestedDecision> requested = new ArrayList<>();
    private int replaced;
    private final MergeRulesCheck check;

    MergeRulesWrite(Path file, MergeRuleAuthoritySupplier authoritySupplier, ConsentRequester consentRequester)
    {
        this.file = file;
        this.authoritySupplier = authoritySupplier;
        this.consentRequester = consentRequester;
        this.zipped = MergeRulesPaths.isZip(file);
        this.check = new MergeRulesCheck(zipped, requested);
    }

    /**
     * Everything from "is a file already there" to the write itself, with this process holding the
     * target path against every other call in it.
     *
     * <h2>What the mutex is FOR</h2>
     * A same-path rewrite is a READ-MODIFY-REPLACE: the document is read from {@code basedOn},
     * this call's decisions are applied to it in memory, and the result REPLACES the target - what
     * sits on the path afterwards is a NEW file object, not the one that was read. Two calls
     * that name the same existing file as both {@code filePath} and {@code basedOn} are a case the
     * reservation cannot cover - the reservation refuses a target that must NOT exist, and here
     * the file exists legitimately. Unserialised, both read the SAME old document, both pass the
     * guard, and each writes its own additions over the other's: the first call's decisions
     * disappear and the second call's report says everything was recorded. That is the report
     * claiming more than happened, which this tool refuses everywhere else.
     * <p>
     * <b>Held across the whole sequence, including the validation.</b> Releasing it after the read
     * would restore the race exactly: what has to be indivisible is not the read and not the
     * write, but the interval between them.
     *
     * <h2>What it does NOT guarantee</h2>
     * <ul>
     * <li><b>Nothing across processes - that is {@code targetChangedRefusal}'s job, not the
     * mutex's.</b> It is a lock in this JVM only, so another EDT, an editor or a person with a
     * text editor can still write the file between this read and this write; what keeps such a
     * write from being LOST is the identity check taken after consent, which refuses when the
     * target is no longer the file that was read. What is left afterwards is the interval that
     * check cannot cover - the document is serialised, staged in a temporary and then moved - and
     * it is WIDER than the residual the reservation accepts on the neighbouring branch, whose own
     * check sits immediately before the move; closing that difference means asking the question
     * inside the codec, which is a new {@code write} signature rather than a line here.</li>
     * <li><b>Nothing across spellings.</b> The key is the absolute, normalised path, so the same
     * file reached through a symbolic link, a junction, or - on a case-insensitive filesystem - a
     * different case is a DIFFERENT key and is not serialised against this one. Widening the key
     * to the file's real identity is a filesystem question ({@code Files.isSameFile}) that cannot
     * be asked of a path that does not exist yet, which is the ordinary case for a fresh write.</li>
     * <li><b>It is not a file lock.</b> Nothing here prevents anyone reading the file, and no
     * lock survives this call.</li>
     * </ul>
     *
     * @param base the absolute, normalised starting point, or {@code null} for a fresh document
     * @param basedOn the {@code basedOn} argument exactly as it arrived, for the report
     * @param comparisonId the live comparison to validate against, or {@code null}
     * @param rawDecisions the decisions as sent
     * @param limit the cap on reported rows
     * @return the report, or the refusal
     */
    String writeUnderMutex(Path base, String basedOn, String comparisonId,
        List<JsonObject> rawDecisions, int limit)
    {
        String refusal = inspectTarget(base);
        if (refusal == null)
        {
            refusal = readBase(base);
        }
        if (refusal == null)
        {
            refusal = verifyArchive();
        }
        if (refusal == null)
        {
            refusal = MergeRuleDecisions.parse(rawDecisions, requested);
        }
        if (refusal == null)
        {
            refusal = check.validate(comparisonId, applyDecisions(), document, authoritySupplier);
        }
        if (refusal == null)
        {
            refusal = confirmReplacement();
        }
        return refusal == null ? save(basedOn, limit) : refusal;
    }

    private String inspectTarget(Path base)
    {
        // The guard is on WHICH file is about to be replaced, not on whether a starting point was
        // named: 'basedOn' one file and writing over ANOTHER discards the target's decisions just
        // as completely as writing over it with a fresh document, and the report would then name
        // only the decisions that were carried in.
        // Decided HERE, where the guard is, and carried to the write as the write's own
        // instruction rather than re-derived there. The guard answers WHETHER a replacement is
        // allowed; the codec is what makes that answer take effect in ONE filesystem step. Split
        // the two - an exists() check here, an unconditional replacing move there - and two
        // concurrent writes to a path that started out free both pass this guard and both perform
        // that move, so the second silently destroys the decisions the first had just recorded.
        if (Files.exists(file))
        {
            if (!MergeRulesFiles.isSameFile(file, base))
            {
                String startedElsewhere = base == null ? "" //$NON-NLS-1$
                    : " (" + KEY_BASED_ON + " names a DIFFERENT file, " + base //$NON-NLS-1$ //$NON-NLS-2$
                        + ", whose decisions would be written over the ones already there)"; //$NON-NLS-1$
                return ToolResult.error("A file already exists at " + file + startedElsewhere //$NON-NLS-1$
                    + " and would be replaced, discarding the decisions it holds. Either pass " //$NON-NLS-1$
                    + KEY_BASED_ON + " with the SAME path, " + file //$NON-NLS-1$
                    + ", to carry its decisions into the replacement, or choose another " //$NON-NLS-1$
                    + KEY_FILE_PATH + ".").toJson(); //$NON-NLS-1$
            }
            String detached = MergeRulesFiles.separateNameRefusal(file, base);
            if (detached != null)
            {
                return detached;
            }
            // Taken BEFORE the document is read, and the order is the whole point: a change
            // between this line and the read costs a REFUSAL, which is cheap, while the opposite
            // order would let a change made between the read and the snapshot pass as
            // "unchanged", which is the loss. Following symbolic links - readAttributes' default
            // - is what matches the rest of this path: the Files.exists above follows too, and
            // the codec resolves the link and replaces the file behind it.
            try
            {
                targetAsRead = Files.readAttributes(file, BasicFileAttributes.class);
            }
            catch (IOException e)
            {
                return ToolResult.error("Nothing was written: what is on " + file //$NON-NLS-1$
                    + " could not be read (" + MergeRulesFiles.describe(e) //$NON-NLS-1$
                    + "), so this call could not later show that the file it replaces is the " //$NON-NLS-1$
                    + "file it read. Check the path and re-send the write.").toJson(); //$NON-NLS-1$
            }
            targetPolicy = MergeRulesCodec.Target.MAY_BE_REPLACED;
        }

        return null;
    }

    private String readBase(Path base)
    {
        if (base != null)
        {
            try
            {
                document = MergeRulesCodec.read(base);
            }
            catch (MergeRulesFormatException e)
            {
                return ToolResult.error(e.getMessage()).toJson();
            }
            catch (IOException e)
            {
                return ToolResult.error("Could not read " + KEY_BASED_ON + " " + base + ": " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + MergeRulesFiles.describe(e)).toJson();
            }
        }
        else
        {
            document = MergeRulesDocument.empty();
        }
        return verifyBase(base);
    }

    private String verifyBase(Path base)
    {
        // The target's content digest, for the residue the attributes cannot see: a replacement of
        // the same length that preserves or restores both instants.
        if (targetAsRead != null)
        {
            if (MergeRulesVerification.isSameTarget(base, file))
            {
                // The codec's own digest of the very bytes it parsed. Reopening the path here
                // instead would leave a window: a writer that replaced the archive between the
                // parse and the digest would be snapshotted as the NEW file while this call
                // still held the OLD rules, and the confirm point would then wave through a
                // write that discards it. Off the parsed bytes there is no such instant.
                targetDigestAsRead = document.source().sourceDigest();
            }
            else if (targetPolicy == MergeRulesCodec.Target.MAY_BE_REPLACED)
            {
                // The replacement was authorized a few lines above by "basedOn and filePath are the SAME file", and that
                // answer has just changed - a symlink retargeted under this call is the way it
                // happens. Taking the new answer would fingerprint the file now addressed while
                // the document still came from the old one, and write one file's decisions over
                // another. The authorization is what stops holding, so the call stops.
                return ToolResult.error("Nothing was written: " + file + " and " + KEY_BASED_ON //$NON-NLS-1$ //$NON-NLS-2$
                    + " '" + base //$NON-NLS-1$
                    + "' named the same file when this call authorized the replacement and no " //$NON-NLS-1$
                    + "longer do, so what is on that path now is not what this write was " //$NON-NLS-1$
                    + "authorized to replace. Read the path again with mode '" + MODE_READ //$NON-NLS-1$
                    + "' and re-send the write against it.").toJson(); //$NON-NLS-1$
            }
            else
            {
                // Reached only when there is nothing on the path to replace - a fresh file, or
                // one written beside its base. An EXISTING target that is not the base was
                // already refused above, and one that STOPPED being the base is refused in the
                // branch before this. Read it the way the parser WOULD - bounded, and for an
                // archive the settings entry instead of the whole file - so the confirm point
                // compares like with like. Unreadable or unparseable leaves the digest null,
                // and the attribute check stands alone.
                try
                {
                    targetDigestAsRead = MergeRulesCodec.read(file).source().sourceDigest();
                }
                catch (IOException | MergeRulesFormatException notComparable) // NOSONAR: see above
                {
                    targetDigestAsRead = null;
                }
            }
        }
        existingDecisions = document.rules().decisions().size();
        // Asked the moment the starting document is in hand, and BEFORE a single decision is
        // parsed: nothing below this line may run for a write that is not going to happen.
        return sidecarEntriesRefusal(file, targetPolicy, document);
    }

    private String verifyArchive()
    {
        // AFTER the sidecar refusal, and that order is the point: this streams the whole
        // archive, and a container that can never reach consent must not pay for a read of a
        // multi-gigabyte neighbour first. Everything above it is bounded.
        if (targetAsRead != null && zipped)
        {
            // BEFORE the stream, and cheap: an archive replaced since the attributes were read
            // is refused here rather than hashed. Without it the bounded refusal above could be
            // undone by an atomic replacement - the clean archive swapped for one carrying a
            // multi-gigabyte neighbour - and this thread would stream all of it, holding the
            // path mutex, only for the re-check below to reject the result.
            String grew = MergeRulesVerification.sizeChangedRefusal(file, targetAsRead);
            if (grew != null)
            {
                return grew;
            }
            targetArchiveDigestAsRead = MergeRulesVerification.wholeFileDigest(file, targetAsRead.size());
            if (targetArchiveDigestAsRead == null)
            {
                // Fail CLOSED. The alternative is a rewrite guarded by size and timestamps
                // alone - exactly the residue the digest exists for - and the caller cannot
                // see that its protection quietly dropped to that.
                return ToolResult.error("Nothing was written: " + file //$NON-NLS-1$
                    + " could not be read to fingerprint it, so this call cannot tell later " //$NON-NLS-1$
                    + "whether the archive changed under it. Retry once the file is readable.") //$NON-NLS-1$
                    .toJson();
            }
            // The hash is one read and the bounded checks above it were another, so a writer
            // could have slipped between them - adding the very sidecar the refusal exists for,
            // and having it destroyed by a write that never saw it. Re-running those checks
            // against the hashed file closes the window from the other side: a change inside it
            // is either seen HERE, or it happened after the hash and the confirm point sees it.
            String moved = MergeRulesVerification.archiveStillTheOneHashed(file, targetPolicy, targetDigestAsRead,
                document.source().sourceEntry(), document.source().readEntryCarriedMetadata());
            if (moved != null)
            {
                return moved;
            }
        }
        return null;
    }

    private Set<List<String>> applyDecisions()
    {
        // Applied to the IN-MEMORY document first, so that what gets checked below is the
        // document that would be written - not just the decisions this call happens to carry.
        // Nothing reaches the disk until every check passes; the write is the last statement of
        // this method.
        Set<List<String>> requestedPaths = new HashSet<>();
        for (RequestedDecision decision : requested)
        {
            if (document.rules().mergeRuleAt(decision.path).isPresent())
            {
                replaced++;
            }
            document.rules().setMergeRule(decision.path, decision.rule);
            requestedPaths.add(fullPathOf(decision.path));
        }
        return requestedPaths;
    }

    private String confirmReplacement()
    {
        // Destructive-operation consent: the LAST check before the file on the path is replaced,
        // after every refusal above, so the human is never asked to authorize a write that was
        // going to be refused anyway. Only the SAME-PATH rewrite is gated, because it is the only
        // write here that destroys something: a write to a free path adds a file, which is why
        // import_configuration_from_xml is not destructive and write_module_source is not gated.
        // The preview costs no new work - existingDecisions, replaced and requested are already
        // computed for the report. Holding the path mutex across the dialog is deliberate: a
        // second rewrite of the same path must wait and re-read, not race this one.
        if (targetPolicy == MergeRulesCodec.Target.MAY_BE_REPLACED)
        {
            DestructiveConsentGate.ConsentDecision decision = consentRequester.request(NAME,
                replacementPreview(file, existingDecisions, replaced, requested.size(),
                    document.source().readEntryCarriedMetadata(), document.source().sourceEntry(), check.zipEntryId()));
            if (decision != DestructiveConsentGate.ConsentDecision.ALLOW)
            {
                return ToolResult.error(DestructiveConsentGate.consentDeniedMessage(decision, NAME))
                    .toJson();
            }
            // UNCONDITIONALLY, not only when the gate actually stopped to ask: the level that
            // answers without a prompt still leaves the whole interval above - the read, the
            // parse, the comparison's BM read - for a foreign writer to land in, and a check that
            // ran only at the Ask level would guard the slow path and leave the fast one open.
            String changed = MergeRulesVerification.targetChangedRefusal(file, targetAsRead, targetDigestAsRead,
                targetArchiveDigestAsRead);
            if (changed != null)
            {
                return changed;
            }
        }
        return null;
    }

    private String save(String basedOn, int limit)
    {
        try
        {
            if (check.zipEntryId() == null)
            {
                MergeRulesWriter.write(file, document, targetPolicy, targetAsRead,
                    MergeRulesVerification.stillTheTargetThisCallVerified(file, targetAsRead, targetDigestAsRead,
                        targetArchiveDigestAsRead));
            }
            else
            {
                MergeRulesWriter.writeZip(file, document, targetPolicy, check.zipEntryId(), targetAsRead,
                    MergeRulesVerification.stillTheTargetThisCallVerified(file, targetAsRead, targetDigestAsRead,
                        targetArchiveDigestAsRead));
            }
        }
        catch (FileAlreadyExistsException e)
        {
            if (targetPolicy != MergeRulesCodec.Target.MUST_NOT_EXIST)
            {
                // Not the reservation, then, but some other name the write collided with - the
                // temporary, say. Only the reservation entitles this call to say a rules file
                // got there first, and describing an unrelated collision that way would name a
                // cause nobody observed.
                return ToolResult.error("Could not write the merge-rules file " + file + ": " //$NON-NLS-1$ //$NON-NLS-2$
                    + MergeRulesFiles.describe(e)).toJson();
            }
            // The path was free when this call checked it and is not free any more: another write
            // claimed it in between. Reported as its own refusal rather than as a generic I/O
            // failure, because it means the same thing the guard above means - a file with
            // decisions in it would be replaced - and the way out is the same one.
            return ToolResult.error("Nothing was written: a file appeared at " + file //$NON-NLS-1$
                + " while this call was preparing its decisions, so writing now would discard " //$NON-NLS-1$
                + "the decisions it holds. Read it with mode '" + MODE_READ //$NON-NLS-1$
                + "' and, if you still want to update it, re-send this write with " + KEY_BASED_ON //$NON-NLS-1$
                + "='" + file + "'.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        catch (IOException e)
        {
            return ToolResult.error("Could not write the merge-rules file " + file + ": " //$NON-NLS-1$ //$NON-NLS-2$
                + MergeRulesFiles.describe(e)).toJson();
        }
        return renderWrite(file, basedOn, existingDecisions, requested, replaced, check.comparison(), check.validated(),
            document, limit, check.zipEntryId());
    }

}
