/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.Map;
import java.util.Properties;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceRuleFactory;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ICoreRunnable;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.MultiRule;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EEnumLiteral;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com.ditrix.edt.mcp.server.host.PluginContext;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.OutputSizeGuard;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.common.FileUtil;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupport;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupportProvider;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.md.MdPlugin;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.Language;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;
import com._1c.g5.v8.dt.moxel.SpreadsheetDocument;
import com._1c.g5.v8.dt.moxel.sheet.SheetFactory;
import com._1c.g5.v8.dt.textdocument.model.FileAwareTextDocument;
import com._1c.g5.v8.dt.textdocument.model.TextDocumentFactory;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * EDT's template creation and content rules. Call model operations inside a BM boundary.
 * Text content belongs to an Eclipse file; its FileAwareTextDocument is only a URI proxy.
 */
public final class TemplateContentSupport
{
    private static final String TEXT = "text"; //$NON-NLS-1$
    private static final String EXPECTED_HASH = "expectedHash"; //$NON-NLS-1$
    private static final String EXPECTED_SOURCE = "expectedSource"; //$NON-NLS-1$
    private static final String MODE = "mode"; //$NON-NLS-1$
    private static final String OLD_TEXT = "oldText"; //$NON-NLS-1$
    private static final String OVERWRITE = "overwrite"; //$NON-NLS-1$
    private static final String SEARCH_REPLACE = "searchReplace"; //$NON-NLS-1$
    private static final String REPLACE = "replace"; //$NON-NLS-1$
    private static final String APPEND = "append"; //$NON-NLS-1$
    private static final Set<String> TEXT_KEYS = Set.of(TEXT, EXPECTED_HASH, EXPECTED_SOURCE, MODE, OLD_TEXT, OVERWRITE);
    private static final List<TemplateType> RETYPE_TYPES = List.of(TemplateType.TEXT_DOCUMENT,
        TemplateType.SPREADSHEET_DOCUMENT, TemplateType.DATA_COMPOSITION_SCHEMA);

    public static final String RETYPE_TARGETS = String.join(", ",
        RETYPE_TYPES.stream().map(TemplateType::getName).toList()); //$NON-NLS-1$
    /** What a refused file change names as the operation that did not start. */
    private static final String FILE_CHANGE = "the template content file change"; //$NON-NLS-1$

    private TemplateContentSupport()
    {
    }

    /**
     * Snapshot project language CODEs, with the default first. EDT's SheetFactory uses the same
     * IV8Project language API when creating a spreadsheet. Extensions also need the base project's
     * languages: a session can use one without that Language being adopted by the extension.
     * Resolve the parent before entering the template's write transaction (different BM models).
     *
     * @param manager EDT's project manager, or null while unavailable
     * @param project the project that owns the spreadsheet
     * @return deduplicated language codes, or an empty list when none are available
     */
    public static List<String> spreadsheetLanguageCodes(IV8ProjectManager manager, IProject project)
    {
        IV8Project target = manager == null || project == null ? null : manager.getProject(project);
        if (target == null)
        {
            return List.of();
        }
        IProject parent = target instanceof IExtensionProject extension ? extension.getParentProject() : null;
        IV8Project base = parent == null ? null : manager.getProject(parent);

        Set<String> codes = new LinkedHashSet<>();
        addLanguageCode(codes, target.getDefaultLanguage());
        if (base != null)
        {
            addLanguageCode(codes, base.getDefaultLanguage());
        }
        target.getLanguages().forEach(language -> addLanguageCode(codes, language));
        if (base != null)
        {
            base.getLanguages().forEach(language -> addLanguageCode(codes, language));
        }
        return List.copyOf(codes);
    }

    private static void addLanguageCode(Set<String> codes, Language language)
    {
        String code = language == null ? null : language.getLanguageCode();
        if (code != null && !code.isBlank())
        {
            codes.add(code);
        }
    }

    /** Resolve enum names/literals first, then EDT's own Russian labels (spaces optional). */
    public static TemplateType resolveType(String value)
    {
        EEnumLiteral literal = MetadataPropertyChoices.resolveEnumLiteral(
            MdClassPackage.Literals.BASIC_TEMPLATE__TEMPLATE_TYPE, value);
        if (literal != null)
        {
            return (TemplateType)literal.getInstance();
        }
        if (value == null)
        {
            return null;
        }
        var bundle = Platform.getBundle("com._1c.g5.v8.dt.md.ui"); //$NON-NLS-1$
        var resource = bundle == null ? null : bundle.getEntry("localization/FeatureNames_ru.properties"); //$NON-NLS-1$
        if (resource == null)
        {
            return null;
        }
        Properties labels = new Properties();
        try (InputStream input = resource.openStream())
        {
            labels.load(input);
        }
        catch (IOException error)
        {
            throw new IllegalStateException("Cannot read EDT template type labels; retry after EDT initializes.", //$NON-NLS-1$
                error);
        }
        return findTemplateType(value, labels);
    }

