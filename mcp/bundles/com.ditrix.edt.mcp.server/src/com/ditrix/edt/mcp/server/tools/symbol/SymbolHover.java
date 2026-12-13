/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.symbol;

import org.eclipse.jface.text.IRegion;
import org.eclipse.jface.text.ITextHover;
import org.eclipse.jface.text.ITextHoverExtension2;
import org.eclipse.jface.text.source.Annotation;
import org.eclipse.jface.text.source.ISourceViewer;
import org.eclipse.xtext.ui.editor.hover.AnnotationWithQuickFixesHover.AnnotationInfo;
import org.eclipse.xtext.ui.editor.model.IXtextDocument;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ReflectionUtils;

import io.github.furstenheim.CopyDown;

/** Converts editor hovers and annotations into symbol documentation. */
final class SymbolHover
{

    // Lazy-initialized CopyDown instance for HTML-to-Markdown conversion (thread-confined to UI thread)
    CopyDown copyDown; //$NON-NLS-1$

    /**
     * Tries to get hover information from the editor's text hover mechanism.
     * Uses reflection to access the configured ITextHover from the source viewer.
     */
    String tryGetHoverInfo(ISourceViewer sourceViewer, int offset)
    {
        try
        {
            // Try to get ITextHover from source viewer internals
            // TextViewer stores hovers in fTextHoverManager or via SourceViewerConfiguration
            ITextHover textHover = getTextHoverViaReflection(sourceViewer, offset);
            if (textHover == null)
            {
                return null;
            }

            IRegion hoverRegion = textHover.getHoverRegion(sourceViewer, offset);
            if (hoverRegion == null)
            {
                return null;
            }

            return readHover(textHover, sourceViewer, hoverRegion, offset);
        }
        catch (Exception e)
        {
            Log.warning("Could not get hover info; using symbol information: " + PlatformFailures.describe(e)); //$NON-NLS-1$
        }

        return null;
    }

    private String readHover(ITextHover textHover, ISourceViewer sourceViewer, IRegion hoverRegion,
        int offset) throws Exception
    {
        if (textHover instanceof ITextHoverExtension2 extension)
        {
            Object info = extension.getHoverInfo2(sourceViewer, hoverRegion);
            if (info instanceof AnnotationInfo)
            {
                return getAnnotationHoverInfo(info, sourceViewer, offset);
            }
            String text = info == null ? null : extractHoverContent(info);
            if (text != null && !text.isEmpty())
            {
                return cleanHtmlToMarkdown(text);
            }
        }
        // Fallback to basic getHoverInfo
        @SuppressWarnings("deprecation")
        String hoverInfo = textHover.getHoverInfo(sourceViewer, hoverRegion);
        if (hoverInfo != null && !hoverInfo.isEmpty())
        {
            return cleanHtmlToMarkdown(hoverInfo);
        }
        return null;
    }

    private String getAnnotationHoverInfo(Object info, ISourceViewer viewer, int offset) throws Exception
    {
        String message = null;
        try
        {
            message = SymbolInfoService.meaningfulOrNull(extractHoverContent(info));
        }
        catch (Exception e)
        {
            Log.warning("Could not read annotation hover; using symbol information: " + PlatformFailures.describe(e)); //$NON-NLS-1$
        }

        String symbol = viewer.getDocument() instanceof IXtextDocument document
            ? SymbolModel.resolveEObjectInfoFromDocument(document, offset) : null;
        if (symbol == null && message == null)
        {
            return null;
        }
        String annotation = "### Annotation\n\n" + (message != null ? message : "Message unavailable."); //$NON-NLS-1$ //$NON-NLS-2$
        return symbol != null ? symbol + "\n\n" + annotation : annotation; //$NON-NLS-1$
    }

