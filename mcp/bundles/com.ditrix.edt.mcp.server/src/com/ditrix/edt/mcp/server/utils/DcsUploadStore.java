/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsXmlChunkUpload.MAX_UPLOADS;
import static com.ditrix.edt.mcp.server.utils.DcsXmlChunkUpload.RESTART;
import static com.ditrix.edt.mcp.server.utils.DcsXmlChunkUpload.IDLE_EXPIRY_MINUTES;
import static com.ditrix.edt.mcp.server.utils.DcsXmlChunkProtocol.mismatch;
import static com.ditrix.edt.mcp.server.utils.DcsXmlChunkProtocol.staged;
import static com.ditrix.edt.mcp.server.utils.DcsXmlChunkProtocol.targetMismatch;
import static com.ditrix.edt.mcp.server.utils.DcsXmlChunkProtocol.unknownUpload;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import com.ditrix.edt.mcp.server.utils.DcsXmlChunkUpload.Request;
import com.ditrix.edt.mcp.server.utils.DcsXmlChunkUpload.Chunk;
import com.ditrix.edt.mcp.server.utils.DcsXmlChunkUpload.Staging;
import com.ditrix.edt.mcp.server.utils.DcsXmlChunkUpload.Step;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Serializes staging changes and checks the observed identity and version after a hash probe. */
final class DcsUploadStore
{
    private static final String WAS_DISCARDED = "' was discarded; "; //$NON-NLS-1$
    private static final String NOTHING_WAS_WRITTEN = " Nothing was written."; //$NON-NLS-1$

    private static final long IDLE_EXPIRY_NANOS = TimeUnit.MINUTES.toNanos(IDLE_EXPIRY_MINUTES);
    private final LongSupplier clock;
    private final Supplier<String> ids;
    private final Map<String, Staging> uploads = new LinkedHashMap<>();

    /**
     * @param clock monotonic nanoseconds
     * @param ids issues a new, unguessable uploadId
     */
    DcsUploadStore(LongSupplier clock, Supplier<String> ids)
    {
        this.clock = clock;
        this.ids = ids;
    }

    static final class Observation
    {
        Staging staging;
        long version = -1;
    }

    synchronized Step observe(Request request, Chunk chunk, Observation observed)
    {
        sweep(clock.getAsLong());
        observed.staging = uploads.get(chunk.uploadId());
        if (observed.staging == null)
        {
            return unknownUpload(chunk);
        }
        // The target binding is final; the identity and version check below keeps it the same staging.
        String switched = targetMismatch(observed.staging, request, chunk.uploadId());
        if (switched != null)
        {
            return boundElsewhere(chunk.uploadId(), switched);
        }
        observed.version = observed.staging.version;
        return null;
    }

    synchronized Step stage(Request request, Chunk chunk, Staging observedStaging, long observedVersion)
    {
        long now = clock.getAsLong();
        sweep(now);
        String uploadId = chunk.uploadId();
        if (uploadId != null)
        {
            Staging live = uploads.get(uploadId);
            if (live == null)
            {
                // It ended while the hash was being read.
                return unknownUpload(chunk);
            }
            if (live != observedStaging || live.version != observedVersion)
            {
                // Another call restarted or continued it meanwhile: neither prefix may be continued.
                uploads.remove(uploadId);
                return new Step(ToolResult.error("Upload '" + uploadId + "' changed while this restart " //$NON-NLS-1$ //$NON-NLS-2$
                    + "was being checked: another call restarted or continued it at the same time. " //$NON-NLS-1$
                    + "Upload '" + uploadId + WAS_DISCARDED + RESTART + NOTHING_WAS_WRITTEN) //$NON-NLS-1$
                    .toJson(), null);
            }
        }
        if (uploadId == null && uploads.size() >= MAX_UPLOADS)
        {
            // The ids are capabilities: never list another caller's upload here.
            return new Step(ToolResult.error(MAX_UPLOADS + " chunked uploads are already in progress. " //$NON-NLS-1$
                + "Finish one, restart one of your own at body.offset=0 with its uploadId, or retry " //$NON-NLS-1$
                + "after one has been idle for " + IDLE_EXPIRY_MINUTES + " minutes. Nothing was " //$NON-NLS-1$ //$NON-NLS-2$
                + "staged or written.").toJson(), null); //$NON-NLS-1$
        }
        if (uploadId == null)
        {
            uploadId = ids.get();
        }
        Staging staging = new Staging(request.projectName(), request.target(), request.expectedHash(),
            chunk.totalChars(), now);
        staging.received.append(chunk.text());
        // An offset-0 chunk with an active uploadId restarts that upload; only its holder knows the id.
        uploads.remove(uploadId);
        uploads.put(uploadId, staging);
        return staged(request, uploadId, staging);
    }