    private static TemplateType findTemplateType(String value, Properties labels)
    {
        for (TemplateType type : TemplateType.VALUES)
        {
            String label = labels.getProperty("TemplateType|" + type.getLiteral()); //$NON-NLS-1$
            if (label != null && label.replace(" ", "").equalsIgnoreCase(value.replace(" ", ""))) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            {
                return type;
            }
        }
        return null;
    }

    public static boolean isBinary(TemplateType type)
    {
        return type == TemplateType.ADD_IN || type == TemplateType.BINARY_DATA;
    }

    /** Binary templates are created without a payload. Retyping still needs a content model. */
    public static String unsupportedTypeError(TemplateType type, String supplied)
    {
        return isBinary(type) ? null : typeError(type, supplied, RETYPE_TARGETS + ", AddIn, BinaryData"); //$NON-NLS-1$
    }

    public static String unsupportedRetypeError(TemplateType type, String supplied)
    {
        return typeError(type, supplied, RETYPE_TARGETS);
    }

    private static String typeError(TemplateType type, String supplied, String supported)
    {
        if (type != null && RETYPE_TYPES.contains(type))
        {
            return null;
        }
        return ToolResult.error("Unsupported templateType '" + supplied + "'. Supported: " + supported //$NON-NLS-1$ //$NON-NLS-2$
            + ". Create a template with one of these types using create_metadata.").toJson(); //$NON-NLS-1$
    }

    /** Reproduce the type's new-wizard content; the supplied file is EDT's external-property path. */
    public static String initialize(BasicTemplate template, TemplateType type, IBmTransaction tx,
        IDtProject project, ITopObjectFqnGenerator names, IFile file)
    {
        String refusal = unsupportedTypeError(type, String.valueOf(type));
        if (refusal != null)
        {
            throw Refusals.argument(refusal);
        }
        template.setTemplateType(type);
        if (isBinary(type))
        {
            // Like EDT's wizard, leave the external property absent until a real file is supplied.
            return null;
        }
        if (type == TemplateType.DATA_COMPOSITION_SCHEMA)
        {
            DcsSchemaContent.ResolveResult content =
                DcsSchemaContent.resolveTemplateContent(tx, template, names, template.getName());
            if (!content.isSuccess()) throw Refusals.state(content.error());
            return content.contentFqn();
        }
        if (type == TemplateType.TEXT_DOCUMENT)
        {
            return initializeFromFile(template, file);
        }
        SpreadsheetDocument document = project == null ? SheetFactory.createSpreadsheetDocument()
            : SheetFactory.createInteractiveSpreadsheetDocument(project);
        document.setTemplateMode(true);
        String fqn = names == null ? null : names.generateExternalPropertyFqn(template,
            MdClassPackage.Literals.BASIC_TEMPLATE__TEMPLATE);
        if (fqn == null || fqn.isEmpty())
        {
            throw new IllegalStateException("Cannot generate template content FQN; retry after EDT initializes."); //$NON-NLS-1$
        }
        tx.attachTopObject((IBmObject)document, fqn);
        template.setTemplate(document);
        return fqn;
    }

    private static String initializeFromFile(BasicTemplate template, IFile file)
    {
        if (file == null)
        {
            throw new IllegalStateException("Cannot resolve Template.txt; retry after EDT initializes."); //$NON-NLS-1$
        }
        try
        {
            if (!file.exists())
            {
                underRule(file, fileRule(file), monitor -> FileUtil.createEmptyFileIfNotExist(file));
            }
        }
        catch (CoreException error)
        {
            throw new IllegalStateException("Cannot create Template.txt: " + error.getMessage(), error); //$NON-NLS-1$
        }
        EObject proxy = TextDocumentFactory.eINSTANCE.createFileAwareTextDocument();
        ((InternalEObject)proxy).eSetProxyURI(URI.createPlatformResourceURI(
            file.getFullPath().toString(), true).appendFragment("/")); //$NON-NLS-1$
        template.setTemplate(proxy);
        return null;
    }

    /** No-op for the same type; replacing content is permitted only when it is empty. */
    public static String retype(BasicTemplate template, TemplateType type, IBmTransaction tx,
        IDtProject project, ITopObjectFqnGenerator names, IFile textFile)
    {
        if (template.getTemplateType() == type)
        {
            return null;
        }
        String refusal = unsupportedRetypeError(type, String.valueOf(type));
        if (refusal != null)
        {
            throw Refusals.argument(refusal);
        }
        requireEmpty(template, textFile, project);
        detachContent(template, tx);
        return initialize(template, type, tx, project, names, textFile);
    }

    private static void requireEmpty(BasicTemplate template, IFile file, IDtProject project)
    {
        if (project == null && template.getTemplate() instanceof SpreadsheetDocument)
        {
            throw Refusals.state("Project services are not available yet; retry after the project is ready."); //$NON-NLS-1$
        }
        if (isBinary(template.getTemplateType()))
        {
            throw Refusals.argument("Cannot retype a binary template. Create a separate template instead."); //$NON-NLS-1$
        }
        if (hasContent(template, file, project))
        {
            throw contentRefusal(template);
        }
    }

