/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsXmlChunkValidation.integral;
import static com.ditrix.edt.mcp.server.utils.DcsXmlChunkValidation.shapeError;
import static com.ditrix.edt.mcp.server.utils.DcsXmlChunkValidation.uploadIdOf;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Server-side staging for {@code dcs action='replace', type='schema'} sent in parts as
 * {@code body:{xmlChunk, offset, totalChars, uploadId}} - the write-side mirror of the paged
 * {@code format='xml'} get.
 *
 * <p>Nothing here writes anything. A chunk that does not complete the document is only kept in
 * memory; the chunk that brings the received length to {@code totalChars} hands the assembled
 * document back to the caller, which sends it through the unchanged whole-document
 * {@code body.xml} replace (same {@code expectedHash} check, same lossless round-trip compare,
 * same consent, preset and write barrier). Staging ends on that commit hand-off, on any refused
 * chunk, and on expiry; an upload is never resumed after it ended.
 *
 * <p>The {@code uploadId} is issued HERE on the first chunk (a random UUID) and is the only key to an
 * upload: every later chunk, and an offset-0 restart, must carry it, and an id that is not active is
 * refused. Two callers therefore cannot reach one staging by choosing the same id - with a
 * caller-chosen id, a second caller's restart silently replaced the first caller's prefix and the
 * first caller's suffix completed a mixed document.
 *
 * <p>Offsets and lengths are Java {@code char}s (UTF-16 code units), the unit of the paged get.
 * A chunk boundary inside a surrogate pair is harmless: the document is assembled by plain
 * concatenation, so the two halves are adjacent again before anything parses the XML.
 */
public final class DcsXmlChunkUpload
{
    /** The chunk text member of {@code body}. */
    public static final String KEY_CHUNK = "xmlChunk"; //$NON-NLS-1$
    /** Zero-based character position of the chunk in the whole document. */
    public static final String KEY_OFFSET = "offset"; //$NON-NLS-1$
    /** Character length of the whole document; reaching it commits. */
    public static final String KEY_TOTAL_CHARS = "totalChars"; //$NON-NLS-1$
    /** Server-issued id that ties the chunks of one document together; omitted on a new first chunk. */
    public static final String KEY_UPLOAD_ID = "uploadId"; //$NON-NLS-1$

    static final String KEY_XML = "xml"; //$NON-NLS-1$
    private static final String KEY_BODY = "body"; //$NON-NLS-1$

    /**
     * Largest document one upload may assemble: 4 MiB of characters. The whole-document
     * {@code body.xml} replace arrives in one HTTP request, which the transport caps at 4 MiB of
     * UTF-8 bytes ({@code HttpTransport.MAX_BODY_BYTES}), so 4 MiB of characters is at least
     * everything that channel can carry - the chunked channel must not refuse a document the whole
     * channel accepts. One upload therefore holds at most 8 MiB of UTF-16 text.
     */
    public static final int MAX_TOTAL_CHARS = 4 * 1024 * 1024;

    /** Uploads staged at the same time; with {@link #MAX_TOTAL_CHARS} this bounds staging to 32 MiB. */
    public static final int MAX_UPLOADS = 4;

    /** An upload that receives no chunk for this long is dropped on the next access. */
    public static final long IDLE_EXPIRY_MINUTES = 10;

    private static final Pattern HASH_HEADER = Pattern.compile("\\A\\*\\*Hash:\\*\\* `([0-9a-f]{20})`"); //$NON-NLS-1$
    static final String RESTART = "Start again at body.offset=0 without uploadId."; //$NON-NLS-1$

    /** The staging every {@code dcs} call shares. */
    public static final DcsXmlChunkUpload SHARED = new DcsXmlChunkUpload(System::nanoTime);

    private final DcsUploadStore store;

    /** @param clock monotonic nanoseconds; tests drive expiry through it */
    public DcsXmlChunkUpload(LongSupplier clock)
    {
        this(clock, () -> UUID.randomUUID().toString());
    }

    /**
     * @param clock monotonic nanoseconds
     * @param ids issues a new, unguessable uploadId
     */
    DcsXmlChunkUpload(LongSupplier clock, Supplier<String> ids)
    {
        this.store = new DcsUploadStore(clock, ids);
    }

