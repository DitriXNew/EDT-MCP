/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.symbol;

import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IRegion;
import org.eclipse.jface.text.ITextHover;
import org.eclipse.jface.text.ITextHoverExtension2;
import org.eclipse.jface.text.source.Annotation;
import org.eclipse.jface.text.source.ISourceViewer;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.ide.IDE;
import org.eclipse.xtext.nodemodel.ICompositeNode;
import org.eclipse.xtext.nodemodel.ILeafNode;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.resource.EObjectAtOffsetHelper;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.resource.XtextResource;
import org.eclipse.xtext.ui.editor.XtextEditor;
import org.eclipse.xtext.ui.editor.hover.AnnotationWithQuickFixesHover.AnnotationInfo;
import org.eclipse.xtext.ui.editor.model.IXtextDocument;
import org.eclipse.xtext.util.concurrent.IUnitOfWork;

import com._1c.g5.v8.dt.bsl.model.DynamicFeatureAccess;
import com._1c.g5.v8.dt.bsl.model.FormalParam;
import com._1c.g5.v8.dt.bsl.model.Function;
import com._1c.g5.v8.dt.bsl.model.Invocation;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.bsl.model.StaticFeatureAccess;

import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.utils.FrontMatter;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.ReflectionUtils;
import com.ditrix.edt.mcp.server.utils.BslModuleUtils;

import io.github.furstenheim.CopyDown;

/**
 * Domain service that resolves type/hover information for a symbol at a specific
 * position in a BSL file. Holds the logic extracted verbatim from
 * {@code GetSymbolInfoTool}: the live-workbench UI-thread editor/hover path and
 * the EMF model fallback, plus the Markdown table-cell helpers.
 */
public class SymbolInfoService
{
    // Dummy URI with a .bsl extension, used to look up the BSL IResourceServiceProvider
    // from the Xtext registry. The registry keys on the file extension, not the path, so
    // this reuses the single shared constant in BslModuleUtils (FindReferencesTool uses
    // the same one) rather than re-declaring a local copy.
    private static final URI BSL_LOOKUP_URI = BslModuleUtils.BSL_LOOKUP_URI;

    private static final String PROPERTY = "Property"; //$NON-NLS-1$
    private static final String VALUE = "Value"; //$NON-NLS-1$
    private static final String SYMBOL = "Symbol"; //$NON-NLS-1$
    private static final String IN_METHOD = "In method"; //$NON-NLS-1$
    private static final String EMF_TYPE = "EMF type"; //$NON-NLS-1$

    // Lazy-initialized CopyDown instance for HTML-to-Markdown conversion (thread-confined to UI thread)
    private CopyDown copyDown; //$NON-NLS-1$

    /**
     * Gets symbol info at the specified position.
     * Must run on UI thread to access editors.
     */
    public record Outcome(String text, String error, boolean canFallback)
    {
        static Outcome value(String text) { return new Outcome(meaningfulOrNull(text), null, false); }
        static Outcome failure(String message) { return new Outcome(null, message == null ? McpConstants.UNKNOWN_ERROR : message, false); }
        static Outcome unavailable(String message) { return new Outcome(null, message, true); }
    }