    private static IllegalArgumentException contentRefusal(BasicTemplate template)
    {
        return Refusals.argument("Cannot change templateType: template '" + template.getName() //$NON-NLS-1$
            + "' already has content. Keep its type, or use create_metadata to create a separate " //$NON-NLS-1$
            + "TextDocument or SpreadsheetDocument template."); //$NON-NLS-1$
    }

    /** A legacy empty external-property reference, never a file-backed text document. */
    public static boolean isPlaceholder(EObject content)
    {
        return content == null || !(content instanceof FileAwareTextDocument)
            && (content.eIsProxy() || content.eClass() == EcorePackage.Literals.EOBJECT);
    }

    /** Conservative for other content models; spreadsheet creation defaults are not authored content. */
    public static boolean hasContent(BasicTemplate template, IFile textFile)
    {
        return hasContent(template, textFile, null);
    }

    private static boolean hasContent(BasicTemplate template, IFile textFile, IDtProject project)
    {
        if (template.getTemplateType() == TemplateType.TEXT_DOCUMENT && !readText(textFile).isEmpty())
        {
            return true;
        }
        EObject content = template.getTemplate();
        if (content == null)
        {
            return false;
        }
        if (content instanceof FileAwareTextDocument)
        {
            // A mislabeled file-backed reference cannot be proven empty from another type's path.
            return template.getTemplateType() != TemplateType.TEXT_DOCUMENT || !readText(textFile).isEmpty();
        }
        return hasSpreadsheetContent(project, content);
    }

    private static boolean hasSpreadsheetContent(IDtProject project, EObject content)
    {
        if (content instanceof SpreadsheetDocument)
        {
            // Compare the whole model, including print/view settings and format tables. Without a
            // project only the simpler creation baseline can be proven empty; any extra state refuses.
            SpreadsheetDocument baseline = project == null ? SheetFactory.createSpreadsheetDocument()
                : SheetFactory.createInteractiveSpreadsheetDocument(project);
            baseline.setTemplateMode(true);
            return !EcoreUtil.equals(content, baseline);
        }
        if (content.eIsProxy())
        {
            // An unresolved real resource cannot be proven empty.
            return true;
        }
        for (EStructuralFeature feature : content.eClass().getEAllStructuralFeatures())
        {
            if (!feature.isDerived() && content.eIsSet(feature))
            {
                return true;
            }
        }
        return false;
    }

    private static void detachContent(BasicTemplate template, IBmTransaction tx)
    {
        EObject content = template.getTemplate();
        template.setTemplate(null);
        // Only an ATTACHED top object (a spreadsheet's own content resource) is detached. A text
        // template's content is a FileAwareTextDocument proxy onto Template.txt with no BM
        // namespace, and the platform's detachTopObject throws on such an object.
        if (content instanceof IBmObject && ((IBmObject)content).bmIsTop()
            && ((IBmObject)content).bmGetNamespace() != null)
        {
            tx.detachTopObject((IBmObject)content);
        }
    }

