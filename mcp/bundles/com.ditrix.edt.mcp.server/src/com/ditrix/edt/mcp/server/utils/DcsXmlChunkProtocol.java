/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsXmlChunkUpload.IDLE_EXPIRY_MINUTES;
import static com.ditrix.edt.mcp.server.utils.DcsXmlChunkUpload.RESTART;

import com.ditrix.edt.mcp.server.utils.DcsXmlChunkUpload.Chunk;
import com.ditrix.edt.mcp.server.utils.DcsXmlChunkUpload.Request;
import com.ditrix.edt.mcp.server.utils.DcsXmlChunkUpload.Staging;
import com.ditrix.edt.mcp.server.utils.DcsXmlChunkUpload.Step;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Checks upload identity and progress and builds responses for staged chunks. */
final class DcsXmlChunkProtocol
{
    private static final String DIFFERS_FROM = "' differs from '"; //$NON-NLS-1$
    private static final String WHICH_STARTED_UPLOAD = "', which started upload '"; //$NON-NLS-1$

    private DcsXmlChunkProtocol() { }

    static Step unknownUpload(Chunk chunk)
    {
        return new Step(ToolResult.error("Upload '" + chunk.uploadId() + "' is not in progress " //$NON-NLS-1$ //$NON-NLS-2$
            + "(body.offset=" + chunk.offset() + "): it was committed, refused or idle for " //$NON-NLS-1$ //$NON-NLS-2$
            + IDLE_EXPIRY_MINUTES + " minutes, or this server never issued it. " + RESTART //$NON-NLS-1$
            + " Nothing was written by this call. After a lost answer to a final chunk, re-run dcs " //$NON-NLS-1$
            + "action='get' first: a changed hash means that replace was applied.").toJson(), null); //$NON-NLS-1$
    }

    /**
     * What a restart must keep: the project and target the upload was started for. A restart is a
     * new document of that target, so its expectedHash and totalChars may change.
     */
    static String targetMismatch(Staging staging, Request request, String uploadId)
    {
        if (!staging.projectName.equals(request.projectName()))
        {
            return "projectName '" + request.projectName() + DIFFERS_FROM + staging.projectName //$NON-NLS-1$
                + WHICH_STARTED_UPLOAD + uploadId + "'."; //$NON-NLS-1$
        }
        if (!staging.target.equals(request.target()))
        {
            return "fqn '" + request.target() + DIFFERS_FROM + staging.target //$NON-NLS-1$
                + WHICH_STARTED_UPLOAD + uploadId + "'."; //$NON-NLS-1$
        }
        return null;
    }

    static String mismatch(Staging staging, Request request, Chunk chunk)
    {
        String switched = targetMismatch(staging, request, chunk.uploadId());
        if (switched != null)
        {
            return switched;
        }
        if (!staging.expectedHash.equals(request.expectedHash()))
        {
            return "expectedHash '" + request.expectedHash() + DIFFERS_FROM + staging.expectedHash //$NON-NLS-1$
                + WHICH_STARTED_UPLOAD + chunk.uploadId() + "'."; //$NON-NLS-1$
        }
        if (staging.totalChars != chunk.totalChars())
        {
            return "body.totalChars=" + chunk.totalChars() + " differs from " + staging.totalChars //$NON-NLS-1$ //$NON-NLS-2$
                + ", which started upload '" + chunk.uploadId() + "'."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (staging.received.length() != chunk.offset())
        {
            return "body.offset=" + chunk.offset() + " is not where upload '" + chunk.uploadId() //$NON-NLS-1$ //$NON-NLS-2$
                + "' continues: " + staging.received.length() + " characters were received, so the " //$NON-NLS-1$ //$NON-NLS-2$
                + "next chunk must start at body.offset=" + staging.received.length() + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return null;
    }

    static Step staged(Request request, String uploadId, Staging staging)
    {
        int received = staging.received.length();
        return new Step("**Action:** `replace` (chunk staged, not written)" //$NON-NLS-1$
            + "\n\n**Target:** `" + request.target() + "`" //$NON-NLS-1$ //$NON-NLS-2$
            + "\n\n**Upload id:** `" + uploadId + "`" //$NON-NLS-1$ //$NON-NLS-2$
            + "\n\n**Received:** `" + received + "` of `" + staging.totalChars + "` characters" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "\n\n**Next offset:** `" + received + "`" //$NON-NLS-1$ //$NON-NLS-2$
            + "\n\nNothing was written. Send the next chunk with body.offset=" + received //$NON-NLS-1$
            + ", body.uploadId=\"" + uploadId + "\" (this server issued it; send it with every later " //$NON-NLS-1$ //$NON-NLS-2$
            + "chunk) and the same totalChars and expectedHash; the chunk that reaches totalChars " //$NON-NLS-1$
            + "replaces the schema. Staging expires after " + IDLE_EXPIRY_MINUTES //$NON-NLS-1$
            + " idle minutes.", null); //$NON-NLS-1$
    }
}