    public Outcome getSymbolInfo(String projectName, String filePath, int line, int column)
    {
        // Find the project
        ProjectContext ctx = ProjectContext.of(projectName);

        if (!ctx.exists())
        {
            return Outcome.failure(ProjectContext.notFoundMessage(projectName));
        }

        if (!ctx.isOpen())
        {
            return Outcome.failure("Project is closed: " + projectName); //$NON-NLS-1$
        }

        IProject project = ctx.project();

        // Build the full path: project/src/filePath
        IFile file;
        try
        {
            file = BslModuleUtils.resolveModuleFile(project, filePath);
        }
        catch (RuntimeException e)
        {
            Refusals.log("Failed to resolve module", e); //$NON-NLS-1$
            return Outcome.failure(e.getMessage());
        }

        if (file == null)
        {
            return Outcome.failure(BslModuleUtils.missingModule(filePath));
        }
        if (!file.exists())
        {
            return Outcome.failure("File not found: " + file.getProjectRelativePath().toString() + //$NON-NLS-1$
                   " in project " + projectName); //$NON-NLS-1$
        }

        final IFile targetFile = file;
        final int targetLine = line;
        final int targetColumn = column;

        AtomicReference<Outcome> resultRef = new AtomicReference<>();

        // Execute on UI thread
        ReadToolExecution.dispatch(() -> {
            try
            {
                Outcome result = executeOnUiThread(targetFile, targetLine, targetColumn);
                resultRef.set(result);
            }
            catch (Exception e)
            {
                Activator.logError("Error getting symbol info", e); //$NON-NLS-1$
                resultRef.set(Outcome.failure(String.valueOf(e.getMessage()).trim())); //$NON-NLS-1$
            }
        });

        Outcome result = resultRef.get();
        if (result == null || result.canFallback() || result.error() == null && result.text() == null)
        {
            Outcome emfResult = ReadToolExecution.readModel(project, "get_symbol_info",
                () -> getSymbolInfoViaEmf(project, filePath, targetLine, targetColumn));
            if (emfResult != null && (emfResult.text() != null || emfResult.error() != null)) result = emfResult;
        }
        if (result == null || result.error() == null && result.text() == null)
        {
            return Outcome.failure("Could not get symbol info");
        }
        if (result.error() != null) return result;

        FrontMatter fm = FrontMatter.create()
            .put("projectName", projectName) //$NON-NLS-1$
            .put("module", filePath) //$NON-NLS-1$
            .put("line", line) //$NON-NLS-1$
            .put("column", column); //$NON-NLS-1$

        return Outcome.value(fm.wrapContent(result.text()));
    }

    /**
     * Executes symbol info retrieval on UI thread.
     */
    private Outcome executeOnUiThread(IFile file, int line, int column) throws Exception // NOSONAR reflective per-kind dispatch; further decomposition deferred
    {
        if (!PlatformUI.isWorkbenchRunning()) { return Outcome.unavailable("No active workbench window"); }
        IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        if (window == null)
        {
            return Outcome.unavailable("No active workbench window"); //$NON-NLS-1$
        }

        IWorkbenchPage page = window.getActivePage();
        if (page == null)
        {
            return Outcome.unavailable("No active workbench page"); //$NON-NLS-1$
        }

        // Check if the editor is already open to avoid leaving extra tabs
        IEditorInput editorInput = new org.eclipse.ui.part.FileEditorInput(file);
        boolean wasAlreadyOpen = page.findEditor(editorInput) != null;

        // Open or activate the editor
        IEditorPart editorPart = IDE.openEditor(page, file, true);
        if (editorPart == null)
        {
            return Outcome.unavailable("Could not open editor for file"); //$NON-NLS-1$
        }

        try
        {
            // Check if it's an Xtext editor
            XtextEditor xtextEditor = editorPart.getAdapter(XtextEditor.class);
            if (xtextEditor == null)
            {
                return Outcome.failure("File is not a BSL module (not an Xtext editor)"); //$NON-NLS-1$
            }

            ISourceViewer sourceViewer = xtextEditor.getInternalSourceViewer();
            if (sourceViewer == null)
            {
                return Outcome.failure("Could not get source viewer"); //$NON-NLS-1$
            }

            IDocument document = sourceViewer.getDocument();
            if (document == null)
            {
                return Outcome.failure("Could not get document"); //$NON-NLS-1$
            }

            // Calculate offset from line and column (1-based to 0-based)
            int offset;
            try
            {
                int lineOffset = document.getLineOffset(line - 1);
                offset = lineOffset + column - 1;

                // Validate offset is within document
                if (offset < 0 || offset > document.getLength())
                {
                    return Outcome.failure("Position is outside document bounds"); //$NON-NLS-1$
                }
            }
            catch (BadLocationException e)
            {
                return Outcome.failure("Invalid line number: " + line); //$NON-NLS-1$
            }

            // Pre-check: verify there is a meaningful token at the position
            // This prevents EDT hover from returning contextual info for empty positions
            // (spaces, tabs, end of line, comment markers) which confuses AI agents
            if (!hasTokenAtPosition(document, offset, line))
            {
                return Outcome.value("No symbol at this position."); //$NON-NLS-1$
            }

            // === Level 1: Try hover ===
            String hoverResult = tryGetHoverInfo(sourceViewer, offset);
            if (hoverResult != null && !hoverResult.isEmpty())
            {
                return Outcome.value(hoverResult);
            }

            // === Level 2: EObject analysis ===
            String eobjectResult = resolveEObjectInfoFromDocument(xtextEditor.getDocument(), offset);
            if (eobjectResult != null && !eobjectResult.isEmpty())
            {
                return Outcome.value(eobjectResult);
            }

            // Nothing found at this position
            return Outcome.value("No symbol found at this position.\n"); //$NON-NLS-1$
        }
        finally
        {
            // Close the editor if we opened it (avoid tab pollution)
            if (!wasAlreadyOpen)
            {
                page.closeEditor(editorPart, false);
            }
        }
    }

