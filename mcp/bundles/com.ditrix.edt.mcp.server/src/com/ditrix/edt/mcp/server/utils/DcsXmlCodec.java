/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;


import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.OutputSizeGuard;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com._1c.g5.v8.dt.core.platform.IResourceLookup;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.util.DcsV8Serializer;
import com._1c.g5.wiring.ServiceAccess;

/** Lossless XML serialization and detached-schema import through EDT's native DCS serializer. */
public final class DcsXmlCodec
{
    /** Default raw XML characters requested per page; the serialized envelope is measured separately. */
    public static final int DEFAULT_CHUNK_CHARS = 40_000;

    /**
     * The protocol may append a bounded userSignal after this envelope is measured. Its maximum
     * serialized growth is 48 fixed characters plus 512 message characters times the six-character
     * worst-case JSON escape, or 3,120 characters; reserve that exact amount so the augmented text
     * fallback remains within {@link OutputSizeGuard#MAX_CONTENT_CHARS}.
     */
    private static final int MAX_XML_PAGE_ENVELOPE_CHARS = OutputSizeGuard.MAX_CONTENT_CHARS
        - McpConstants.MAX_USER_SIGNAL_JSON_AUGMENTATION_CHARS;

    private static final String LINE_SEPARATOR = "\n"; //$NON-NLS-1$

    private final DcsV8Serializer serializer;
    private final IDtProject dtProject;

    DcsXmlCodec(DcsV8Serializer serializer, IDtProject dtProject)
    {
        this.serializer = serializer;
        this.dtProject = dtProject;
    }

