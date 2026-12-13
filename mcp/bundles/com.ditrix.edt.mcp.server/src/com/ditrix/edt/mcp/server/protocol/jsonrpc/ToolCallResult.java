/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol.jsonrpc;

import java.util.ArrayList;
import java.util.List;

import com.ditrix.edt.mcp.server.protocol.OutputSizeGuard;

/**
 * MCP tools/call response result.
 */
public class ToolCallResult
{
    private List<ContentItem> content = new ArrayList<>();
    private Object structuredContent;
    private Boolean isError;

    private ToolCallResult()
    {
    }

    /**
     * Creates a text content result.
     */
    public static ToolCallResult text(String text)
    {
        ToolCallResult result = new ToolCallResult();
        result.content.add(ContentItem.text(text));
        return result;
    }

    /**
     * A refusal: the reason as text, flagged {@code isError:true}, and NO structuredContent.
     * <p>
     * For the case where the server declines to run a tool at all - today, a tool the user
     * switched off. It is a refusal rather than a failure of the tool, but it is NOT a success:
     * nothing ran, and a client told otherwise records an empty answer as the tool's output.
     * The flag also matters to the {@code outputSchema} contract, because enablement is a
     * MUTABLE input - a JSON tool can be listed with its schema and switched off before the next
     * call - and an error result is exempt from that obligation, which a plain text success is
     * not (#574).
     * </p>
     *
     * @param message the reason, and what to do about it
     * @return a text result flagged {@code isError:true}
     */
    public static ToolCallResult refusal(String message)
    {
        ToolCallResult result = new ToolCallResult();
        result.content.add(ContentItem.text(message));
        result.isError = Boolean.TRUE;
        return result;
    }

    /**
     * Creates a successful JSON content result with structuredContent.
     */
    public static ToolCallResult json(Object structuredContent)
    {
        return json(structuredContent, false);
    }

    /**
     * Creates a JSON content result with structuredContent. When {@code isError}
     * is true the result is flagged with {@code isError:true} per the MCP
     * tools/call contract, so clients can distinguish a tool-level failure from a
     * success (the shared Gson omits the field when it is false/null).
     */
    public static ToolCallResult json(Object structuredContent, boolean isError)
    {
        ToolCallResult result = new ToolCallResult();
        // On success, the full data lives in structuredContent; the textual
        // content fallback (read by spec-compliant clients and the model, which see
        // content[0].text but may ignore structuredContent) gets a bounded,
        // human-readable digest instead of an opaque "Done". On failure it carries the
        // REAL error message (extracted from the {success:false,error:"..."} payload),
        // not a bare "Error" placeholder, so a client reading only the text channel
        // still sees WHY it failed. structuredContent stays the pure machine payload.
        String text = isError ? ToolContentText.buildErrorText(structuredContent) : ToolContentText.buildSuccessDigest(structuredContent);
        result.content.add(ContentItem.text(text));
        result.structuredContent = structuredContent;
        if (isError)
        {
            result.isError = Boolean.TRUE;
        }
        return result;
    }

    /**
     * The whole payload in the TEXT channel AND in {@code structuredContent}.
     * <p>
     * This is plain-text mode: the setting exists because some clients read only
     * {@code content[0].text} and never look at {@code structuredContent} (#39), so the payload
     * has to BE in the text. Taking it out of the structured channel as well was collateral, and
     * it is what broke the clients that enforce the {@code outputSchema} contract (#574) - a tool
     * that declares a schema must return structured content. Both channels carry it now, which
     * satisfies both kinds of client and lets the schema be advertised unconditionally.
     * </p>
     *
     * @param structuredContent the payload (typically a Gson {@link com.google.gson.JsonElement})
     * @param isError whether the payload is a tool-level failure
     * @return a result carrying the payload in both channels
     */
    public static ToolCallResult textWithStructured(Object structuredContent, boolean isError)
    {
        ToolCallResult result = new ToolCallResult();
        // Capped like every other text payload, so the text channel cannot grow unbounded.
        result.content.add(ContentItem.text(OutputSizeGuard.cap(ToolContentText.payloadText(structuredContent))));
        result.structuredContent = structuredContent;
        if (isError)
        {
            result.isError = Boolean.TRUE;
        }
        return result;
    }

    /**
     * A TEXT-only error result: the whole error payload in the text channel plus {@code isError:true},
     * and NO {@code structuredContent}. Used on the JSON path for a client that explicitly opted out
     * of structuredContent - suppressing it must not turn a tool FAILURE into a success-looking result.
     *
     * @param structuredContent the structured error payload (typically a Gson {@link com.google.gson.JsonElement})
     * @return a text result flagged {@code isError:true}
     */
    public static ToolCallResult errorText(Object structuredContent)
    {
        ToolCallResult result = new ToolCallResult();
        // The WHOLE payload, not just its 'error' string: a failed JSON tool attaches the fields that
        // say what to do next (launch lists the available configurations, update_database names
        // the project, application and termination state, and a userSignal may be attached), and a
        // client that cannot read structuredContent would otherwise lose exactly those. Capped like
        // the normal text path, so suppressing the structured channel cannot let a huge payload
        // through unbounded.
        result.content.add(ContentItem.text(OutputSizeGuard.cap(ToolContentText.payloadText(structuredContent))));
        result.isError = Boolean.TRUE;
        return result;
    }

    /**
     * Creates a resource content result (for Markdown, etc.).
     */
    public static ToolCallResult resource(String uri, String mimeType, String text)
    {
        ToolCallResult result = new ToolCallResult();
        result.content.add(ContentItem.resource(uri, mimeType, text, null));
        return result;
    }
    
    /**
     * Creates a resource content result with blob data (for images, etc.).
     */
    public static ToolCallResult resourceBlob(String uri, String mimeType, String base64Blob)
    {
        ToolCallResult result = new ToolCallResult();
        result.content.add(ContentItem.resource(uri, mimeType, null, base64Blob));
        return result;
    }
    
    public List<ContentItem> getContent()
    {
        return content;
    }
    
    public Object getStructuredContent()
    {
        return structuredContent;
    }

    public Boolean getIsError()
    {
        return isError;
    }
    
    /**
     * MCP content item.
     */
    public static class ContentItem
    {
        private String type;
        private String text;
        private ResourceInfo resource;
        
        private ContentItem()
        {
        }
        
        public static ContentItem text(String text)
        {
            ContentItem item = new ContentItem();
            item.type = "text"; //$NON-NLS-1$
            item.text = text;
            return item;
        }
        
        public static ContentItem resource(String uri, String mimeType, String text, String blob)
        {
            ContentItem item = new ContentItem();
            item.type = "resource"; //$NON-NLS-1$
            item.resource = new ResourceInfo(uri, mimeType, text, blob);
            return item;
        }
        
        public String getType()
        {
            return type;
        }
        
        public String getText()
        {
            return text;
        }
        
        public ResourceInfo getResource()
        {
            return resource;
        }
    }
    
    /**
     * Embedded resource info.
     */
    public static class ResourceInfo
    {
        private String uri;
        private String mimeType;
        private String text;
        private String blob;
        
        public ResourceInfo(String uri, String mimeType, String text, String blob)
        {
            this.uri = uri;
            this.mimeType = mimeType;
            this.text = text;
            this.blob = blob;
        }
        
        public String getUri()
        {
            return uri;
        }
        
        public String getMimeType()
        {
            return mimeType;
        }
        
        public String getText()
        {
            return text;
        }
        
        public String getBlob()
        {
            return blob;
        }
    }
}
