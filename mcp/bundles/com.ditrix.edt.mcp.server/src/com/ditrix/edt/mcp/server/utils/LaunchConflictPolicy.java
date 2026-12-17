/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.List;
import java.util.Objects;
import java.util.Set;

import com.ditrix.edt.mcp.server.utils.LaunchDialogButtons.ConfirmAction;

/** Matching an infobase to a conflict policy. */
final class LaunchConflictPolicy
{
    private LaunchConflictPolicy() { }

    /**
     * The live form of {@link #decideFor(String, List)} — decides against the arms outstanding
     * right now.
     *
     * @param dialogBody the dialog message text (may be {@code null})
     * @return the decision, never {@code null}
     */
    static ConflictDecision decideFor(String dialogBody)
    {
        synchronized (LaunchUpdateDialogAutoConfirmer.LOCK)
        {
            return decideFor(dialogBody, LaunchUpdateDialogAutoConfirmer.CONFLICT_ARMS);
        }
    }

    /**
     * Pure decision (and test seam): which button answers a conflict dialog whose message is
     * {@code body}, given the outstanding {@code arms}?
     * <ul>
     *   <li>Arms that NAME an infobase the body mentions win: one distinct policy among them →
     *       that policy; two different ones for the same dialog → {@link
     *       ExternalInfobaseChangesPolicy#CANCEL} (a genuine conflict of intent);</li>
     *   <li>otherwise, if any arm named an infobase at all, the dialog is somebody else's →
     *       {@code null} (cancel, never a writing press);</li>
     *   <li>otherwise (no arm could resolve a name — e.g. a launch window around EDT's own
     *       delegate-performed update) attribution is impossible, so the unnamed arms decide. Such
     *       arms are degraded to {@link ExternalInfobaseChangesPolicy#CANCEL} when they are
     *       recorded ({@link #attributableAnswer}), so what they decide is always a decline.</li>
     * </ul>
     *
     * @param body the dialog message text (may be {@code null})
     * @param arms the outstanding arms (may be empty)
     * @return the policy to apply, or {@code null} when the dialog must be cancelled
     */
    static ExternalInfobaseChangesPolicy choosePolicyFor(String body, List<ConflictArm> arms)
    {
        return decideFor(body, arms).policy;
    }

    /**
     * Same decision as {@link #choosePolicyFor(String, List)}, but also reporting WHICH armed
     * infobase the dialog was attributed to ({@code null} when it could not be attributed).
     * The name correlates the outcome with the caller that owns it: a cancel is counted for
     * that infobase, so a concurrent update of another application never sees it as its own.
     *
     * @param body the dialog message text (may be {@code null})
     * @param arms the outstanding arms (may be empty)
     * @return the decision, never {@code null}
     */
    static ConflictDecision decideFor(String body, List<ConflictArm> arms)
    {
        if (arms == null || arms.isEmpty())
        {
            return new ConflictDecision(null, null);
        }
        return matchNamed(body, arms);
    }

    static ConflictDecision matchNamed(String body, List<ConflictArm> arms)
    {
        ExternalInfobaseChangesPolicy matched = null;
        String matchedName = null;
        boolean anyNamed = false;
        for (ConflictArm arm : arms)
        {
            if (arm.infobaseName == null)
            {
                continue;
            }
            anyNamed = true;
            if (body != null && LaunchDialogText.mentionsQuoted(body, arm.infobaseName))
            {
                if (matched != null && matched != arm.policy)
                {
                    // The SAME dialog is claimed by two callers wanting different answers.
                    return new ConflictDecision(ExternalInfobaseChangesPolicy.CANCEL, arm.infobaseName);
                }
                matched = arm.policy;
                matchedName = arm.infobaseName;
            }
        }
        if (matched != null)
        {
            return new ConflictDecision(matched, matchedName);
        }
        if (anyNamed)
        {
            // Named arms exist but none of them is about THIS dialog: not ours.
            return new ConflictDecision(null, null);
        }
        return unnamedPolicy(arms);
    }

    private static ConflictDecision unnamedPolicy(List<ConflictArm> arms)
    {
        ExternalInfobaseChangesPolicy unnamed = null;
        boolean unnamedAmbiguous = false;
        for (ConflictArm arm : arms)
        {
            if (unnamed != null && unnamed != arm.policy)
            {
                unnamedAmbiguous = true;
            }
            unnamed = unnamed == null ? arm.policy : unnamed;
        }
        return new ConflictDecision(
            unnamedAmbiguous ? ExternalInfobaseChangesPolicy.CANCEL : unnamed, null);
    }

    /**
     * The outcome of attributing a conflict dialog: which button to press ({@code null} = cancel
     * it) and which armed infobase it belongs to ({@code null} = could not be attributed).
     */
    static final class ConflictDecision
    {
        final ExternalInfobaseChangesPolicy policy;
        final String infobaseName;

        ConflictDecision(ExternalInfobaseChangesPolicy policy, String infobaseName)
        {
            this.policy = policy;
            this.infobaseName = infobaseName;
        }
    }

