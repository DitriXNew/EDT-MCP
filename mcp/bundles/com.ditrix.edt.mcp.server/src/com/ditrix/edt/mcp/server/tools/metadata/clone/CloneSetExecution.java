/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import static com.ditrix.edt.mcp.server.tools.impl.CloneMetadataSetTool.NAME;

import java.util.List;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Preview;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Request;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Setup;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.CloneCallEvidence;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.ConsentDecision;
import com.ditrix.edt.mcp.server.utils.MetadataCloneEditors;
import com.ditrix.edt.mcp.server.utils.WriteScope;

final class CloneSetExecution
{
    private CloneSetExecution() { }

    static String run(Setup s, String projectName, String targetName, Request request,
        CloneCallEvidence evidence)
    {
        if (CloneTemplateSet.address(request.fqns().get(0)))
        {
            // The request check allows owned templates only as the whole set.
            return CloneTemplateSet.run(s, projectName, targetName, request, evidence);
        }
        MetadataCloneEditors.requireClean(s.source());
        MetadataCloneEditors.requireClean(s.target());
        Preview preview;
        try
        {
            preview = BmTransactions.read(s.model(), NAME + ": preview", (tx, monitor) -> CloneSetCapture.preview(
                tx, s, projectName, targetName, request));
        }
        catch (RuntimeException e)
        {
            return CloneSetProblems.previewError(e);
        }
        if (!request.confirm())
        {
            WriteScope.recordNothingQueued();
            return preview.result();
        }
        if (!ContentHash.matches(preview.fingerprint(), request.expectedHash()))
        {
            return CloneSetProblems.drift();
        }
        List<String> sourceFqns = preview.sourceFqns();
        ConsentDecision decision = DestructiveConsentGate.getInstance().requireConsent(NAME,
            new ConsentPreview("Clone metadata set", sourceFqns.size()
                + " objects: " + projectName + " -> " + targetName, sourceFqns.size(), sourceFqns));
        if (decision != ConsentDecision.ALLOW)
        {
            return ToolResult.error(DestructiveConsentGate.consentDeniedMessage(decision, NAME)).toJson();
        }
        MetadataCloneEditors.requireClean(s.source());
        MetadataCloneEditors.requireClean(s.target());
        String warning = preview.applyWarning();
        CloneSetWrite write = new CloneSetWrite(s, projectName, targetName, request, evidence);
        return write.run(warning);
    }
}