    /** Resolves the project services required by {@link DcsV8Serializer}. */
    public static ResolveResult resolve(IProject project)
    {
        if (project == null)
        {
            return ResolveResult.failure("The EDT project is unavailable for DCS XML processing. " //$NON-NLS-1$
                + "Re-open the project and retry."); //$NON-NLS-1$
        }
        IDtProjectManager dtProjectManager = EdtAccess.projects().getDtProjectManager();
        IV8ProjectManager v8ProjectManager = EdtAccess.projects().getV8ProjectManager();
        IDtProject dtProject = dtProjectManager == null ? null : dtProjectManager.getDtProject(project);
        IV8Project v8Project = v8ProjectManager == null ? null : v8ProjectManager.getProject(project);
        IResourceLookup resourceLookup;
        try
        {
            resourceLookup = ServiceAccess.get(IResourceLookup.class);
        }
        catch (RuntimeException e)
        {
            return ResolveResult.failure("EDT's IResourceLookup service is unavailable for DCS XML " //$NON-NLS-1$
                + "processing: " + exceptionMessage(e) + ". Re-open the project and retry."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (dtProject == null || v8Project == null || v8Project.getVersion() == null
            || resourceLookup == null)
        {
            return ResolveResult.failure("EDT services needed for DCS XML processing are unavailable " //$NON-NLS-1$
                + "(DT project, platform version, or IResourceLookup). Wait for the project to finish " //$NON-NLS-1$
                + "loading, then retry."); //$NON-NLS-1$
        }
        return ResolveResult.success(new DcsXmlCodec(
            new DcsV8Serializer(dtProject, v8Project.getVersion(), resourceLookup), dtProject));
    }

    /** Serializes one attached schema while the caller keeps it inside a BM read boundary. */
    public XmlResult serialize(DataCompositionSchema schema)
    {
        if (schema == null)
        {
            schema = com._1c.g5.v8.dt.dcs.model.schema.DcsFactory.eINSTANCE.createDataCompositionSchema();
        }
        try (ByteArrayOutputStream output = new ByteArrayOutputStream())
        {
            serializer.serializeXML(schema, output, LINE_SEPARATOR, dtProject);
            return XmlResult.success(output.toString(StandardCharsets.UTF_8));
        }
        catch (Exception e)
        {
            return XmlResult.failure("EDT could not serialize the DataCompositionSchema as XML: " //$NON-NLS-1$
                + exceptionMessage(e) + ". Re-open or clean the project, then retry format='xml'."); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Builds one JSON envelope for a lossless XML transfer. The candidate chunk is serialized first;
     * if JSON escaping makes the envelope exceed {@link OutputSizeGuard#MAX_CONTENT_CHARS}, a binary
     * search shrinks the chunk to the largest UTF-16-safe boundary that fits. Consequently the
     * content guard is a no-op even when a client receives the JSON tool result through its text
     * fallback channel.
     *
     * @param xml complete serialized DCS XML
     * @param hash current 20-character DCS structural hash
     * @param offset requested zero-based UTF-16 offset
     * @param limit requested maximum chunk length in UTF-16 characters
     * @return serialized JSON envelope whose length cannot exceed the content budget
     */
    public static String serializePageEnvelope(String xml, String hash, int offset, int limit)
    {
        return DcsXmlPages.serializePageEnvelope(xml, hash, offset, limit, MAX_XML_PAGE_ENVELOPE_CHARS);
    }

    /** Returns an end boundary at or before {@code end} without splitting a surrogate pair. */
    public static int safeEndAtOrBefore(String value, int start, int end)
    {
        int bounded = Math.max(start, Math.min(end, value.length()));
        if (bounded > start && bounded < value.length()
            && Character.isHighSurrogate(value.charAt(bounded - 1))
            && Character.isLowSurrogate(value.charAt(bounded)))
        {
            return bounded - 1;
        }
        return bounded;
    }

    /** Deserializes XML to the detached schema returned by EDT's native serializer. */
    public SchemaResult deserialize(String xml)
    {
        if (xml == null || xml.trim().isEmpty())
        {
            return SchemaResult.failure(invalidXmlError("body.xml is empty")); //$NON-NLS-1$
        }
        try (ByteArrayInputStream input = new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)))
        {
            DataCompositionSchema schema = serializer.deserializeXML(input);
            if (schema == null)
            {
                return SchemaResult.failure(invalidXmlError(
                    "body.xml does not contain a DataCompositionSchema root")); //$NON-NLS-1$
            }
            return SchemaResult.success(schema);
        }
        catch (Exception e)
        {
            return SchemaResult.failure(invalidXmlError("body.xml is malformed or is not valid EDT DCS XML: " //$NON-NLS-1$
                + exceptionMessage(e)));
        }
    }

    /** Shared recovery for rejected XML, before mutation or after the caller rolls its transaction back. */
    public static String invalidXmlError(String diagnostic)
    {
        return diagnostic + ". Remove or correct the invalid element or XML syntax at the reported line " //$NON-NLS-1$
            + "(if provided), then retry with the complete DataCompositionSchema XML. " //$NON-NLS-1$
            + "Read the current schema with dcs action='get', type='schema', format='xml' " //$NON-NLS-1$
            + "if needed; nothing was written."; //$NON-NLS-1$
    }

    /**
     * Replaces every serializable root feature while retaining the target's attached BM top-object identity.
     * The imported schema is detached; attaching it over the existing external-property top object would risk
     * losing that object's FQN. A deep EMF copy preserves every containment and internal cross-reference, and
     * detaching the copied root features before attachment keeps BM's storage switch from leaving
     * stale references in a temporary parent.
     */
    public static void replaceContent(DataCompositionSchema target, DataCompositionSchema imported)
    {
        if (target == null || imported == null)
        {
            throw new IllegalArgumentException("Both target and imported DCS schemas are required"); //$NON-NLS-1$
        }
        EcoreUtil.Copier copier = new EcoreUtil.Copier(true, true);
        EObject copied = copier.copy(imported);
        copier.copyReferences();
        for (EStructuralFeature feature : target.eClass().getEAllStructuralFeatures())
        {
            if (!feature.isChangeable() || feature.isDerived() || feature.isTransient())
            {
                continue;
            }
            DcsXmlReplacement.replaceFeature(target, copied, feature);
        }
    }

    private static String exceptionMessage(Throwable error)
    {
        String message = error.getMessage();
        return message == null || message.trim().isEmpty() ? error.getClass().getSimpleName() : message;
    }

    /** Resolved codec or an actionable service-resolution error. */
    public static final class ResolveResult
    {
        private final DcsXmlCodec codec;
        private final String error;

        private ResolveResult(DcsXmlCodec codec, String error)
        {
            this.codec = codec;
            this.error = error;
        }

        private static ResolveResult success(DcsXmlCodec codec)
        {
            return new ResolveResult(codec, null);
        }

        private static ResolveResult failure(String error)
        {
            return new ResolveResult(null, error);
        }

        public boolean isSuccess()
        {
            return error == null;
        }

        public DcsXmlCodec codec()
        {
            return codec;
        }

        public String error()
        {
            return error;
        }
    }

    /** Serialized XML or an actionable serializer error. */
    public static final class XmlResult
    {
        private final String xml;
        private final String error;

        private XmlResult(String xml, String error)
        {
            this.xml = xml;
            this.error = error;
        }

        private static XmlResult success(String xml)
        {
            return new XmlResult(xml, null);
        }

        private static XmlResult failure(String error)
        {
            return new XmlResult(null, error);
        }

        public boolean isSuccess()
        {
            return error == null;
        }

        public String xml()
        {
            return xml;
        }

        public String error()
        {
            return error;
        }
    }

    /** Detached schema or an actionable deserialization error. */
    public static final class SchemaResult
    {
        private final DataCompositionSchema schema;
        private final String error;

        private SchemaResult(DataCompositionSchema schema, String error)
        {
            this.schema = schema;
            this.error = error;
        }

        private static SchemaResult success(DataCompositionSchema schema)
        {
            return new SchemaResult(schema, null);
        }

        private static SchemaResult failure(String error)
        {
            return new SchemaResult(null, error);
        }

        public boolean isSuccess()
        {
            return error == null;
        }

        public DataCompositionSchema schema()
        {
            return schema;
        }

        public String error()
        {
            return error;
        }
    }
}
