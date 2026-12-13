/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.symbol;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.nodemodel.ICompositeNode;
import org.eclipse.xtext.nodemodel.ILeafNode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.resource.EObjectAtOffsetHelper;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.resource.XtextResource;
import org.eclipse.xtext.ui.editor.model.IXtextDocument;
import org.eclipse.xtext.util.concurrent.IUnitOfWork;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.BslModuleUtils;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;

/** Resolves the model object at a live document offset. */
final class SymbolModel
{
    private SymbolModel()
    {
    }

    // Dummy URI with a .bsl extension, used to look up the BSL IResourceServiceProvider
    // from the Xtext registry. The registry keys on the file extension, not the path, so
    // this reuses the single shared constant in BslModuleUtils (FindReferencesTool uses
    // the same one) rather than re-declaring a local copy.
    private static final URI BSL_LOOKUP_URI = BslModuleUtils.BSL_LOOKUP_URI;

    /**
     * Runs the Level-2 EObject analysis inside the Xtext document's read-only
     * transaction. Returns {@code null} when the document or the parsed resource
     * is unavailable, matching the previous inline behaviour (the caller then
     * falls through to the next resolution step).
     */
    static String resolveEObjectInfoFromDocument(IXtextDocument xtextDocument, int offset) throws Exception
    {
        if (xtextDocument == null)
        {
            return null;
        }
        return xtextDocument.readOnly(new IUnitOfWork<String, XtextResource>()
        {
            @Override
            public String exec(XtextResource resource) throws Exception
            {
                if (resource == null)
                {
                    return null;
                }
                return resolveEObjectInfo(resource, offset);
            }
        });
    }

    /**
     * Resolves the EObject at the given offset and builds info string.
     * Called within IXtextDocument.readOnly() context.
     */
    private static String resolveEObjectInfo(XtextResource resource, int offset)
    {
        try
        {
            // Get EObjectAtOffsetHelper from the language service provider
            EObjectAtOffsetHelper offsetHelper = getOffsetHelper();

            if (offsetHelper != null)
            {
                // Try resolveElementAt first (resolves cross-references)
                EObject element = offsetHelper.resolveElementAt(resource, offset);
                if (element != null)
                {
                    return SymbolMarkdown.buildEObjectInfo(element);
                }

                // Try resolveContainedElementAt (gets containing element)
                element = offsetHelper.resolveContainedElementAt(resource, offset);
                if (element != null)
                {
                    return SymbolMarkdown.buildEObjectInfo(element);
                }
            }

            // Fallback: find leaf node directly
            return resolveLeafNodeInfo(resource, offset);
        }
        catch (Exception e)
        {
            Log.warning("EObject resolution failed: " + e.getMessage()); //$NON-NLS-1$
        }

        return null;
    }

    /**
     * Fallback for {@link #resolveEObjectInfo}: locates the leaf node at {@code offset}
     * directly via the parse result and builds info for its semantic element, or a bare
     * token table when no semantic element is available. Returns {@code null} when no
     * leaf node can be found.
     */
    private static String resolveLeafNodeInfo(XtextResource resource, int offset)
    {
        ICompositeNode rootNode = resource.getParseResult() != null
            ? resource.getParseResult().getRootNode() : null;
        if (rootNode != null)
        {
            ILeafNode leafNode = NodeModelUtils.findLeafNodeAtOffset(rootNode, offset);
            if (leafNode != null)
            {
                EObject semanticElement = NodeModelUtils.findActualSemanticObjectFor(leafNode);
                if (semanticElement != null)
                {
                    return SymbolMarkdown.buildEObjectInfo(semanticElement);
                }

                // Return at least token info
                StringBuilder sb = new StringBuilder();
                sb.append(MarkdownUtils.tableHeader(SymbolMarkdown.PROPERTY, SymbolMarkdown.VALUE));
                sb.append(SymbolInfoService.codeCell("Token", leafNode.getText())); //$NON-NLS-1$
                String grammar = leafNode.getGrammarElement() != null
                    ? leafNode.getGrammarElement().eClass().getName() : "-"; //$NON-NLS-1$
                sb.append(SymbolInfoService.cell("Grammar", grammar)); //$NON-NLS-1$
                return sb.toString();
            }
        }
        return null;
    }

    /**
     * Gets EObjectAtOffsetHelper from the Xtext language service provider.
     */
    private static EObjectAtOffsetHelper getOffsetHelper()
    {
        try
        {
            IResourceServiceProvider rsp = IResourceServiceProvider.Registry.INSTANCE
                .getResourceServiceProvider(BSL_LOOKUP_URI);
            if (rsp != null)
            {
                return rsp.get(EObjectAtOffsetHelper.class);
            }
        }
        catch (Exception e)
        {
            Log.warning("Could not get EObjectAtOffsetHelper: " + e.getMessage()); //$NON-NLS-1$
        }

        // Fallback: create new instance
        return new EObjectAtOffsetHelper();
    }
}
