/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.symbol;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.nodemodel.ICompositeNode;
import org.eclipse.xtext.nodemodel.ILeafNode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;

import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.tools.symbol.SymbolInfoService.Outcome;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;

/** Maps on-disk source positions to model nodes for the editor fallback. */
final class SymbolFile
{
    private SymbolFile()
    {
    }

    static Outcome resolve(Module module, int offset)
    {
        // Find node at offset
        ICompositeNode rootNode = NodeModelUtils.getNode(module);
        if (rootNode == null)
        {
            return null;
        }

        ILeafNode leafNode = NodeModelUtils.findLeafNodeAtOffset(rootNode, offset);
        if (leafNode == null)
        {
            return null;
        }

        EObject semanticElement = NodeModelUtils.findActualSemanticObjectFor(leafNode);

        if (semanticElement != null)
        {
            return Outcome.value(SymbolMarkdown.buildEObjectInfo(semanticElement));
        }

        StringBuilder sb = new StringBuilder();
        sb.append(MarkdownUtils.tableHeader(SymbolMarkdown.PROPERTY, SymbolMarkdown.VALUE));
        sb.append(SymbolInfoService.codeCell("Token", leafNode.getText())); //$NON-NLS-1$
        return Outcome.value(sb.toString());
    }

    /**
     * Computes a 0-based character offset into {@code content} for the given 1-based
     * {@code line}/{@code column}, honouring the file's actual CR/LF/CRLF terminators
     * (so it matches the document the EMF parser saw).
     */
    static int computeOffset(String content, int line, int column)
    {
        int offset = 0;
        int currentLine = 1;
        for (int i = 0; i < content.length() && currentLine < line; i++)
        {
            char ch = content.charAt(i);
            if (ch == '\r')
            {
                currentLine++;
                // Skip \n after \r (CRLF)
                if (i + 1 < content.length() && content.charAt(i + 1) == '\n')
                {
                    i++; // NOSONAR deliberate CR/LF offset arithmetic; the extra loop-counter advance is intentional
                }
            }
            else if (ch == '\n')
            {
                currentLine++;
            }
            offset = i + 1;
        }
        offset += Math.max(0, column - 1);
        return offset;
    }
}