    /**
     * The answer an arm may actually give: without an infobase name nothing can be proven to be
     * ours, so a WRITING choice ({@code override} discards the infobase's external changes,
     * {@code import} rewrites the project sources) is degraded to {@code cancel}.
     *
     * <p>That keeps both failure modes closed at once: the modal is still answered, so an
     * unattended call cannot hang on it, and the answer cannot damage an update this caller does
     * not own. Such a cancel is reported as {@link LaunchUpdateDialogAutoConfirmer#CANCEL_REASON_NOT_ATTRIBUTED}, whose message
     * explains that the dialog could not be tied to this operation - repeating the same policy
     * would only degrade again - which is the honest outcome: the divergence was not resolved.
     *
     * @param infobaseName the name the caller could resolve (may be {@code null}/blank)
     * @param policy the policy the caller asked for, never {@code null}
     * @return the policy that may be applied
     */
    static ExternalInfobaseChangesPolicy attributableAnswer(String infobaseName,
        ExternalInfobaseChangesPolicy policy)
    {
        return trimToNull(infobaseName) == null ? ExternalInfobaseChangesPolicy.CANCEL : policy;
    }

    /** Trims to {@code null}: a blank infobase name is the same as "no name". */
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
     * One outstanding conflict-matcher arm: the policy plus the infobase it covers
     * ({@code null} when the caller could not resolve one). Value semantics, so a
     * {@code disarm} releases exactly one matching arm.
     */
    static final class ConflictArm
    {
        final String infobaseName;
        final ExternalInfobaseChangesPolicy policy;

        ConflictArm(String infobaseName, ExternalInfobaseChangesPolicy policy)
        {
            this.infobaseName = infobaseName;
            this.policy = policy;
        }

        @Override
        public boolean equals(Object other)
        {
            if (this == other)
            {
                return true;
            }
            if (!(other instanceof ConflictArm))
            {
                return false;
            }
            ConflictArm that = (ConflictArm)other;
            return policy == that.policy && Objects.equals(infobaseName, that.infobaseName);
        }

        @Override
        public int hashCode()
        {
            return Objects.hash(infobaseName, policy);
        }
    }

    /**
     * Pure decision (and test seam): how should a dialog this filter matched be
     * auto-completed? The update modal always completes via its default button.
     * The 1003 modal completes via the labelled keep-button when one was found;
     * when the label lookup fails (an unshipped locale, a reworded button) the
     * dialog is CANCELLED instead — cancelling aborts only the NEW launch and is
     * non-destructive, whereas the modal's default button would stop the
     * existing session.
     *
     * @param debugSessionDialog {@code true} when the dialog body matched the
     *            code-1003 "Debug session already exists" modal
     * @param keepButtonFound {@code true} when {@link LaunchDialogButtons#findKeepExistingButton}
     *            located the labelled keep-button (only meaningful for the 1003 modal)
     * @return the action that completes the dialog
     */
    static ConfirmAction chooseConfirmAction(boolean debugSessionDialog, boolean keepButtonFound)
    {
        if (!debugSessionDialog)
        {
            return ConfirmAction.PRESS_DEFAULT_BUTTON;
        }
        return keepButtonFound ? ConfirmAction.PRESS_KEEP_BUTTON : ConfirmAction.CANCEL_DIALOG;
    }

    /**
     * Pure decision (and test seam): how should EDT's external-changes conflict modal be
     * completed for the given policy?
     * <ul>
     *   <li>{@link ExternalInfobaseChangesPolicy#CANCEL} (or a {@code null} policy, i.e. a dialog
     *       that could not be attributed) → {@link ConfirmAction#CANCEL_DIALOG}: nothing is written
     *       on either side and the update call fails with an actionable error instead of
     *       hanging;</li>
     *   <li>{@code OVERRIDE}/{@code IMPORT} → {@link ConfirmAction#PRESS_POLICY_BUTTON} when
     *       the labelled button was located, else {@code CANCEL_DIALOG} — the modal's
     *       DEFAULT button is "Import" (it rewrites the project sources), so a label miss
     *       must never fall through to it.</li>
     * </ul>
     *
     * @param policy the policy this arm selected (may be {@code null})
     * @param policyButtonFound {@code true} when the policy's labelled button was located
     * @return the action that completes the conflict modal
     */
    static ConfirmAction chooseConflictAction(ExternalInfobaseChangesPolicy policy, boolean policyButtonFound)
    {
        if (policy == null || policy == ExternalInfobaseChangesPolicy.CANCEL || !policyButtonFound)
        {
            return ConfirmAction.CANCEL_DIALOG;
        }
        return ConfirmAction.PRESS_POLICY_BUTTON;
    }

    /**
     * Returns the localized button labels that carry out the given policy on EDT's
     * external-changes conflict modal, or {@code null} when the policy presses no button
     * ({@link ExternalInfobaseChangesPolicy#CANCEL} cancels the dialog instead).
     *
     * @param policy the policy (may be {@code null})
     * @return the labels to match, or {@code null}
     */
    static Set<String> conflictButtonLabels(ExternalInfobaseChangesPolicy policy)
    {
        if (policy == ExternalInfobaseChangesPolicy.OVERRIDE)
        {
            return LaunchDialogTitles.CONFLICT_OVERRIDE_BUTTONS;
        }
        if (policy == ExternalInfobaseChangesPolicy.IMPORT)
        {
            return LaunchDialogTitles.CONFLICT_IMPORT_BUTTONS;
        }
        return null; // NOSONAR null = policy presses no button, distinct from no label found
    }
}