    /** Validate the mutually exclusive text and spreadsheet payloads before any file mutation. */
    public static String payloadError(BasicTemplate template, JsonObject spec, String fqn)
    {
        if (spec.has(TEXT) && template.getTemplateType() != TemplateType.TEXT_DOCUMENT)
        {
            return ToolResult.error("Template '" + fqn + "' is not a TextDocument template. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Use template.cells for a SpreadsheetDocument, or create_metadata with " //$NON-NLS-1$
                + "templateType=TextDocument before writing template.text.").toJson(); //$NON-NLS-1$
        }
        if (template.getTemplateType() == TemplateType.TEXT_DOCUMENT)
        {
            return textPayloadError(spec, fqn);
        }
        if (spec.has(EXPECTED_HASH))
        {
            return ToolResult.error("template.expectedHash is supported only with template.text on a " //$NON-NLS-1$
                + "TextDocument template; use template.cells for a SpreadsheetDocument.").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    /** The payload refusal of a TextDocument template, or null. */
    private static String textPayloadError(JsonObject spec, String fqn)
    {
        String keyError = textKeyError(spec, fqn);
        if (keyError != null)
        {
            return keyError;
        }
        if (spec.has(OVERWRITE) && !(spec.get(OVERWRITE).isJsonPrimitive()
            && spec.get(OVERWRITE).getAsJsonPrimitive().isBoolean()))
        {
            return ToolResult.error("template.overwrite must be a boolean; use true only to force a full " //$NON-NLS-1$
                + "replace, or read get_metadata_details and supply expectedHash.").toJson(); //$NON-NLS-1$
        }
        return textModeError(spec);
    }

    /** The refusal of a key a TextDocument template does not accept, or of a non-string text member, or null. */
    private static String textKeyError(JsonObject spec, String fqn)
    {
        for (String key : spec.keySet())
        {
            if (!TEXT_KEYS.contains(key))
            {
                return ToolResult.error("TextDocument template '" + fqn + "' cannot accept '" + key //$NON-NLS-1$ //$NON-NLS-2$
                    + "'. Use template:{mode:\"replace\", text:\"...\", expectedHash:\"...\"}; cells, areas and other " //$NON-NLS-1$
                    + "spreadsheet keys require a SpreadsheetDocument template.").toJson(); //$NON-NLS-1$
            }
        }
        for (String key : Set.of(TEXT, EXPECTED_HASH, EXPECTED_SOURCE, MODE, OLD_TEXT))
        {
            if ((TEXT.equals(key) || spec.has(key)) && !isString(spec.get(key)))
            {
                return ToolResult.error("template." + key + " must be a string. Read the text and contentHash " //$NON-NLS-1$ //$NON-NLS-2$
                    + "with get_metadata_details and retry.").toJson(); //$NON-NLS-1$
            }
        }
        return null;
    }

    /** The refusal of an invalid template.mode or of an oldText that does not fit it, or null. */
    private static String textModeError(JsonObject spec)
    {
        String mode = textMode(spec);
        if (!Set.of(SEARCH_REPLACE, REPLACE, APPEND).contains(mode))
        {
            return ToolResult.error("Invalid template.mode '" + mode //$NON-NLS-1$
                + "'; use searchReplace (default), replace or append.").toJson(); //$NON-NLS-1$
        }
        if (SEARCH_REPLACE.equals(mode) && (!spec.has(OLD_TEXT) || spec.get(OLD_TEXT).getAsString().isEmpty()))
        {
            return ToolResult.error("template.oldText must be a non-empty string for searchReplace. " //$NON-NLS-1$
                + "Read get_metadata_details and provide exactly one literal match.").toJson(); //$NON-NLS-1$
        }
        if (!SEARCH_REPLACE.equals(mode) && spec.has(OLD_TEXT))
        {
            return ToolResult.error("template.oldText is only accepted for searchReplace; remove it for mode=" //$NON-NLS-1$
                + mode + ".").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    private static boolean isString(JsonElement value)
    {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString();
    }

    /** File-backed write, inside the caller's BM write boundary; null means it was written. */
    public static String writeText(BasicTemplate template, IFile file, JsonObject spec)
    {
        return writeText(template, file, spec, null);
    }

    /** Enlist file changes only AFTER validation, so a refusal never rolls back somebody else's edit. */
    public static String writeText(BasicTemplate template, IFile file, JsonObject spec, Context context)
    {
        return writeTextResult(template, file, spec, context).error();
    }

    /** Hashes the actual edited text while the final read and write still hold the file rule. */
    public record TextWriteResult(String error, String contentHash)
    {
    }

    public static TextWriteResult writeTextResult(BasicTemplate template, IFile file, JsonObject spec, Context context)
    {
        String refusal = payloadError(template, spec, template.getName());
        if (refusal != null)
        {
            return new TextWriteResult(refusal, null);
        }
        if (file == null)
        {
            return new TextWriteResult(ToolResult.error("Cannot resolve Template.txt; refresh the project " //$NON-NLS-1$
                + "and retry get_metadata_details.").toJson(), null); //$NON-NLS-1$
        }
        refusal = textEditError(readText(file), file.exists(), spec);
        if (refusal != null)
        {
            return new TextWriteResult(refusal, null);
        }
        TextWriteResult[] result = new TextWriteResult[1];
        try
        {
            // The final check and the write hold one rule; template_content holds it already (#1352), so this
            // nested operation does not wait.
            ICoreRunnable operation = monitor -> {
                String current = readText(file);
                String error = textEditError(current, file.exists(), spec);
                if (error != null)
                {
                    result[0] = new TextWriteResult(error, null);
                    return;
                }
                String text = editedText(current, spec);
                error = writeTextContents(file, text, context);
                result[0] = new TextWriteResult(error, error == null ? ContentHash.of(text) : null);
            };
            underRule(file, fileRule(file), operation);
            return result[0];
        }
        catch (CoreException error)
        {
            throw textWriteFailure(error);
        }
    }

    /**
     * The rule that covers every change a template file write makes: modify, delete, and create with its missing
     * folders (#1352).
     *
     * @param file the content file
     * @return the rule
     */
    public static ISchedulingRule fileRule(IFile file)
    {
        IResourceRuleFactory rules = file.getWorkspace().getRuleFactory();
        IResource top = file;
        for (IContainer parent = file.getParent(); parent != null && parent.getType() == IResource.FOLDER
            && !parent.exists(); parent = parent.getParent())
        {
            top = parent;
        }
        List<ISchedulingRule> parts = new ArrayList<>();
        for (ISchedulingRule rule : new ISchedulingRule[] { rules.modifyRule(file), rules.deleteRule(file),
            rules.createRule(top) })
        {
            if (rule != null)
            {
                parts.add(rule);
            }
        }
        return MultiRule.combine(parts.toArray(new ISchedulingRule[0]));
    }

    /**
     * Runs a file change of a template under {@code rule} (#1352). Nested in a rule the thread holds (template_content
     * takes it before its transaction) it does not wait; otherwise the wait is bounded, and on EDT's UI thread
     * short. Given up first, nothing changes and the refusal escapes the caller's BM transaction, which rolls back.
     */
    private static void underRule(IFile file, ISchedulingRule rule, ICoreRunnable operation) throws CoreException
    {
        underRule(file, rule, operation, WriteStartGate.within(BoundedRule.waitMsForThisThread()));
    }

    /** {@link #underRule(IFile, ISchedulingRule, ICoreRunnable)} with its gate; package-visible for tests. */
    static void underRule(IFile file, ISchedulingRule rule, ICoreRunnable operation, WriteStartGate gate)
        throws CoreException
    {
        String what = String.valueOf(file.getFullPath());
        ISchedulingRule held = Job.getJobManager().currentRule();
        if (held != null && !held.contains(rule))
        {
            // Nesting would be an illegal rule push; the file is not the one whose rule the call took.
            throw Refusals.state(String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, FILE_CHANGE,
                "the workspace lock this call holds does not cover " + what + ", which changed since the call began") //$NON-NLS-1$ //$NON-NLS-2$
                + " " + McpConstants.NOTHING_RAN_RETRY_IS_SAFE); //$NON-NLS-1$
        }
        BoundedRule.run(file.getWorkspace(), rule, gate, monitor -> {
            if (gate.enter())
            {
                operation.run(monitor);
            }
        });
        if (!gate.entered())
        {
            throw Refusals.state(gate.refusalMessage(FILE_CHANGE, what, rule));
        }
    }

    private static String textMode(JsonObject spec)
    {
        return spec.has(MODE) ? spec.get(MODE).getAsString() : SEARCH_REPLACE;
    }

    private static String textEditError(String current, boolean exists, JsonObject spec)
    {
        String expected = spec.has(EXPECTED_HASH) ? spec.get(EXPECTED_HASH).getAsString() : null;
        String error = expectedHashError(current, expected);
        if (error != null)
        {
            return error;
        }
        if (spec.has(EXPECTED_SOURCE) && !current.replace("\r\n", "\n") //$NON-NLS-1$ //$NON-NLS-2$
            .equals(spec.get(EXPECTED_SOURCE).getAsString().replace("\r\n", "\n"))) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return ToolResult.error("template.expectedSource does not match the current template text; " //$NON-NLS-1$
                + "nothing was written. Read get_metadata_details again and retry.").toJson(); //$NON-NLS-1$
        }
        String mode = textMode(spec);
        if (!exists && !REPLACE.equals(mode))
        {
            return ToolResult.error("Template.txt does not exist; only template.mode=replace can create it. " //$NON-NLS-1$
                + "Read get_metadata_details and retry with replace.").toJson(); //$NON-NLS-1$
        }
        if (REPLACE.equals(mode) && exists && (expected == null || expected.isEmpty())
            && !spec.has(EXPECTED_SOURCE) && !(spec.has(OVERWRITE) && spec.get(OVERWRITE).getAsBoolean()))
        {
            return ToolResult.error("Template.txt already exists; a full replace requires expectedHash or " //$NON-NLS-1$
                + "expectedSource from get_metadata_details, or overwrite=true to force. Nothing was written.") //$NON-NLS-1$
                .toJson();
        }
        return SEARCH_REPLACE.equals(mode) ? oldTextMatchError(current, spec.get(OLD_TEXT).getAsString()) : null;
    }

    /** The refusal of a searchReplace whose oldText does not occur exactly once in the template, or {@code null}. */
    private static String oldTextMatchError(String current, String old)
    {
        int count = 0;
        for (int at = current.indexOf(old); at >= 0; at = current.indexOf(old, at + 1))
        {
            count++;
        }
        if (count == 1)
        {
            return null;
        }
        return ToolResult.error("template.oldText has " + count + " literal matches; searchReplace requires " //$NON-NLS-1$ //$NON-NLS-2$
            + "exactly one. Nothing was written. Read get_metadata_details and choose a unique oldText.") //$NON-NLS-1$
            .toJson();
    }

    private static String editedText(String current, JsonObject spec)
    {
        String text = spec.get(TEXT).getAsString();
        String mode = textMode(spec);
        if (APPEND.equals(mode))
        {
            return current + text;
        }
        if (SEARCH_REPLACE.equals(mode))
        {
            String old = spec.get(OLD_TEXT).getAsString();
            int at = current.indexOf(old);
            return current.substring(0, at) + text + current.substring(at + old.length());
        }
        return text;
    }

    private static String expectedHashError(String current, String expected)
    {
        if (expected != null && !expected.isEmpty())
        {
            if (!ContentHash.matches(current, expected))
            {
                return ToolResult.error("expectedHash does not match the current template text; nothing was " //$NON-NLS-1$
                    + "written. Current contentHash: " + ContentHash.of(current) //$NON-NLS-1$
                    + ". Read get_metadata_details again and retry with that contentHash.").toJson(); //$NON-NLS-1$
            }
        }
        return null;
    }

    private static String writeTextContents(IFile file, String text, Context context)
    {
        requireInsideProject(file);
        try
        {
            boolean exists = file.exists();
            byte[] old = exists ? bytes(file) : new byte[0];
            boolean bom = old.length >= 3 && (old[0] & 0xFF) == 0xEF && (old[1] & 0xFF) == 0xBB
                && (old[2] & 0xFF) == 0xBF;
            Charset charset = bom ? StandardCharsets.UTF_8
                : Charset.forName(file.getCharset());
            return writeEncoded(file, charset, bom, text, context);
        }
        catch (CoreException | IOException error)
        {
            throw textWriteFailure(error);
        }
    }

    private static String writeEncoded(IFile file, Charset charset, boolean bom, String text, Context context)
        throws CoreException
    {
        final byte[] encoded;
        try
        {
            ByteBuffer buffer = charset.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .encode(CharBuffer.wrap(bom ? "\uFEFF" + text : text)); //$NON-NLS-1$
            encoded = new byte[buffer.remaining()];
            buffer.get(encoded);
        }
        catch (CharacterCodingException error)
        {
            return ToolResult.error("Cannot write Template.txt with file charset '" + charset.name() //$NON-NLS-1$
                + "': the text contains characters it cannot represent. Use text representable in this " //$NON-NLS-1$
                + "charset, or change the file encoding in EDT and retry.").toJson(); //$NON-NLS-1$
        }
        if (context != null)
        {
            context.beforeWrite(file);
        }
        FileUtil.createEmptyFileIfNotExist(file);
        file.setContents(new ByteArrayInputStream(encoded), IResource.KEEP_HISTORY, null);
        return null;
    }

    private static IllegalStateException textWriteFailure(Exception error)
    {
        return new IllegalStateException("Cannot write Template.txt; refresh the project and retry: " + error.getMessage(), error); //$NON-NLS-1$
    }

    /** Preserve actual line separators and the final newline, reusing the module file decoder. */
    public static String readText(IFile file)
    {
        if (file == null || !file.exists())
        {
            return ""; //$NON-NLS-1$
        }
        requireInsideProject(file);
        try
        {
            return BslModuleText.readFileText(file, true);
        }
        catch (Exception error)
        {
            throw new IllegalStateException("Cannot read Template.txt; check its encoding in EDT, refresh the project and retry: " //$NON-NLS-1$
                + error.getMessage(), error);
        }
    }

    /** Hash precedes the bounded body and always covers the full text. */
    public static String renderText(String fqn, String text)
    {
        int budget = OutputSizeGuard.MAX_CONTENT_CHARS / 4;
        String shown = text.length() > budget ? text.substring(0, budget) : text;
        // Choose a CommonMark fence longer than any run in the displayed data.
        int longest = 2;
        int run = 0;
        for (int i = 0; i < shown.length(); i++)
        {
            run = shown.charAt(i) == '`' ? run + 1 : 0;
            longest = Math.max(longest, run);
        }
        String fence = "`".repeat(longest + 1); //$NON-NLS-1$
        String heading = "## Text template: " + MarkdownUtils.inlineCode(fqn) + "\n\n" //$NON-NLS-1$ //$NON-NLS-2$
            + FrontMatter.create().put("contentHash", ContentHash.of(text)).build() + "\n"; //$NON-NLS-1$ //$NON-NLS-2$
        String notice = text.length() > shown.length()
            ? OutputSizeGuard.buildTruncationNotice(text.length(), budget) : ""; //$NON-NLS-1$
        return heading + fence + "text\n" + shown + "\n" + fence + "\n" + notice; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private static byte[] bytes(IFile file) throws CoreException, IOException
    {
        try (InputStream input = file.getContents())
        {
            return input.readAllBytes();
        }
    }

    /** Template text is read and written only inside its project ({@link WorkspacePaths#physicallyInside}). */
    private static void requireInsideProject(IFile file)
    {
        if (!WorkspacePaths.physicallyInside(file.getProject(), file))
        {
            throw Refusals.state("Template.txt resolves outside the project (a linked folder, a symbolic link or a " //$NON-NLS-1$
                + "junction); nothing was read or written. Check the project folders in EDT."); //$NON-NLS-1$
        }
    }

    /** Resolve the same project filesystem service the creation wizards use. */
    public static IFile contentFile(IProject project, BasicTemplate template)
    {
        var plugin = MdPlugin.getDefault();
        if (plugin == null || plugin.getInjector() == null)
        {
            throw new IllegalStateException("EDT metadata services are unavailable; retry after initialization."); //$NON-NLS-1$
        }
        IProjectFileSystemSupportProvider provider =
            plugin.getInjector().getInstance(IProjectFileSystemSupportProvider.class);
        IProjectFileSystemSupport filesystem = provider.getProjectFileSystemSupport(project);
        IFile file = filesystem == null ? null
            : filesystem.getFile(template, MdClassPackage.Literals.BASIC_TEMPLATE__TEMPLATE);
        if (file == null)
        {
            throw new IllegalStateException("Cannot resolve template content file; refresh the project and retry."); //$NON-NLS-1$
        }
        return file;
    }

    /** EDT owns the layout. Check both Eclipse and the disk in case the project has not refreshed. */
    static String binaryDestination(IProject project, IFile file)
    {
        Path root = WorkspacePaths.localPath(project.getLocation());
        Path path = WorkspacePaths.localPath(file.getLocation());
        if (root == null || path == null || !path.isAbsolute() || !WorkspacePaths.contains(root, path))
        {
            throw Refusals.state("Cannot resolve a local binary template file inside the project."); //$NON-NLS-1$
        }
        if (!WorkspacePaths.physicallyInside(project, file))
        {
            throw Refusals.state("Binary template file resolves outside the project or cannot be verified. " //$NON-NLS-1$
                + "Check the project folders."); //$NON-NLS-1$
        }
        if (file.exists() || !Files.notExists(path, LinkOption.NOFOLLOW_LINKS))
        {
            throw Refusals.state("Binary template destination is occupied or inaccessible. Check the project and refresh EDT."); //$NON-NLS-1$
        }
        return path.normalize().toString();
    }

    /** The answer's words for a new binary template: where its content came from, or that it has none. */
    static String binaryNote(Path source)
    {
        return source == null
            ? ". It has no content file; to supply one, create it with templateFile ('<root>/<file>')" //$NON-NLS-1$
            : ". Its content was copied from " + AllowedRoots.displayOr(source, "templateFile"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** {@link Context#close()} could not put every changed template file back after a failed transaction. */
    public static final class RollbackFailure extends IllegalStateException
    {
        private static final long serialVersionUID = 1L;

        RollbackFailure(String message, Throwable cause)
        {
            super(message, cause);
        }
    }

    /**
     * The answer for a write that failed inside a {@link Context}: {@code errorJson} unchanged, or, when the file
     * rollback failed too, that error naming the files left changed and marked {@code mutationOutcomeUnknown}.
     */
    public static String failureAnswer(Throwable failure, String errorJson)
    {
        RollbackFailure rollback = rollbackFailure(failure);
        return rollback == null ? errorJson
            : MutationMarkers.markErrorWithUnknownMutationOutcome(ToolResult.appendErrorNote(errorJson,
                rollback.getMessage()));
    }

    /** try-with-resources attaches the close failure to the body's failure as a suppressed exception. */
    private static RollbackFailure rollbackFailure(Throwable failure)
    {
        if (failure == null || failure instanceof RollbackFailure)
        {
            return (RollbackFailure)failure;
        }
        for (Throwable suppressed : failure.getSuppressed())
        {
            if (suppressed instanceof RollbackFailure own)
            {
                return own;
            }
        }
        return null;
    }

    /**
     * File changes accompany a BM transaction. Restore original bytes if that transaction fails,
     * since Eclipse file operations are not rolled back by BM itself.
     */
    public static final class Context implements AutoCloseable
    {
        private final IProject project;
        private final Map<IFile, byte[]> originals = new LinkedHashMap<>();
        private final Set<IFile> changed = new LinkedHashSet<>();
        private boolean committed;
        private final Path binarySource;
        private String binaryNote;

        /** For a new binary template, where its content came from or that it has none; otherwise null. */
        public String binaryNote()
        {
            return binaryNote;
        }

        public Context(IProject project)
        {
            this(project, null);
        }

        /** @param binarySource the file a new AddIn or BinaryData template copies in, or null */
        public Context(IProject project, Path binarySource)
        {
            this.project = project;
            this.binarySource = binarySource;
        }

        private void remember(IFile file)
        {
            if (!originals.containsKey(file))
            {
                try
                {
                    originals.put(file, file.exists() ? bytes(file) : null);
                }
                catch (CoreException | IOException error)
                {
                    throw new IllegalStateException("Cannot snapshot template content before writing; refresh the project and retry.", error); //$NON-NLS-1$
                }
            }
        }

        private void beforeWrite(IFile file)
        {
            remember(file);
            changed.add(file);
        }

        public String initialize(BasicTemplate template, TemplateType type, IBmTransaction tx)
        {
            template.setTemplateType(type);
            IFile file = contentFile(project, template);
            if (isBinary(type))
            {
                binaryDestination(project, file);
                if (binarySource != null)
                {
                    beforeWrite(file);
                    copyIn(file, binarySource);
                }
                binaryNote = TemplateContentSupport.binaryNote(binarySource);
            }
            else if (binarySource != null)
            {
                throw Refusals.argument("templateFile applies only to an AddIn or BinaryData template; " //$NON-NLS-1$
                    + "drop it or set templateType to one of them."); //$NON-NLS-1$
            }
            if (type == TemplateType.TEXT_DOCUMENT && !file.exists())
            {
                beforeWrite(file);
            }
            EdtAccess.Projects activator = EdtAccess.projects();
            var manager = activator.getDtProjectManager();
            IDtProject dtProject = manager == null ? null : manager.getDtProject(project);
            return TemplateContentSupport.initialize(template, type, tx, dtProject,
                activator.getTopObjectFqnGenerator(), file);
        }

        public String retype(BasicTemplate template, TemplateType type, IBmTransaction tx)
        {
            if (template.getTemplateType() == type)
            {
                return null;
            }
            String refusal = unsupportedRetypeError(type, String.valueOf(type));
            if (refusal != null)
            {
                throw Refusals.argument(refusal);
            }
            TemplateType oldType = template.getTemplateType();
            IFile oldFile = contentFile(project, template);
            final IFile newFile;
            // Ask EDT for the new type's path, then restore the type before the shared guard.
            // This is inside the write boundary and performs no file mutation.
            try
            {
                template.setTemplateType(type);
                newFile = contentFile(project, template);
            }
            finally
            {
                template.setTemplateType(oldType);
            }
            EdtAccess.Projects activator = EdtAccess.projects();
            var manager = activator.getDtProjectManager();
            IDtProject dtProject = manager == null ? null : manager.getDtProject(project);
            // The shared retype guard runs before any file change is enlisted.
            requireEmpty(template, oldFile, dtProject);
            if (type == TemplateType.TEXT_DOCUMENT && !newFile.exists())
            {
                beforeWrite(newFile);
            }
            // The model is retyped first: deleting an attached spreadsheet's Template.mxlx before the
            // content is detached turns it into an unresolved proxy, which the guard reads as content.
            String fqn = TemplateContentSupport.retype(template, type, tx, dtProject,
                activator.getTopObjectFqnGenerator(), oldType == TemplateType.TEXT_DOCUMENT ? oldFile : newFile);
            try
            {
                if (oldFile.exists() && !oldFile.equals(newFile))
                {
                    ICoreRunnable operation = monitor -> {
                        // An editor may have saved text since the early guard. The final check and the
                        // delete hold both file rules; a refusal here escapes the BM write lambda, so the
                        // transaction rolls the retype back and nothing is deleted.
                        if (oldType == TemplateType.TEXT_DOCUMENT && !readText(oldFile).isEmpty())
                        {
                            throw contentRefusal(template);
                        }
                        beforeWrite(oldFile);
                        oldFile.delete(IResource.KEEP_HISTORY, null);
                    };
                    underRule(oldFile, fileRule(oldFile), operation);
                }
            }
            catch (CoreException error)
            {
                throw new IllegalStateException("Cannot remove the old empty template content file.", error);
            }
            return fqn;
        }

        public void commit()
        {
            committed = true;
        }

        private static void copyIn(IFile file, Path source)
        {
            try
            {
                underRule(file, fileRule(file), monitor -> {
                    FileUtil.createEmptyFileIfNotExist(file);
                    try (InputStream in = Files.newInputStream(source))
                    {
                        file.setContents(in, IResource.KEEP_HISTORY, monitor);
                    }
                    catch (IOException error)
                    {
                        throw new CoreException(new org.eclipse.core.runtime.Status(org.eclipse.core.runtime.IStatus.ERROR,
                            PluginContext.PLUGIN_ID, copyFailure(source, error), error));
                    }
                });
            }
            catch (CoreException error)
            {
                throw new IllegalStateException(copyFailure(source, error), error);
            }
        }

        /** A copy failure named by the file's root address; platform messages carry host paths. */
        static String copyFailure(Path source, Throwable error)
        {
            Throwable cause = error instanceof CoreException && error.getCause() != null ? error.getCause() : error;
            return "Cannot copy templateFile '" //$NON-NLS-1$
                + AllowedRoots.displayOr(source, String.valueOf(source.getFileName())) + "' into the template (" //$NON-NLS-1$
                + cause.getClass().getSimpleName() + "); check that it still exists and is readable, then retry."; //$NON-NLS-1$
        }

        @Override
        public void close()
        {
            if (committed)
            {
                return;
            }
            List<String> kept = new ArrayList<>();
            Exception first = null;
            for (Map.Entry<IFile, byte[]> original : originals.entrySet())
            {
                IFile file = original.getKey();
                if (!changed.contains(file))
                {
                    continue;
                }
                try
                {
                    // Bounded like the change it undoes (#1352); given up, the file keeps this call's text.
                    underRule(file, fileRule(file), monitor -> restore(file, original.getValue()));
                }
                catch (CoreException | RuntimeException error)
                {
                    kept.add(file.getFullPath() + " (" + error.getMessage() + ")"); //$NON-NLS-1$ //$NON-NLS-2$
                    first = first == null ? error : first;
                }
            }
            if (first != null)
            {
                throw new RollbackFailure("The template file rollback after the failed transaction failed too: " //$NON-NLS-1$
                    + String.join(", ", kept) + " may keep the content this call wrote. Check those files on disk " //$NON-NLS-1$ //$NON-NLS-2$
                    + "(git status lists them) and restore them before retrying.", first); //$NON-NLS-1$
            }
        }

        private static void restore(IFile file, byte[] bytes) throws CoreException
        {
            if (bytes == null)
            {
                if (file.exists())
                {
                    file.delete(IResource.KEEP_HISTORY, null);
                }
            }
            else if (file.exists())
            {
                file.setContents(new ByteArrayInputStream(bytes), IResource.KEEP_HISTORY, null);
            }
            else
            {
                file.create(new ByteArrayInputStream(bytes), true, null);
            }
        }
    }
}
