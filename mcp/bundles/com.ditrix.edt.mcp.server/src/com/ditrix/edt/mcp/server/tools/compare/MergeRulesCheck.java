/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import static com.ditrix.edt.mcp.server.tools.compare.MergeRulePaths.unresolvedAbsentSpellingRefusal;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRuleValidation.decisionPaths;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRuleValidation.firstRefusedDecision;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesArguments.isSet;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesFiles.describe;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.KEY_COMPARISON_ID;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.compare.MergeRuleDecisions.RequestedDecision;
import com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.MergeRuleAuthority;
import com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.MergeRuleAuthoritySupplier;
import com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.RuleSnapshot;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesDocument;

/** Outcome of checking one document against a live comparison, including its zip address. */
final class MergeRulesCheck
{
    private final boolean zipped;
    private final List<RequestedDecision> requested;
    private Optional<MergeRuleAuthority> comparison = Optional.empty();
    private boolean validated;
    private String zipEntryId;

    MergeRulesCheck(boolean zipped, List<RequestedDecision> requested)
    {
        this.zipped = zipped;
        this.requested = requested;
    }

    Optional<MergeRuleAuthority> comparison()
    {
        return comparison;
    }

    boolean validated()
    {
        return validated;
    }

    String zipEntryId()
    {
        return zipEntryId;
    }

    String validate(String comparisonId, Set<List<String>> requestedPaths,
        MergeRulesDocument document, MergeRuleAuthoritySupplier authoritySupplier)
    {
        // The same reading as basedOn above: a blank comparisonId is refused in execute(), so
        // presence is the honest question here. Read as isSet, a blank id meant "no id given",
        // which is the OTHER mode - author against whatever is running, and say NOT VALIDATED.
        boolean idGiven = comparisonId != null;
        // The two halves of what a live comparison gives this write, kept apart on purpose. The
        // ADDRESS is a fact about which projects the comparison runs over, and it is known the
        // moment the session answers at all; VALIDATION additionally needs the tree to be
        // readable. They used to be one: the entry name was computed only on the path that had
        // already proved the tree finished, so an unfinished comparison lost the address with it
        // and a zip write was refused as if no comparison existed - while the very comparison the
        // refusal told the caller to start was the one holding EDT's single slot.
        //
        // ONE snapshot for the WHOLE document, and that is what makes the report true. The tree's
        // readiness and the rules of each decision used to be read in SEPARATE boundaries - the
        // readiness once, then one boundary per decision - so a file carrying several decisions
        // could be accepted against a mixture of an old tree, a half-rebuilt one and a new one
        // while the report said every decision had been checked against the comparison. A rule
        // accepted against a stale node is one the finished comparison can refuse.
        String refusal;
        try
        {
            comparison = authoritySupplier.authority(idGiven ? comparisonId : null);
            MergeRuleAuthority authority = comparison.orElse(null);
            RuleSnapshot snapshot = authority != null
                ? authority.rulesFor(decisionPaths(document)) : RuleSnapshot.unreadable();
            validated = snapshot.checked();
            refusal = validated && authority != null ? firstRefusedDecision(authority.comparisonId(),
                snapshot, document, requestedPaths) : null;
        }
        catch (RuntimeException e)
        {
            // The comparison answered with a FAILURE rather than with an answer. That is neither
            // "this rule is illegal" nor "the rules were checked", so nothing is written and the
            // failure is named: writing anyway would report an unchecked file as a checked one,
            // and refusing the rule would attribute a verdict to a comparison that gave none.
            Log.error("Could not validate merge rules against a live comparison", e); //$NON-NLS-1$
            // The way out is stated WITHOUT sending the caller to drop comparisonId. That advice
            // used to end this sentence, and it is a no-op for the caller who never named one -
            // the branch this refusal now also reaches, since the production supplier stopped
            // swallowing its own failures. Worse, it is misleading for the caller who did: while a
            // comparison is running and failing, dropping the id lands on the SAME comparison and
            // fails the same way. Authoring from names is what happens when nothing answers at
            // all, and that is not a mode a parameter can be dropped to enter.
            //
            // NOT VALIDATED is named as the TWO states it actually covers. The sentence used to
            // end by naming only the state where nothing answers: the other one is a comparison
            // that answers while its tree cannot be read, and that is the state this very branch
            // sits next to - so the refusal was denying the existence of its own neighbour.
            return ToolResult.error("Could not check the decisions against " //$NON-NLS-1$
                + (idGiven ? "comparison '" + comparisonId + "'" : "the running comparison") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + ": " + describe(e) + ". Nothing was written - the rules were neither checked nor " //$NON-NLS-1$ //$NON-NLS-2$
                + "found illegal, so nothing about the file has to be undone. Retry once the " //$NON-NLS-1$
                + "comparison answers; get_comparison_node says whether its tree can be read. " //$NON-NLS-1$
                + "Dropping " + KEY_COMPARISON_ID + " does not author the file from names " //$NON-NLS-1$ //$NON-NLS-2$
                + "instead: with no id this tool resolves whichever comparison is RUNNING and " //$NON-NLS-1$
                + "is checked against that one. A NOT VALIDATED report is written in two " //$NON-NLS-1$
                + "states - when nothing answered at all, and when a comparison answered while " //$NON-NLS-1$
                + "its tree could not be read.").toJson(); //$NON-NLS-1$
        }
        finally
        {
            // The authority is held for the WHOLE pass and released the moment the pass is over -
            // on the refusal path, on the failure path and on the way to the write alike. What it
            // holds is a lease on the comparison session (see MergeRuleAuthority#close), and a
            // lease outliving its read would keep a finished comparison out of the idle sweep's
            // reach for as long as the server runs. Everything the report still needs from it -
            // the comparison id - is a value it already carries.
            comparison.ifPresent(MergeRuleAuthority::close);
        }
        return validationRefusal(comparisonId, idGiven, refusal);
    }