    synchronized Step append(Request request, Chunk chunk)
    {
        long now = clock.getAsLong();
        sweep(now);
        Staging staging = uploads.get(chunk.uploadId());
        if (staging == null)
        {
            return unknownUpload(chunk);
        }
        String mismatch = mismatch(staging, request, chunk);
        if (mismatch != null)
        {
            return boundElsewhere(chunk.uploadId(), mismatch);
        }
        staging.received.append(chunk.text());
        staging.lastTouched = now;
        staging.version++;
        if (staging.received.length() == staging.totalChars)
        {
            uploads.remove(chunk.uploadId());
            return new Step(null, staging.received.toString());
        }
        return staged(request, chunk.uploadId(), staging);
    }

    /**
     * Claims a completing restart: the upload must be active and bound to this call's project and
     * target; it is removed in the same step, so it commits at most once.
     *
     * @return {@code null} when claimed, else the refusal
     */
    synchronized Step claimRestart(Request request, Chunk chunk)
    {
        sweep(clock.getAsLong());
        Staging staging = uploads.get(chunk.uploadId());
        if (staging == null)
        {
            return unknownUpload(chunk);
        }
        String switched = targetMismatch(staging, request, chunk.uploadId());
        if (switched != null)
        {
            return boundElsewhere(chunk.uploadId(), switched);
        }
        uploads.remove(chunk.uploadId());
        return null;
    }

    /** Ends {@code uploadId} because a call disagreed with what it is bound to. Caller holds the lock. */
    private Step boundElsewhere(String uploadId, String mismatch)
    {
        uploads.remove(uploadId);
        return new Step(ToolResult.error(mismatch + " Upload '" + uploadId //$NON-NLS-1$
            + WAS_DISCARDED + RESTART + NOTHING_WAS_WRITTEN).toJson(), null);
    }
    Step refuse(String uploadId, String message)
    {
        boolean discarded = uploadId != null && discard(uploadId);
        return new Step(ToolResult.error(message + (discarded
            ? " Upload '" + uploadId + WAS_DISCARDED + RESTART + NOTHING_WAS_WRITTEN //$NON-NLS-1$
            : " Nothing was staged or written.")).toJson(), null); //$NON-NLS-1$
    }

    synchronized boolean discard(String uploadId)
    {
        return uploadId != null && uploads.remove(uploadId) != null;
    }

    private void sweep(long now)
    {
        for (Iterator<Staging> it = uploads.values().iterator(); it.hasNext();)
        {
            if (now - it.next().lastTouched >= IDLE_EXPIRY_NANOS)
            {
                it.remove();
            }
        }
    }

    /** @return the ids staged right now, oldest first (expired ones swept) */
    synchronized List<String> uploadIds()
    {
        sweep(clock.getAsLong());
        return new ArrayList<>(uploads.keySet());
    }

    /** @return the characters staged under {@code uploadId}, or {@code -1} when none */
    synchronized int receivedChars(String uploadId)
    {
        sweep(clock.getAsLong());
        Staging staging = uploads.get(uploadId);
        return staging == null ? -1 : staging.received.length();
    }
}
