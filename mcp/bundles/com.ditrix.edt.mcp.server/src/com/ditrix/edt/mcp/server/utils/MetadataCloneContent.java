/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Locale;

import com.google.gson.JsonObject;

/** One content policy for every clone resource, retained by the preview and destination manifest. */
public enum MetadataCloneContent
{
    TEXT, BINARY;

    /** The manifest key that records a resource's content policy. */
    private static final String CONTENT_KIND = "contentKind";

    /** Pictures stay opaque even when their extension is textual (SVG) or looks like a module. */
    public static MetadataCloneContent classify(String path, String resourceKey)
    {
        if (resourceKey != null && (resourceKey.startsWith(MetadataClonePlan.PICTURE_CONTENT_KEY)
            || resourceKey.endsWith("@picture")))
        {
            return BINARY;
        }
        String extension = path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        return switch (extension)
        {
            // EDT pictures, spreadsheet/geographical templates and opaque external properties.
            case "gif", "bmp", "png", "jpg", "jpeg", "zip", "svg", "ico", "tif", "tiff",
                "mxl", "mxs", "geo", "bin", "pdf", "cf", "cfe", "epf", "erf" -> BINARY;
            case "bsl", "mdo", "form", "dcs", "xml", "html", "htm", "txt", "rights",
                "css", "js", "json", "xsd" -> TEXT;
            // Unknown blob types must never become text through a permissive fallback.
            default -> BINARY;
        };
    }

    public void put(JsonObject resource)
    {
        resource.addProperty(CONTENT_KIND, name());
    }

    /** Older recovery manifests use the same policy, rather than a second extension filter. */
    public static MetadataCloneContent of(JsonObject resource)
    {
        if (resource.has(CONTENT_KIND))
        {
            return valueOf(resource.get(CONTENT_KIND).getAsString());
        }
        return classify(resource.get("file").getAsString(),
            resource.has("pictureContent") && resource.get("pictureContent").getAsBoolean() ? "@picture" : null);
    }

    /** All resources are hashed as raw bytes, with bounded memory and no character decoding. */
    public String hash(InputStream input) throws IOException
    {
        try
        {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[16 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1)
            {
                digest.update(buffer, 0, count);
            }
            return Base64.getEncoder().encodeToString(digest.digest());
        }
        catch (java.security.NoSuchAlgorithmException e)
        {
            throw new IllegalStateException(e);
        }
    }
}