    /**
     * Gets the ITextHover from the source viewer via reflection.
     * The TextViewer class stores hovers internally and provides a protected getTextHover method.
     */
    private ITextHover getTextHoverViaReflection(ISourceViewer sourceViewer, int offset)
    {
        try
        {
            // Try to invoke the protected getTextHover(int, int) method
            java.lang.reflect.Method getTextHoverMethod =
                ReflectionUtils.findMethod(sourceViewer.getClass(),
                    "getTextHover", int.class, int.class); //$NON-NLS-1$
            if (getTextHoverMethod != null)
            {
                getTextHoverMethod.setAccessible(true); // NOSONAR reflective access is required (EDT internals, no Require-Bundle)
                Object result = getTextHoverMethod.invoke(sourceViewer, offset, 0);
                if (result instanceof ITextHover)
                {
                    return (ITextHover) result;
                }
            }

            // Alternative: try to get fTextHover field
            Object hoverField = ReflectionUtils.getFieldValue(sourceViewer, "fTextHover"); //$NON-NLS-1$
            if (hoverField instanceof ITextHover)
            {
                return (ITextHover) hoverField;
            }
        }
        catch (Exception e)
        {
            Log.warning("Reflection access to text hover failed: " + e.getMessage()); //$NON-NLS-1$
        }

        return null;
    }

    /**
     * Extracts string content from hover info object.
     * The object may be a String, or an Xtext-specific hover information object
     * that contains HTML content.
     */
    private String extractHoverContent(Object hoverInfo) throws Exception
    {
        if (hoverInfo instanceof String)
        {
            return (String) hoverInfo;
        }

        if (hoverInfo instanceof AnnotationInfo)
        {
            // BslAnnotationInfo inherits AnnotationInfo.annotation; EDT renders annotation.getText().
            Object annotation = ReflectionUtils.getFieldValue(hoverInfo, "annotation"); //$NON-NLS-1$
            if (annotation instanceof Annotation marker)
            {
                return marker.getText();
            }
            throw new IllegalStateException("Annotation hover has no readable annotation field"); //$NON-NLS-1$
        }

        return extractRichContent(hoverInfo);
    }

    private String extractRichContent(Object hoverInfo) throws Exception
    {
        if (ReflectionUtils.findMethod(hoverInfo.getClass(), "getHtml") != null) //$NON-NLS-1$
        {
            try
            {
                Object html = ReflectionUtils.invokeMethod(hoverInfo, "getHtml"); //$NON-NLS-1$
                if (html instanceof String)
                {
                    return (String) html;
                }
            }
            catch (Exception e)
            {
                Log.warning("Could not read hover getHtml; trying remaining content: " //$NON-NLS-1$
                    + PlatformFailures.describe(e));
            }
        }
        if (ReflectionUtils.findMethod(hoverInfo.getClass(), "getInputElement") != null) //$NON-NLS-1$
        {
            try
            {
                Object inputElement = ReflectionUtils.invokeMethod(hoverInfo, "getInputElement"); //$NON-NLS-1$
                if (inputElement != null)
                {
                    return SymbolInfoService.meaningfulOrNull(inputElement.toString());
                }
            }
            catch (Exception e)
            {
                Log.warning("Could not read hover getInputElement; trying remaining content: " //$NON-NLS-1$
                    + PlatformFailures.describe(e));
            }
        }
        return SymbolInfoService.meaningfulOrNull(hoverInfo.toString());
    }

    /**
     * Converts HTML content to Markdown format using CopyDown library.
     * Follows the same pattern as GetContentAssistTool.cleanHtmlContent().
     */
    private String cleanHtmlToMarkdown(String html)
    {
        if (SymbolInfoService.meaningfulOrNull(html) == null)
        {
            return null;
        }

        try
        {
            // Remove <style> blocks before conversion
            String cleaned = html.replaceAll("(?s)<style[^>]*>.*?</style>", ""); //$NON-NLS-1$ //$NON-NLS-2$

            // Convert HTML to Markdown using CopyDown library (lazy init)
            if (copyDown == null)
            {
                copyDown = new CopyDown();
            }
            String markdown = copyDown.convert(cleaned);

            // Normalize excessive line breaks
            markdown = markdown.replaceAll("\n{3,}", "\n\n"); //$NON-NLS-1$ //$NON-NLS-2$

            return SymbolInfoService.meaningfulOrNull(markdown.trim());
        }
        catch (Exception e)
        {
            Log.error("Error converting HTML to Markdown", e); //$NON-NLS-1$
            // Fallback: just strip tags
            return SymbolInfoService.meaningfulOrNull(html.replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        }
    }
}