    private String validationRefusal(String comparisonId, boolean idGiven, String refusal)
    {
        // Kept as a plain value, exactly as the comparison id is: the write happens after the pass
        // has been given back, and a zip's entry name has to survive that. The getter is reached
        // AFTER close(), which is safe by construction rather than by luck - it answers a final
        // String captured while the lease was held, and close() releases the lease, not the value.
        // Asked only when the target IS a zip: an xml file carries no address, so there is nothing
        // about a comparison it could need. Taken from the comparison that ANSWERED, not from the
        // one that validated - an unfinished tree still names its own projects.
        zipEntryId =
            zipped ? comparison.map(MergeRuleAuthority::mergeRulesEntryId).orElse(null) : null;
        if (idGiven && comparison.isPresent() && !validated)
        {
            // The caller asked for validation against a comparison that IS there and cannot give a
            // verdict. Said as itself rather than as "nothing answered for that id": the id is
            // right, the comparison is registered, and the only thing missing is a readable tree -
            // a state that ends by itself, so the action is to wait rather than to hunt for
            // another id. Nothing is written, because a validated write is what was asked for.
            return ToolResult.error("Cannot validate against comparison '" + comparisonId //$NON-NLS-1$
                + "': it is registered, but its tree could not be read - either it is still being " //$NON-NLS-1$
                + "built, or EDT's comparison service did not answer for it. An unfinished tree " //$NON-NLS-1$
                + "cannot tell 'not compared yet' from 'not in this comparison', so it is never " //$NON-NLS-1$
                + "used to refuse a rule. get_comparison_node shows whether the tree is still " //$NON-NLS-1$
                + "building; re-send this write once it is finished. Or omit " + KEY_COMPARISON_ID //$NON-NLS-1$
                + " to write without validation - which is NOT authoring from names alone: with " //$NON-NLS-1$
                + "no id this tool resolves whichever comparison is RUNNING, so the report names " //$NON-NLS-1$
                + "the comparison that answered and says its rules were NOT validated, and a '" //$NON-NLS-1$
                + MergeRulesCodec.ZIP_EXTENSION
                + "' target still gets that comparison's own entry name.").toJson(); //$NON-NLS-1$
        }
        if (idGiven && comparison.isEmpty())
        {
            // Names what was observed - that nothing answered for this id - without picking a
            // cause. In particular it does NOT say "no comparison is running" and does NOT send
            // the caller to start one: EDT runs a single comparison per instance, so if another
            // comparison holds the slot, starting one is refused. The branch above covers the
            // comparison that IS registered and merely unreadable, so this one no longer has to
            // hedge between the two.
            return ToolResult.error("Cannot validate against comparison '" + comparisonId //$NON-NLS-1$
                + "': nothing answered for it, so nothing is registered under that id any more. " //$NON-NLS-1$
                + "The id is the one compare_configurations returned; get_comparison_node says " //$NON-NLS-1$
                + "whether a comparison under that id can still be read. Or omit " //$NON-NLS-1$
                + KEY_COMPARISON_ID
                + " to write without validation - which is not necessarily authoring from names " //$NON-NLS-1$
                + "alone: with no id this tool resolves whichever comparison is RUNNING, which " //$NON-NLS-1$
                + "may be a different one. Either way the report says the rules were NOT " //$NON-NLS-1$
                + "validated, and it names the comparison when one answered.").toJson(); //$NON-NLS-1$
        }
        if (zipped && !isSet(zipEntryId))
        {
            // The one case this tool will not author from names. Every other unvalidated write
            // still produces a file the platform reads; a zip whose entry is named anything but
            // the launching comparison's own triple is SKIPPED by EDT with a log warning and the
            // launch proceeds with no decisions at all - so a guessed name would hand back a file
            // reported as written that can never apply. There is nothing to say in a caveat
            // either, because the failure is silent on the platform's side.
            return ToolResult.error("Nothing was written: a '" + MergeRulesCodec.ZIP_EXTENSION //$NON-NLS-1$
                + "' merge-rules file carries an entry named after the comparison's three " //$NON-NLS-1$
                + "PROJECT names - EDT restores that entry and IGNORES an archive whose ENTRY is " //$NON-NLS-1$
                + "named anything else, applying nothing and reporting nothing; the name of the " //$NON-NLS-1$
                + "FILE itself is yours to choose - and no comparison answered here, so the " //$NON-NLS-1$
                + "entry name cannot be known. Start the comparison with compare_configurations " //$NON-NLS-1$
                + "and re-send this write; naming it with " + KEY_COMPARISON_ID //$NON-NLS-1$
                + " also asks for the rules to be checked, which needs its tree to have " //$NON-NLS-1$
                + "FINISHED. Or write '" + MergeRulesCodec.XML_EXTENSION //$NON-NLS-1$
                + "' instead - which needs no comparison, and which EDT 2026.1 reads directly " //$NON-NLS-1$
                + "while EDT 2026.2 does not read it at all.") //$NON-NLS-1$
                .toJson();
        }
        return checkUnvalidated(refusal);
    }

    private String checkUnvalidated(String refusal)
    {
        if (!validated)
        {
            // Asked here and not at the parse, because until this point it was not known whether
            // anything would be in a position to answer it. A validated write has had every key
            // looked up in the comparison, which settles the one spelling a key cannot settle by
            // itself; unvalidated, nothing can, and the refusal says so rather than choosing.
            String unresolved = unresolvedAbsentSpellingRefusal(requested, comparison.isPresent());
            if (unresolved != null)
            {
                return unresolved;
            }
        }
        return refusal;
    }
}
