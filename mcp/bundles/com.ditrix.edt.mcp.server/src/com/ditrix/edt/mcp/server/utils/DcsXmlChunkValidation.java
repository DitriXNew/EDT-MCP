/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsXmlChunkUpload.KEY_CHUNK;
import static com.ditrix.edt.mcp.server.utils.DcsXmlChunkUpload.KEY_OFFSET;
import static com.ditrix.edt.mcp.server.utils.DcsXmlChunkUpload.KEY_TOTAL_CHARS;
import static com.ditrix.edt.mcp.server.utils.DcsXmlChunkUpload.KEY_UPLOAD_ID;
import static com.ditrix.edt.mcp.server.utils.DcsXmlChunkUpload.KEY_XML;
import static com.ditrix.edt.mcp.server.utils.DcsXmlChunkUpload.MAX_TOTAL_CHARS;
import static com.ditrix.edt.mcp.server.utils.DcsXmlChunkUpload.RESTART;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

import com.ditrix.edt.mcp.server.utils.DcsXmlChunkUpload.Request;
import com.ditrix.edt.mcp.server.protocol.JsonNumbers;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Validates the chunk metadata and payload before accessing the upload store. */
final class DcsXmlChunkValidation
{
    private DcsXmlChunkValidation() { }

    private static final Pattern HASH = Pattern.compile("[0-9a-f]{20}"); //$NON-NLS-1$
    private static final int MAX_ECHO_CHARS = 80;
    private static final Set<String> CHUNK_MEMBERS =
        Set.of(KEY_CHUNK, KEY_OFFSET, KEY_TOTAL_CHARS, KEY_UPLOAD_ID);
    static String uploadIdOf(JsonObject body)
    {
        JsonElement id = body.get(KEY_UPLOAD_ID);
        return id != null && id.isJsonPrimitive() && id.getAsJsonPrimitive().isString()
            && id.getAsString().length() <= MAX_ECHO_CHARS ? id.getAsString() : null;
    }

    static String shapeError(Request request)
    {
        JsonObject body = request.body();
        if (body.has(KEY_XML))
        {
            return "body.xmlChunk and body.xml are mutually exclusive. Send the whole document as " //$NON-NLS-1$
                + "body={\"xml\":\"...\"}, or send it in parts as body={\"xmlChunk\":\"...\",\"offset\":0," //$NON-NLS-1$
                + "\"totalChars\":N} (later chunks add the uploadId the first answer returns)."; //$NON-NLS-1$
        }
        Set<String> extra = new LinkedHashSet<>(body.keySet());
        extra.removeAll(CHUNK_MEMBERS);
        if (!extra.isEmpty())
        {
            return "body.xmlChunk accepts only offset, totalChars and uploadId beside it, but the body " //$NON-NLS-1$
                + "also contains: " + String.join(", ", extra) + ". Remove them."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        String error = requestError(request);
        return error == null ? payloadError(body) : error;
    }

    private static String requestError(Request request)
    {
        if (!"replace".equals(request.action()) || !"schema".equals(request.type()) || request.pointer()) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return "body.xmlChunk is not allowed with action='" + request.action() + "', type='" //$NON-NLS-1$ //$NON-NLS-2$
                + request.type() + "', fqn='" + request.target() + "'. Use it only with " //$NON-NLS-1$ //$NON-NLS-2$
                + "action='replace', type='schema', and a bare root FQN without a '#/...' fragment."; //$NON-NLS-1$
        }
        if (request.pagingParameters())
        {
            return "limit/offset apply only to action='get' or action='options'. A chunk's position " //$NON-NLS-1$
                + "goes in body.offset; omit the top-level limit and offset."; //$NON-NLS-1$
        }
        if (request.expectedHash() == null)
        {
            return "expectedHash is required for a chunked replace of '" + request.target() //$NON-NLS-1$
                + "'. Re-run dcs action='get' and pass its current hash with every chunk."; //$NON-NLS-1$
        }
        if (!HASH.matcher(request.expectedHash()).matches())
        {
            return "expectedHash '" + request.expectedHash() //$NON-NLS-1$
                + "' is invalid. Re-run dcs action='get' and copy its 20-character lowercase hash."; //$NON-NLS-1$
        }
        return null;
    }

    private static String payloadError(JsonObject body)
    {
        JsonElement id = body.get(KEY_UPLOAD_ID);
        if (id != null && uploadIdOf(body) == null)
        {
            return "body.uploadId " + describe(id) + " is not an upload id this server issued. Omit it on " //$NON-NLS-1$ //$NON-NLS-2$
                + "a new first chunk and send the uploadId returned by that chunk's answer with every later chunk."; //$NON-NLS-1$
        }
        JsonElement text = body.get(KEY_CHUNK);
        if (!text.isJsonPrimitive() || !text.getAsJsonPrimitive().isString() || text.getAsString().isEmpty())
        {
            return "body.xmlChunk " + describe(text) + " must be a non-empty string: the next part of " //$NON-NLS-1$ //$NON-NLS-2$
                + "the complete DataCompositionSchema XML."; //$NON-NLS-1$
        }
        return sizeError(body, id);
    }

    private static String sizeError(JsonObject body, JsonElement id)
    {
        Integer offset = integral(body.get(KEY_OFFSET));
        if (offset == null || offset.intValue() < 0)
        {
            return "body.offset " + describe(body.get(KEY_OFFSET)) + " must be a whole number >= 0: " //$NON-NLS-1$ //$NON-NLS-2$
                + "the character position of this chunk in the whole document (0 for the first)."; //$NON-NLS-1$
        }
        if (offset.intValue() > 0 && id == null)
        {
            return "body.uploadId is required for body.offset=" + offset + ": send the uploadId returned by " //$NON-NLS-1$ //$NON-NLS-2$
                + "the first chunk's answer. " + RESTART; //$NON-NLS-1$
        }
        Integer total = integral(body.get(KEY_TOTAL_CHARS));
        if (total == null || total.intValue() < 1)
        {
            return "body.totalChars " + describe(body.get(KEY_TOTAL_CHARS)) + " must be a whole number >= 1: " //$NON-NLS-1$ //$NON-NLS-2$
                + "the character length of the whole document, the same on every chunk."; //$NON-NLS-1$
        }
        if (total.intValue() > MAX_TOTAL_CHARS)
        {
            return "body.totalChars=" + total + " exceeds the chunked-upload limit of " + MAX_TOTAL_CHARS //$NON-NLS-1$ //$NON-NLS-2$
                + " characters. A document that large cannot be replaced through dcs."; //$NON-NLS-1$
        }
        return null;
    }

    static Integer integral(JsonElement value)
    {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
        {
            return null;
        }
        return JsonNumbers.parseIntegralInt(value.getAsString());
    }

    private static String describe(JsonElement value)
    {
        if (value == null)
        {
            return "(missing)"; //$NON-NLS-1$
        }
        String text = value.toString();
        return "'" + (text.length() > MAX_ECHO_CHARS ? text.substring(0, MAX_ECHO_CHARS) + "..." : text) + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }
}