    /**
     * @param body the raw {@code body} argument, may be {@code null}
     * @return whether it is a JSON object carrying {@code xmlChunk} - the chunked replace
     */
    public static boolean isChunkBody(String body)
    {
        if (body == null)
        {
            return false;
        }
        try
        {
            JsonElement parsed = JsonParser.parseString(body);
            return parsed.isJsonObject() && parsed.getAsJsonObject().has(KEY_CHUNK);
        }
        catch (RuntimeException e)
        {
            return false;
        }
    }

    /** Reads the CURRENT hash of the target before the first chunk is staged. */
    @FunctionalInterface
    public interface HashProbe
    {
        /** @return the current hash, or the read's error */
        ProbeResult currentHash();
    }

    /** A {@link HashProbe} outcome: a hash, or the error JSON of the read. */
    public static final class ProbeResult
    {
        private final String hash;
        private final String errorJson;

        private ProbeResult(String hash, String errorJson)
        {
            this.hash = hash;
            this.errorJson = errorJson;
        }

        /** @return a successful read of {@code hash} */
        public static ProbeResult hash(String hash)
        {
            return new ProbeResult(hash, null);
        }

        /** @return a failed read, reported to the caller as is */
        public static ProbeResult error(String errorJson)
        {
            return new ProbeResult(null, errorJson);
        }

        /**
         * Reads the hash from a Markdown {@code dcs get} of the root, which starts with
         * {@code **Hash:** `...`}; an error payload is passed through.
         *
         * @param getResult the result of the root read
         * @return the probe outcome
         */
        public static ProbeResult fromRootRead(String getResult)
        {
            if (getResult == null || ToolResult.isErrorPayload(getResult))
            {
                return error(getResult == null ? ToolResult.error("The current schema hash could not " //$NON-NLS-1$
                    + "be read. Retry the chunk at body.offset=0.").toJson() : getResult); //$NON-NLS-1$
            }
            Matcher matcher = HASH_HEADER.matcher(getResult);
            if (!matcher.find())
            {
                return error(ToolResult.error("The current schema hash could not be read from dcs " //$NON-NLS-1$
                    + "action='get'. Retry the chunk at body.offset=0; nothing was staged.").toJson()); //$NON-NLS-1$
            }
            return hash(matcher.group(1));
        }
    }

    /** One chunked call: where it goes and what it carries. */
    public record Request(String projectName, String target, String action, String type,
        boolean pointer, String expectedHash, boolean pagingParameters, JsonObject body)
    {
    }

    /** The answer to one chunk: a staged acknowledgement, a refusal, or the assembled document. */
    public static final class Step
    {
        private final String response;
        private final String xml;

        Step(String response, String xml)
        {
            this.response = response;
            this.xml = xml;
        }

        /** @return whether the document is complete and must now be committed */
        public boolean isComplete()
        {
            return xml != null;
        }

        /** @return the Markdown acknowledgement or the error JSON; {@code null} when complete */
        public String response()
        {
            return response;
        }

        /** @return the assembled document; {@code null} unless complete */
        public String xml()
        {
            return xml;
        }

        /**
         * @param params the arguments of the completing chunk
         * @return the same arguments with {@code body} replaced by {@code {"xml": <assembled>}} -
         *         exactly the whole-document replace call
         */
        public Map<String, String> wholeDocumentParams(Map<String, String> params)
        {
            JsonObject body = new JsonObject();
            body.addProperty(KEY_XML, xml);
            Map<String, String> whole = new LinkedHashMap<>(params);
            whole.put(KEY_BODY, GsonProvider.toJson(body));
            return whole;
        }
    }

    static final class Staging
    {
        final String projectName;
        final String target;
        final String expectedHash;
        final int totalChars;
        final StringBuilder received;
        long lastTouched;
        /** Bumped by every accepted append; a restart commits only over the state it checked. */
        long version;

        Staging(String projectName, String target, String expectedHash, int totalChars, long now)
        {
            this.projectName = projectName;
            this.target = target;
            this.expectedHash = expectedHash;
            this.totalChars = totalChars;
            this.received = new StringBuilder();
            this.lastTouched = now;
        }
    }

    record Chunk(String uploadId, String text, int offset, int totalChars)
    {
    }