    /**
     * Runs the Level-2 EObject analysis inside the Xtext document's read-only
     * transaction. Returns {@code null} when the document or the parsed resource
     * is unavailable, matching the previous inline behaviour (the caller then
     * falls through to the next resolution step).
     */
    private String resolveEObjectInfoFromDocument(IXtextDocument xtextDocument, int offset) throws Exception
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
     * Tries to get hover information from the editor's text hover mechanism.
     * Uses reflection to access the configured ITextHover from the source viewer.
     */
    private String tryGetHoverInfo(ISourceViewer sourceViewer, int offset)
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

            // Try ITextHoverExtension2 first (richer info)
            if (textHover instanceof ITextHoverExtension2)
            {
                Object info2 = ((ITextHoverExtension2) textHover).getHoverInfo2(sourceViewer, hoverRegion);
                if (info2 != null)
                {
                    if (info2 instanceof AnnotationInfo)
                    {
                        return getAnnotationHoverInfo(info2, sourceViewer, offset);
                    }
                    String infoStr = extractHoverContent(info2);
                    if (infoStr != null && !infoStr.isEmpty())
                    {
                        return cleanHtmlToMarkdown(infoStr);
                    }
                }
            }

            // Fallback to basic getHoverInfo
            @SuppressWarnings("deprecation")
            String hoverInfo = textHover.getHoverInfo(sourceViewer, hoverRegion);
            if (hoverInfo != null && !hoverInfo.isEmpty())
            {
                return cleanHtmlToMarkdown(hoverInfo);
            }
        }
        catch (Exception e)
        {
            Activator.logWarning("Could not get hover info; using symbol information: " + PlatformFailures.describe(e)); //$NON-NLS-1$
        }

        return null;
    }

    private String getAnnotationHoverInfo(Object info, ISourceViewer viewer, int offset) throws Exception
    {
        String message = null;
        try
        {
            message = meaningfulOrNull(extractHoverContent(info));
        }
        catch (Exception e)
        {
            Activator.logWarning("Could not read annotation hover; using symbol information: " + PlatformFailures.describe(e)); //$NON-NLS-1$
        }

        String symbol = viewer.getDocument() instanceof IXtextDocument document
            ? resolveEObjectInfoFromDocument(document, offset) : null;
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
            Activator.logWarning("Reflection access to text hover failed: " + e.getMessage()); //$NON-NLS-1$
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
                Activator.logWarning("Could not read hover getHtml; trying remaining content: " //$NON-NLS-1$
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
                    return meaningfulOrNull(inputElement.toString());
                }
            }
            catch (Exception e)
            {
                Activator.logWarning("Could not read hover getInputElement; trying remaining content: " //$NON-NLS-1$
                    + PlatformFailures.describe(e));
            }
        }
        return meaningfulOrNull(hoverInfo.toString());
    }

    /**
     * Drops blank content and bare object references, including Markdown-escaped references.
     */
    static String meaningfulOrNull(String s)
    {
        if (s == null || s.trim().isEmpty())
        {
            return null;
        }
        String unescaped = s.replace("\\", "").trim(); //$NON-NLS-1$ //$NON-NLS-2$
        return PlatformFailures.isObjectIdentity(unescaped) ? null : s;
    }

    /**
     * Resolves the EObject at the given offset and builds info string.
     * Called within IXtextDocument.readOnly() context.
     */
    private String resolveEObjectInfo(XtextResource resource, int offset)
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
                    return buildEObjectInfo(element);
                }

                // Try resolveContainedElementAt (gets containing element)
                element = offsetHelper.resolveContainedElementAt(resource, offset);
                if (element != null)
                {
                    return buildEObjectInfo(element);
                }
            }

            // Fallback: find leaf node directly
            return resolveLeafNodeInfo(resource, offset);
        }
        catch (Exception e)
        {
            Activator.logWarning("EObject resolution failed: " + e.getMessage()); //$NON-NLS-1$
        }

        return null;
    }

    /**
     * Fallback for {@link #resolveEObjectInfo}: locates the leaf node at {@code offset}
     * directly via the parse result and builds info for its semantic element, or a bare
     * token table when no semantic element is available. Returns {@code null} when no
     * leaf node can be found.
     */
    private String resolveLeafNodeInfo(XtextResource resource, int offset)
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
                    return buildEObjectInfo(semanticElement);
                }

                // Return at least token info
                StringBuilder sb = new StringBuilder();
                sb.append(MarkdownUtils.tableHeader(PROPERTY, VALUE));
                sb.append(codeCell("Token", leafNode.getText())); //$NON-NLS-1$
                String grammar = leafNode.getGrammarElement() != null
                    ? leafNode.getGrammarElement().eClass().getName() : "-"; //$NON-NLS-1$
                sb.append(cell("Grammar", grammar)); //$NON-NLS-1$
                return sb.toString();
            }
        }
        return null;
    }

    /**
     * Gets EObjectAtOffsetHelper from the Xtext language service provider.
     */
    private EObjectAtOffsetHelper getOffsetHelper()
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
            Activator.logWarning("Could not get EObjectAtOffsetHelper: " + e.getMessage()); //$NON-NLS-1$
        }

        // Fallback: create new instance
        return new EObjectAtOffsetHelper();
    }

    /**
     * Builds a markdown info table for the given EObject.
     * <p>
     * Package-private (not {@code private}) so the same-package unit test can drive the
     * pure per-kind formatting branches with in-memory {@code BslFactory}-built objects,
     * without a live workbench/editor. This mirrors the test seam used by
     * {@code AbstractMetadataFormatter}'s protected helpers.
     */
    String buildEObjectInfo(EObject element)
    {
        StringBuilder sb = new StringBuilder();
        sb.append(MarkdownUtils.tableHeader(PROPERTY, VALUE));

        if (element instanceof Method)
        {
            appendMethodInfo(sb, (Method) element);
        }
        else if (element instanceof FormalParam)
        {
            appendFormalParamInfo(sb, (FormalParam) element);
        }
        else if (element instanceof StaticFeatureAccess)
        {
            appendStaticFeatureAccessInfo(sb, (StaticFeatureAccess) element);
        }
        else if (element instanceof DynamicFeatureAccess)
        {
            appendDynamicFeatureAccessInfo(sb, (DynamicFeatureAccess) element);
        }
        else if (element instanceof Invocation)
        {
            appendInvocationInfo(sb, (Invocation) element);
        }
        else if (element instanceof Module)
        {
            sb.append("| **Kind** | Module |\n"); //$NON-NLS-1$
            sb.append(cell(EMF_TYPE, element.eClass().getName()));
        }
        else
        {
            appendGenericInfo(sb, element);
        }

        return sb.toString();
    }

    /**
     * Appends the {@link Method}-specific rows (symbol, kind, signature, export,
     * lines, parameters) to {@code sb}. Extracted verbatim from the
     * {@code instanceof Method} branch of {@link #buildEObjectInfo}.
     */
    private void appendMethodInfo(StringBuilder sb, Method method)
    {
        boolean isFunction = method instanceof Function;

        sb.append(codeCell(SYMBOL, method.getName()));
        sb.append("| **Kind** | ").append(isFunction ? "Function" : "Procedure").append(" |\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        sb.append(codeCell("Signature", BslModuleUtils.buildSignature(method))); //$NON-NLS-1$
        sb.append("| **Export** | ").append(method.isExport() ? "Yes" : "No").append(" |\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        int startLine = BslModuleUtils.getStartLine(method);
        int endLine = BslModuleUtils.getEndLine(method);
        if (startLine > 0)
        {
            sb.append("| **Lines** | ").append(startLine); //$NON-NLS-1$
            if (endLine > startLine)
            {
                sb.append(" - ").append(endLine); //$NON-NLS-1$
            }
            sb.append(" |\n"); //$NON-NLS-1$
        }

        // Parameters
        String params = BslModuleUtils.buildParamsString(method);
        if (params != null && !params.isEmpty())
        {
            sb.append(cell("Parameters", params)); //$NON-NLS-1$
        }
    }

    /**
     * Appends the {@link FormalParam}-specific rows (symbol, kind, by-value, containing
     * method) to {@code sb}. Extracted verbatim from the {@code instanceof FormalParam}
     * branch of {@link #buildEObjectInfo}.
     */
    private void appendFormalParamInfo(StringBuilder sb, FormalParam param)
    {
        sb.append(codeCell(SYMBOL, param.getName()));
        sb.append("| **Kind** | Parameter |\n"); //$NON-NLS-1$
        sb.append("| **ByValue** | ").append(param.isByValue() ? "Yes" : "No").append(" |\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        // Show containing method
        EObject container = param.eContainer();
        if (container instanceof Method)
        {
            sb.append(codeCell(IN_METHOD, ((Method) container).getName()));
        }
    }

    /**
     * Appends the {@link StaticFeatureAccess}-specific rows (symbol, kind, EMF type,
     * containing method) to {@code sb}. Extracted verbatim from the
     * {@code instanceof StaticFeatureAccess} branch of {@link #buildEObjectInfo}.
     */
    private void appendStaticFeatureAccessInfo(StringBuilder sb, StaticFeatureAccess sfa)
    {
        sb.append(codeCell(SYMBOL, sfa.getName()));
        sb.append("| **Kind** | StaticFeatureAccess |\n"); //$NON-NLS-1$
        sb.append(cell(EMF_TYPE, sfa.eClass().getName()));

        // Show containing method
        EObject container = findContainingMethod(sfa);
        if (container instanceof Method)
        {
            sb.append(codeCell(IN_METHOD, ((Method) container).getName()));
        }
    }

    /**
     * Appends the {@link DynamicFeatureAccess}-specific rows (symbol, kind, EMF type,
     * containing method) to {@code sb}. Extracted verbatim from the
     * {@code instanceof DynamicFeatureAccess} branch of {@link #buildEObjectInfo}.
     */
    private void appendDynamicFeatureAccessInfo(StringBuilder sb, DynamicFeatureAccess dfa)
    {
        sb.append(codeCell(SYMBOL, dfa.getName()));
        sb.append("| **Kind** | DynamicFeatureAccess |\n"); //$NON-NLS-1$
        sb.append(cell(EMF_TYPE, dfa.eClass().getName()));

        // Show containing method
        EObject container = findContainingMethod(dfa);
        if (container instanceof Method)
        {
            sb.append(codeCell(IN_METHOD, ((Method) container).getName()));
        }
    }

    /**
     * Appends the {@link Invocation}-specific rows (kind, EMF type, and the invoked
     * symbol name resolved from the method access) to {@code sb}. Extracted verbatim
     * from the {@code instanceof Invocation} branch of {@link #buildEObjectInfo}.
     */
    private void appendInvocationInfo(StringBuilder sb, Invocation invocation)
    {
        sb.append("| **Kind** | Invocation |\n"); //$NON-NLS-1$
        sb.append(cell(EMF_TYPE, invocation.eClass().getName()));

        // Try to get the method name from the feature access
        EObject methodAccess = invocation.getMethodAccess();
        if (methodAccess instanceof StaticFeatureAccess)
        {
            sb.append(codeCell(SYMBOL, ((StaticFeatureAccess) methodAccess).getName()));
        }
        else if (methodAccess instanceof DynamicFeatureAccess)
        {
            sb.append(codeCell(SYMBOL, ((DynamicFeatureAccess) methodAccess).getName()));
        }
    }

    /**
     * Appends the generic-EObject rows (kind, reflective name, containing method,
     * line) to {@code sb} for any element not matched by a specific branch. Extracted
     * verbatim from the {@code else} branch of {@link #buildEObjectInfo}.
     */
    private void appendGenericInfo(StringBuilder sb, EObject element)
    {
        // Generic EObject info
        sb.append(cell("Kind", element.eClass().getName())); //$NON-NLS-1$

        // Try to get name via reflection
        try
        {
            Object name = ReflectionUtils.invokeMethod(element, "getName"); //$NON-NLS-1$
            if (name instanceof String && !((String) name).isEmpty())
            {
                sb.append(codeCell(SYMBOL, (String) name));
            }
        }
        catch (Exception e)
        {
            // No getName method — that's OK
        }

        // Show containing method
        EObject container = findContainingMethod(element);
        if (container instanceof Method)
        {
            sb.append(codeCell(IN_METHOD, ((Method) container).getName()));
        }

        int startLine = BslModuleUtils.getStartLine(element);
        if (startLine > 0)
        {
            sb.append("| **Line** | ").append(startLine).append(" |\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Builds a single two-column table row {@code | **label** | value |}.
     * The dynamic value is escaped via {@link MarkdownUtils#escapeForTable(String)}
     * so a '|' or newline inside it cannot break the table. The label is a
     * static literal supplied by this class, so it is emitted verbatim.
     *
     * @param label the (static) property label
     * @param value the dynamic value (may be null; rendered as an empty cell)
     * @return the row text, newline-terminated
     */
    public static String cell(String label, String value)
    {
        return "| **" + label + "** | " + MarkdownUtils.escapeForTable(value) + " |\n"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * Builds a single two-column table row whose value is wrapped in a code
     * span: {@code | **label** | `value` |}. The dynamic value is escaped via
     * {@link MarkdownUtils#escapeForTable(String)} — a '|' inside a code span
     * still splits a Markdown table cell, so escaping is required even here.
     *
     * @param label the (static) property label
     * @param value the dynamic value (may be null; rendered as an empty code span)
     * @return the row text, newline-terminated
     */
    public static String codeCell(String label, String value)
    {
        return "| **" + label + "** | `" + MarkdownUtils.escapeForTable(value) + "` |\n"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * Finds the containing Method for an EObject by walking up the containment hierarchy.
     */
    private EObject findContainingMethod(EObject element)
    {
        EObject current = element.eContainer();
        while (current != null)
        {
            if (current instanceof Method)
            {
                return current;
            }
            current = current.eContainer();
        }
        return null;
    }

    /**
     * Checks whether there is a meaningful token at the given document position.
     * Returns false for whitespace, end-of-line, and comment lines — positions where
     * EDT hover would return contextual info unrelated to any actual symbol.
     *
     * @param document the document
     * @param offset the character offset in the document
     * @param line the 1-based line number
     * @return true if there is a token (letter, digit, underscore, #) at the position
     */
    private boolean hasTokenAtPosition(IDocument document, int offset, int line)
    {
        try
        {
            // Check if offset is at or past end of document
            if (offset >= document.getLength())
            {
                return false;
            }

            char ch = document.getChar(offset);

            // Whitespace or control characters — no token here
            if (Character.isWhitespace(ch))
            {
                return false;
            }

            // Check if the position is inside a line comment (// ...)
            // Get the line text up to (and including) the current position
            int lineIndex = line - 1;
            int lineOffset = document.getLineOffset(lineIndex);
            int lineLength = document.getLineLength(lineIndex);
            String lineText = document.get(lineOffset, lineLength);

            // Find first // that is not inside a string literal
            int commentStart = findCommentStart(lineText);
            if (commentStart >= 0)
            {
                int columnInLine = offset - lineOffset;
                if (columnInLine >= commentStart)
                {
                    return false;
                }
            }

            // The character is a letter, digit, underscore, #, or other meaningful token
            return true;
        }
        catch (BadLocationException e)
        {
            return false;
        }
    }

    /**
     * Finds the start position of a line comment (//) in BSL code,
     * ignoring // inside string literals.
     *
     * @param lineText the full line text
     * @return index of the comment start, or -1 if no comment found
     */
    private int findCommentStart(String lineText)
    {
        boolean inString = false;
        for (int i = 0; i < lineText.length() - 1; i++)
        {
            char ch = lineText.charAt(i);
            if (ch == '"')
            {
                inString = !inString;
            }
            else if (!inString && ch == '/' && lineText.charAt(i + 1) == '/')
            {
                return i;
            }
        }
        return -1;
    }

    /**
     * Fallback: gets symbol info via EMF model without opening editor.
     */
    private Outcome getSymbolInfoViaEmf(IProject project, String filePath, int line, int column)
    {
        try
        {
            Module module = BslModuleUtils.loadModule(project, filePath);
            if (module == null)
            {
                return null;
            }

            // Read original file content to calculate correct offset
            // (readFileLines strips line terminators, so we read raw content instead)
            IFile file = BslModuleUtils.resolveModuleFile(project, filePath);
            if (file == null)
            {
                return null;
            }
            String content = null;
            try (java.io.InputStream is = file.getContents())
            {
                content = new String(is.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            }
            // Strip UTF-8 BOM if present
            if (content != null && !content.isEmpty() && content.charAt(0) == '\uFEFF')
            {
                content = content.substring(1);
            }

            if (content == null)
            {
                return null;
            }

            // Calculate offset using actual line terminators from the file content
            int offset = computeOffset(content, line, column);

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
                return Outcome.value(buildEObjectInfo(semanticElement));
            }

            StringBuilder sb = new StringBuilder();
            sb.append(MarkdownUtils.tableHeader(PROPERTY, VALUE));
            sb.append(codeCell("Token", leafNode.getText())); //$NON-NLS-1$
            return Outcome.value(sb.toString());
        }
        catch (Exception e)
        {
            String refusal = Refusals.messageOf(e);
            if (refusal != null)
            {
                Refusals.log("EMF fallback refused", e); //$NON-NLS-1$
                return Outcome.failure(refusal.trim()); //$NON-NLS-1$
            }
            Activator.logWarning("EMF fallback failed: " + e.getMessage()); //$NON-NLS-1$
            return null;
        }
    }

    /**
     * Computes a 0-based character offset into {@code content} for the given 1-based
     * {@code line}/{@code column}, honouring the file's actual CR/LF/CRLF terminators
     * (so it matches the document the EMF parser saw).
     */
    private int computeOffset(String content, int line, int column)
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

    /**
     * Converts HTML content to Markdown format using CopyDown library.
     * Follows the same pattern as GetContentAssistTool.cleanHtmlContent().
     */
    private String cleanHtmlToMarkdown(String html)
    {
        if (meaningfulOrNull(html) == null)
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

            return meaningfulOrNull(markdown.trim());
        }
        catch (Exception e)
        {
            Activator.logError("Error converting HTML to Markdown", e); //$NON-NLS-1$
            // Fallback: just strip tags
            return meaningfulOrNull(html.replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        }
    }
}
