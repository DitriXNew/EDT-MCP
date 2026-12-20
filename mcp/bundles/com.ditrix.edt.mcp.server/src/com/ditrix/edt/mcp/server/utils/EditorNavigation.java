/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.jface.text.IDocument;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.texteditor.ITextEditor;

import com.ditrix.edt.mcp.server.host.PluginState;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.host.PluginContext;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.v8.dt.metadata.mdclass.FormType;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.ui.util.OpenHelper;

/** Shared resolution and EDT-native editor opening. All model reads stay in a BM read task. */
public final class EditorNavigation
{
    public static final long UI_TIMEOUT_MILLIS = 5000;

    /**
     * What to open: the object's own editor by {@code fqn}, or its BSL module when {@code moduleType}, {@code line}
     * or {@code methodName} is given.
     */
    public record Request(String projectName, String fqn, String moduleType, Integer line, String methodName)
    {
        public Request
        {
            if (fqn == null || fqn.isBlank())
            {
                throw new IllegalArgumentException("fqn is required: the object to open, or the object that owns "
                    + "the module to open (e.g. 'Catalog.Products', 'CommonModule.Calc').");
            }
            if (moduleType != null && moduleType.isBlank())
            {
                throw new IllegalArgumentException("moduleType is blank. Pass a module type, or omit it when the "
                    + "object has only one module.");
            }
            if (line != null && methodName != null)
            {
                throw new IllegalArgumentException("line and methodName are mutually exclusive; pass only one.");
            }
            if (line != null && line < 1)
            {
                throw new IllegalArgumentException("Invalid line '" + line + "'. Pass a positive 1-based line.");
            }
            if (methodName != null && methodName.isBlank())
            {
                throw new IllegalArgumentException("methodName is blank. Use get_module_structure to find a method.");
            }
        }

        /** @return whether the module editor is asked for rather than the object's own editor */
        public boolean moduleEditor()
        {
            return moduleType != null || line != null || methodName != null;
        }

        /** The arguments {@link ModuleAddressArguments#read} takes. */
        Map<String, String> moduleArguments()
        {
            Map<String, String> arguments = new HashMap<>();
            arguments.put(McpKeys.FQN, fqn);
            if (moduleType != null)
            {
                arguments.put(McpKeys.MODULE_TYPE, moduleType);
            }
            return arguments;
        }
    }

    /**
     * What was opened, in canonical English.
     *
     * @param fqn the object's FQN
     * @param moduleType the module's type, or {@code null} for the object's own editor
     */
    public record Opened(String fqn, String moduleType)
    {
    }

    interface Editors
    {
        boolean openMetadata(MdObject object);
    }

    interface ModuleEditors
    {
        IEditorPart open(IFile file) throws Exception; // NOSONAR test seam over platform calls that throw unrelated checked exceptions
    }

    private EditorNavigation()
    {
    }

    public static boolean isEnabled()
    {
        PluginContext plugin = PluginState.current();
        return plugin != null && plugin.getPreferenceStore()
            .getBoolean(ToolPreferences.PREF_ALLOW_UI_NAVIGATION);
    }

    public static Opened open(Request request) throws Exception
    {
        ModuleAddressArguments.Module module = null;
        if (request.moduleEditor())
        {
            // Resolved off the UI thread: the lookup opens a BM read.
            ModuleAddressArguments.Outcome outcome = ModuleAddressArguments.read(request.moduleArguments(),
                ProjectContext.of(request.projectName()), ModuleAddressArguments.Need.EXISTING_FILE);
            if (!outcome.ok())
            {
                throw new IllegalArgumentException(FormEditorAddress.errorTextOf(outcome.errorJson()));
            }
            module = outcome.module();
        }
        ModuleAddressArguments.Module target = module;
        return BoundedUiCall.call(active -> openOnUi(request, target, active), UI_TIMEOUT_MILLIS);
    }

