/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.tools.dcs.DcsSchemaExport.WriteOutcome;
import com.ditrix.edt.mcp.server.tools.dcs.DcsSchemaMutation.XmlImport;
import com.ditrix.edt.mcp.server.tools.dcs.DcsTransactionServices.DcsWriteFailure;
import com.ditrix.edt.mcp.server.tools.dcs.DcsWriteServices.WriteOperation;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com.ditrix.edt.mcp.server.utils.DcsHash;
import com.ditrix.edt.mcp.server.utils.DcsMutationGuard;
import com.ditrix.edt.mcp.server.utils.DcsReadProjection;
import com.ditrix.edt.mcp.server.utils.DcsSchemaContent;
import com.ditrix.edt.mcp.server.utils.DcsXmlCodec;
import com.ditrix.edt.mcp.server.utils.DcsXmlRoundTripComparator;

/** Replaces a schema with submitted XML and verifies that the model preserves it. */
final class DcsXmlMutation
{
    private DcsXmlMutation() { }

    static WriteOutcome commitXml(WriteOperation request, IBmTransaction tx, DcsSchemaContent.ResolveResult content,
        XmlImport xml)
    {
        DcsXmlCodec.replaceContent(content.schema(), xml.schema());
        EObject attached = tx.getTopObjectByFqn(content.contentFqn());
        if (!(attached instanceof DataCompositionSchema))
        {
            throw DcsWriteFailure.message("XML replacement was refused because EDT " //$NON-NLS-1$
                + "did not retain the schema at '" + content.contentFqn() //$NON-NLS-1$
                + "'. Re-open or clean the project and retry; nothing was written."); //$NON-NLS-1$
        }
        var attachedSchema =
            (DataCompositionSchema)attached;
        String modelError = DcsMutationGuard.xmlReplaceError(xml.schema(),
            attachedSchema, request.address());
        if (modelError != null) throw DcsWriteFailure.message(modelError);
        DcsXmlCodec.XmlResult serialized = xml.codec().serialize(attachedSchema);
        if (!serialized.isSuccess())
        {
            throw DcsWriteFailure.message("XML replacement was refused because EDT " //$NON-NLS-1$
                + "could not re-serialize the imported schema for its loss check: " //$NON-NLS-1$
                + serialized.error());
        }
        verifyXmlRoundTrip(request, xml.submitted(), serialized);
        return new WriteOutcome(DcsHash.compute(attachedSchema), content.contentFqn(),
            null, false, DcsReadProjection.schemaCounts(attachedSchema));
    }

    private static void verifyXmlRoundTrip(WriteOperation request, String detachedSubmittedXml, DcsXmlCodec.XmlResult serialized)
    {
        String missing;
        try
        {
            missing = DcsXmlRoundTripComparator.firstMissingPath(
                detachedSubmittedXml, serialized.xml());
        }
        catch (IllegalArgumentException e)
        {
            throw DcsWriteFailure.message(DcsXmlCodec.invalidXmlError(
                "XML replacement was refused because its deserialize/serialize loss check failed: " //$NON-NLS-1$
                + e.getMessage()));
        }
        if (missing != null)
        {
            throw DcsWriteFailure.message(xmlRoundTripLossError(missing));
        }
    }

    static String xmlRoundTripLossError(String missing)
    {
        return "XML replacement was refused because EDT's " //$NON-NLS-1$
            + "deserialize/serialize round trip dropped or changed submitted XML content at '" //$NON-NLS-1$
            + missing + "'. Check the value, type and namespace at that path against " //$NON-NLS-1$
            + "EDT's DCS XML format and retry; nothing was written."; //$NON-NLS-1$
    }
}
