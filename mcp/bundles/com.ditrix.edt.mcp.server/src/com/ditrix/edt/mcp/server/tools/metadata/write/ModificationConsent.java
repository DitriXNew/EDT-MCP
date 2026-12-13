/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PreparedChange;

import java.util.List;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.ConsentDecision;

/** Orders validation, consent and the last base-value check before a destructive edit. */
public final class ModificationConsent
{
    private final ModifyMetadataService.ConsentRequester consentRequester;

    public ModificationConsent(ModifyMetadataService.ConsentRequester consentRequester)
    {
        this.consentRequester = consentRequester;
    }

    /**
     * THE single point where a destructive FORM RETYPE is authorized, and the only place that decides
     * the ORDER of the three steps: the deterministic pre-check runs FIRST, the gate is asked only when
     * the write could actually be applied, and the write runs only on ALLOW. A retype the tool is going
     * to refuse anyway (columns that would be stranded, a main table that does not resolve) must never
     * raise a destructive dialog, because a denial or a timeout would come back INSTEAD of the
     * actionable validation error (issue #295 review).
     *
     * @param preview what the user is being asked to authorize, built AFTER the pre-check ran: the
     *            request alone cannot say which of the two losses is actually at stake, and a
     *            dialog that names a loss that will not happen teaches the reader to ignore it
     * @param preflight the deterministic pre-check, run BEFORE any prompt: a ready JSON error refuses
     *            the write with no prompt at all, {@code ""} means nothing destructive happens (write
     *            without asking), {@code null} means a real retype - ask
     * @param write the mutation, invoked only when the pre-check passed and consent was granted
     * @return the mutation's result, the pre-check's refusal, or the consent refusal
     */
    public String gateFormRetype(java.util.function.Supplier<ConsentPreview> preview,
        java.util.function.Supplier<String> preflight, java.util.function.Supplier<String> write)
    {
        String verdict = preflight.get();
        if (verdict != null && !verdict.isEmpty())
        {
            // A deterministic refusal: the write can never be applied, so nothing is asked.
            return verdict;
        }
        if (verdict == null)
        {
            ConsentDecision decision = consentRequester.request(ModifyMetadataService.TOOL_NAME, preview.get());
            if (decision != ConsentDecision.ALLOW)
            {
                return ToolResult.error(
                    DestructiveConsentGate.consentDeniedMessage(decision, ModifyMetadataService.TOOL_NAME)).toJson();
            }
        }
        return write.get();
    }

    /**
     * Runs the destructive-consent gate for a modify BEFORE the mutation, but ONLY when at least one
     * prepared change RETYPES data (a {@code TYPE_DESCRIPTION} / form {@code valueType} set): retyping an
     * attribute can drop stored values on the next database update, so it is the destructive case a plain
     * property edit is not. A benign change list skips the gate entirely (no prompt, byte-identical path).
     *
     * <p>The gate itself decides whether to block on a UI dialog (env / headless / preference-driven — see
     * {@link DestructiveConsentGate}); this method just supplies the object FQN + the retyped features as
     * the preview. Returns a ready JSON error when the human REJECTS, or when nobody answers within the
     * gate's bounded wait (TIMEOUT — see {@link DestructiveConsentGate#consentDeniedMessage}) - the
     * caller returns it and mutates NOTHING - or {@code null} to proceed.</p>
     */
    private String consentForTypeChanges(String normFqn, List<PreparedChange> changes)
    {
        ConsentPreview preview = PropertyChangePlan.typeChangePreview(normFqn, changes);
        if (preview == null)
        {
            return null;
        }
        ConsentDecision consentDecision = consentRequester.request(ModifyMetadataService.TOOL_NAME, preview);
        if (consentDecision != ConsentDecision.ALLOW)
        {
            return ToolResult.error(DestructiveConsentGate.consentDeniedMessage(consentDecision, ModifyMetadataService.TOOL_NAME)).toJson();
        }
        return null;
    }

    /**
     * The last step before the write transaction of the generic path: the consent gate
     * ({@link #consentForTypeChanges}), then - once the call may go on - the base value each routed write of an
     * adopted object was planned from is read again ({@link AdoptedPropertyRouter.Routing#baseChangedRefusal}):
     * the gate can hold the call, and the base configuration is another project, edited independently. In this
     * order, so a denied call reads nothing and the base is read as late as it can be. Package-visible: a test
     * pins the order and the refusal (issues #709 / #710).
     *
     * @param normFqn the FQN the call addresses
     * @param changes the routed batch
     * @param routing its routing
     * @return a ready JSON error - the consent refusal, or a changed base - or {@code null} to write
     */
    public String consentThenBaseCheck(String normFqn, List<PreparedChange> changes, AdoptedPropertyRouter.Routing routing)
    {
        String consentErr = consentForTypeChanges(normFqn, changes);
        if (consentErr != null)
        {
            return consentErr;
        }
        return routing.baseChangedRefusal();
    }
}