    private static Opened openOnUi(Request request, ModuleAddressArguments.Module module, BooleanSupplier active)
        throws Exception
    {
        requireActive(active);
        IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        IWorkbenchPage page = window == null ? null : window.getActivePage();
        if (page == null)
        {
            throw new IllegalStateException("No active EDT workbench page. Open an EDT window and retry.");
        }
        ProjectContext context = ProjectContext.of(request.projectName());
        if (!context.exists())
        {
            throw new IllegalArgumentException(ProjectContext.notFoundMessage(request.projectName()));
        }
        if (!context.isOpen())
        {
            throw new IllegalArgumentException("Project '" + request.projectName() + "' is closed. Open it in EDT.");
        }
        if (module != null)
        {
            openModule(request, module.file(), module.address().describe(), file -> {
                requireActive(active);
                return IDE.openEditor(page, file, true);
            });
            return new Opened(module.address().fqn(), module.address().kind().token());
        }
        IBmModelManager manager = EdtAccess.projects().getBmModelManager();
        IBmModel model = BmModelResolver.resolve(context.project(), manager).getModel();
        if (model == null)
        {
            throw new IllegalStateException("BM model unavailable for '" + request.projectName()
                + "'. Wait for the project to start; check list_projects.");
        }
        return BmTransactions.read(model, "OpenEditor", (tx, monitor) -> {
            ProjectContext.ConfigurationResult root = context.resolveMetadataRoot();
            if (!root.ok())
            {
                throw new IllegalStateException(root.errorJson());
            }
            MdObject opened = openMetadata(root.scope(), request.fqn(), object -> {
                requireActive(active);
                return new OpenHelper(page).openEditor(object) != null;
            });
            return new Opened(MetadataNodeResolver.addressOf(opened), null);
        });
    }

    static void openModule(Request request, IFile file, String label, ModuleEditors editors) throws Exception
    {
        IEditorPart editor = editors.open(file);
        if (!(editor instanceof ITextEditor))
        {
            throw new IllegalStateException("EDT did not provide a text editor for '" + label
                + "'. Check its BSL editor association in EDT.");
        }
        ITextEditor textEditor = (ITextEditor)editor;
        IDocument document = textEditor.getDocumentProvider().getDocument(textEditor.getEditorInput());
        if (document == null)
        {
            throw new IllegalStateException("EDT did not provide a document for '" + label
                + "'. Reopen its BSL editor and retry open_editor.");
        }
        int line = resolveLine(List.of(document.get().split("\\r\\n|\\n|\\r", -1)),
            request.line(), request.methodName());
        textEditor.selectAndReveal(document.getLineOffset(line - 1), 0);
    }

    private static void requireActive(BooleanSupplier active)
    {
        if (!active.getAsBoolean() || !isEnabled())
        {
            throw new IllegalStateException("UI navigation was disabled or the open_editor request expired. "
                + "Check 'Allow UI navigation' in MCP Server preferences and retry.");
        }
    }

    static MdObject openMetadata(MetadataScope scope, String fqn, Editors editors)
    {
        MdObject object = MetadataNodeResolver.resolveAddress(scope, MetadataTypeUtils.normalizeFqn(fqn), false);
        if (object == null)
        {
            throw new IllegalArgumentException("Metadata '" + fqn
                + "' not found. Use get_metadata_objects/get_metadata_details to find a valid FQN.");
        }
        if (object instanceof BasicForm && ((BasicForm)object).getFormType() != FormType.MANAGED)
        {
            throw new IllegalArgumentException("Form '" + fqn
                + "' is not managed. Select a managed form; EDT has no supported editor for this form type.");
        }
        if (!editors.openMetadata(object))
        {
            throw new IllegalStateException("EDT could not open an editor for '" + fqn
                + "'. Check that this object has an editor and the project is ready in EDT.");
        }
        return object;
    }

    static int resolveLine(List<String> lines, Integer line, String methodName)
    {
        if (methodName != null)
        {
            for (BslModuleUtils.MethodSpan method : BslModuleUtils.findMethodSpansViaText(lines))
            {
                if (method.name.equalsIgnoreCase(methodName))
                {
                    return method.declarationLine + 1;
                }
            }
            throw new IllegalArgumentException("Method '" + methodName
                + "' not found. Use get_module_structure to select a procedure/function name.");
        }
        int target = line == null ? 1 : line;
        if (target < 1 || target > Math.max(1, lines.size()))
        {
            throw new IllegalArgumentException("Invalid line '" + target
                + "'. Use read_module_source to check the module's line range.");
        }
        return target;
    }
}