    /**
     * Accepts one chunk.
     *
     * @param request the call
     * @param probe reads the current hash; consulted only for a first chunk that does not complete
     *            the document (a completing chunk goes straight to the commit, which checks the hash)
     * @return the acknowledgement, the refusal, or the assembled document
     */
    public Step accept(Request request, HashProbe probe)
    {
        String uploadId = uploadIdOf(request.body());
        String shapeError = shapeError(request);
        if (shapeError != null)
        {
            return store.refuse(uploadId, shapeError);
        }
        Chunk chunk = new Chunk(uploadId, request.body().get(KEY_CHUNK).getAsString(),
            integral(request.body().get(KEY_OFFSET)).intValue(),
            integral(request.body().get(KEY_TOTAL_CHARS)).intValue());
        if ((long)chunk.offset() + chunk.text().length() > chunk.totalChars())
        {
            return store.refuse(uploadId, "body.xmlChunk ends at character " //$NON-NLS-1$
                + ((long)chunk.offset() + chunk.text().length()) + ", past body.totalChars=" //$NON-NLS-1$
                + chunk.totalChars() + ". totalChars must be the length of the whole document."); //$NON-NLS-1$
        }
        if (chunk.offset() == 0)
        {
            return start(request, chunk, probe);
        }
        return store.append(request, chunk);
    }

    /**
     * The one rule for ending an upload on a refusal: a refused {@code dcs} call whose {@code body} is a
     * JSON object carrying a string {@code uploadId} ends that upload - whatever else the body holds or
     * lacks (a chunk, a misspelled or missing {@code xmlChunk}, a {@code body.xml}, structured members)
     * and wherever the refusal came from (the staging itself, the tool's argument checks before it, or
     * the structured-body path a body without {@code xmlChunk} takes). A body that names no upload
     * (not an object, not JSON, no string {@code uploadId}) ends nothing: only an id's holder can name it.
     *
     * @param body the raw {@code body} argument of the call
     * @param result the call's result
     */
    public void discardIfRefused(String body, String result)
    {
        if (result == null || body == null || !ToolResult.isErrorPayload(result))
        {
            return;
        }
        JsonElement parsed;
        try
        {
            parsed = JsonParser.parseString(body);
        }
        catch (RuntimeException e)
        {
            return;
        }
        if (parsed.isJsonObject())
        {
            store.discard(uploadIdOf(parsed.getAsJsonObject()));
        }
    }

    private Step start(Request request, Chunk chunk, HashProbe probe)
    {
        boolean completes = chunk.text().length() == chunk.totalChars();
        if (completes)
        {
            // Claim and remove in one step: of two simultaneous completing restarts only one commits,
            // and only to the target the upload is bound to.
            Step refused = chunk.uploadId() == null ? null : store.claimRestart(request, chunk);
            return refused != null ? refused : new Step(null, chunk.text());
        }
        DcsUploadStore.Observation observed = new DcsUploadStore.Observation();
        if (chunk.uploadId() != null)
        {
            Step error = store.observe(request, chunk, observed);
            if (error != null) return error;
        }
        // The probe reads the model on the UI thread; never hold the staging lock across it.
        Step failure = checkHash(request, chunk, probe.currentHash());
        if (failure != null) return failure;
        return store.stage(request, chunk, observed.staging, observed.version);
    }

    private Step checkHash(Request request, Chunk chunk, ProbeResult current)
    {
        if (current.errorJson != null)
        {
            store.discard(chunk.uploadId());
            return new Step(current.errorJson, null);
        }
        if (!request.expectedHash().equals(current.hash))
        {
            return store.refuse(chunk.uploadId(), "expectedHash '" + request.expectedHash() //$NON-NLS-1$
                + "' does not match current hash '" + current.hash + "' for '" + request.target() //$NON-NLS-1$ //$NON-NLS-2$
                + "'. Re-run dcs action='get', rebuild the document from it, and start again at " //$NON-NLS-1$
                + "body.offset=0 with the new expectedHash and no uploadId."); //$NON-NLS-1$
        }
        return null;
    }

    /** @return the ids staged right now, oldest first (expired ones swept) */
    public List<String> uploadIds()
    {
        return store.uploadIds();
    }

    /** @return the characters staged under {@code uploadId}, or {@code -1} when none */
    public int receivedChars(String uploadId)
    {
        return store.receivedChars(uploadId);
    }
}
