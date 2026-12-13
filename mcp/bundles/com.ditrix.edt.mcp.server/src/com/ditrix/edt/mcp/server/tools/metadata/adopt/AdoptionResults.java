/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.adopt;

import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionTransaction.AdoptionChanges;
import com.ditrix.edt.mcp.server.utils.Pagination;

public final class AdoptionResults
{
    private AdoptionResults() { }

    /** Output key: the extension project the object was adopted into. */
    public static final String KEY_EXTENSION_PROJECT = "extensionProject"; //$NON-NLS-1$

    /** Output key: the object's belonging marker (ADOPTED). */
    public static final String KEY_OBJECT_BELONGING = "objectBelonging"; //$NON-NLS-1$

    /** Output key: whether the change was exported to disk. */
    public static final String KEY_PERSISTED = "persisted"; //$NON-NLS-1$

    public static final String KEY_CASCADED_OBJECTS = "cascadedObjects"; //$NON-NLS-1$
    public static final String KEY_CASCADED_COUNT = "cascadedCount"; //$NON-NLS-1$
    public static final String KEY_CASCADE_ATTRIBUTION = "cascadeAttribution"; //$NON-NLS-1$
    public static final String KEY_WARNING = "warning"; //$NON-NLS-1$

    static String withPictures(ToolResult result, List<String> found, List<String> adopted,
        List<String> alreadyPresent, Collection<String> unresolved)
    {
        return result.put("dependencies", Map.of("commonPictures", Map.of( //$NON-NLS-1$ //$NON-NLS-2$
            "found", found, "adopted", adopted, //$NON-NLS-1$ //$NON-NLS-2$
            "alreadyPresent", alreadyPresent, "unresolved", List.copyOf(unresolved)))).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    static ToolResult alreadyAdoptedPayload(AdoptionSource source, String extName, String mappingNote)
    {
        String message = "'" + source.fqn + "' is already adopted in extension '" + extName + "'."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return ToolResult.success()
            .put(McpKeys.ACTION, "alreadyAdopted") //$NON-NLS-1$
            .put("fqn", source.fqn) //$NON-NLS-1$
            .put(KEY_EXTENSION_PROJECT, extName)
            .put(KEY_OBJECT_BELONGING, "ADOPTED") //$NON-NLS-1$
            .put(KEY_PERSISTED, true)
            .put(McpKeys.MESSAGE, mappingNote == null ? message : message + " " + mappingNote); //$NON-NLS-1$
    }

    static ToolResult adoptedPayload(AdoptionSource source, String extName, boolean persisted, String mappingNote)
    {
        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, "adopted") //$NON-NLS-1$
            .put("fqn", source.fqn) //$NON-NLS-1$
            .put(KEY_EXTENSION_PROJECT, extName)
            .put(KEY_OBJECT_BELONGING, "ADOPTED") //$NON-NLS-1$
            .put(KEY_PERSISTED, persisted);
        if (mappingNote != null)
        {
            result.put(McpKeys.MESSAGE, mappingNote);
        }
        return result;
    }

    /**
     * The refusal for a source the platform reports as not adoptable, naming it the way every result
     * of the call does.
     *
     * @param source the resolved source
     * @return the error JSON
     */
    public static String notAdoptableError(AdoptionSource source)
    {
        return ToolResult.error("'" + source.fqn + "' cannot be adopted into an extension " //$NON-NLS-1$ //$NON-NLS-2$
            + "(the platform reports it is not adoptable).").toJson(); //$NON-NLS-1$
    }

    /**
     * The success of an adoption that was not needed: the source is adopted in {@code extName}
     * already. The copy is named by the source's address - it keeps the source's Name; {@code bmGetFqn()}
     * of an adopted object is never asked, because for a MEMBER (a form, an attribute) it is not a top
     * object and throws ("may be called on top objects only"). A mapping note is appended to the message,
     * never put in its place.
     *
     * @param source the resolved source
     * @param extName the extension project's name
     * @param mappingNote the {@link AdoptionMapping#byNameMappingNote}, or {@code null}
     * @return the success JSON
     */
    public static String alreadyAdoptedResult(AdoptionSource source, String extName, String mappingNote)
    {
        return alreadyAdoptedPayload(source, extName, mappingNote).toJson();
    }

    /**
     * The success of an adoption that ran, naming the adopted copy by the source's address for the
     * reason given at {@link #alreadyAdoptedResult}.
     *
     * @param source the resolved source
     * @param extName the extension project's name
     * @param persisted whether the platform accepted a save task for the change
     * @param mappingNote the {@link AdoptionMapping#byNameMappingNote}, or {@code null} for a copy mapped by ID
     * @return the success JSON
     */
    public static String adoptedResult(AdoptionSource source, String extName, boolean persisted, String mappingNote)
    {
        return adoptedResult(source, extName, persisted, mappingNote, Collections.emptyList());
    }

    /** Same result with the measured additional top objects; no new fields for an ordinary adoption. */
    public static String adoptedResult(AdoptionSource source, String extName, boolean persisted, String mappingNote,
        List<String> cascaded)
    {
        return adoptedResult(source, extName, persisted, mappingNote,
            new AdoptionChanges(Collections.emptyList(), cascaded));
    }

    /** A committed write stays successful even when its additional scope could not be read. */
    public static String adoptedResult(AdoptionSource source, String extName, boolean persisted, String mappingNote,
        AdoptionChanges changes)
    {
        ToolResult result = adoptedPayload(source, extName, persisted, mappingNote);
        putCascade(result, changes);
        return result.toJson();
    }

    static void putCascade(ToolResult result, AdoptionChanges changes)
    {
        if (changes.warning != null)
        {
            result.put(KEY_CASCADE_ATTRIBUTION, "unavailable").put(KEY_WARNING, changes.warning); //$NON-NLS-1$
        }
        else if (!changes.cascaded.isEmpty())
        {
            result.put(KEY_CASCADED_OBJECTS, changes.cascaded.subList(0,
                Math.min(changes.cascaded.size(), Pagination.DEFAULT_LIMIT)))
                .put(KEY_CASCADED_COUNT, changes.cascaded.size());
        }
    }
}
