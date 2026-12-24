/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.core.resources.IFile;

import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.utils.ToolParameterSettings;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.FrontMatter;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.BslModuleModels;
import com.ditrix.edt.mcp.server.utils.BslModuleText;
import com.ditrix.edt.mcp.server.utils.InterceptionUtils;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.ModuleAddressAnswer;
import com.ditrix.edt.mcp.server.utils.ModuleAddressArguments;
import com.ditrix.edt.mcp.server.utils.ModuleAddressSchema;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.SavedModuleSource;

/**
 * Tool to read BSL module source code (whole file or line range), addressed by fqn + moduleType.
 * Returns YAML frontmatter (projectName, fqn, moduleType, startLine, endLine, totalLines;
 * plus truncated: true, nextStartLine, hint when clamped by the configured line
 * limit) followed by the source in a fenced bsl block. For an empty file,
 * startLine/endLine are omitted and totalLines is 0.
 */
public class ReadModuleSourceTool implements IMcpTool
{
    private static final String FOOTER_LOG_CONTEXT = "read_module_source: interception footer"; //$NON-NLS-1$

    /** Replaces the interception section that could not be read; its absence would read as "none". */
    static final String FOOTER_NOT_READ = "\n> **Extension interceptions not read:** EDT did not provide this " //$NON-NLS-1$
        + "module's model, so extension methods that intercept it, or that it intercepts, are not listed. " //$NON-NLS-1$
        + "get_module_structure lists them.\n"; //$NON-NLS-1$

    public static final String NAME = "read_module_source"; //$NON-NLS-1$

    private static final String START_LINE = "startLine"; //$NON-NLS-1$
    private static final String END_LINE = "endLine"; //$NON-NLS-1$
    private static final String TEMPLATE_TYPE = "CommonTemplate"; //$NON-NLS-1$
    private static final String TEMPLATE_KIND = "Template"; //$NON-NLS-1$

    /** Fallback when the {@code maxLines} tool parameter is not configured */
    private static final int DEFAULT_MAX_LINES = 500;

    /** Reads a module file's whole text; a test substitutes it to count the reads. */
    interface TextReader
    {
        String read(IFile file) throws Exception; // NOSONAR test seam over a platform read that throws unrelated checked exceptions
    }

    /** How long the read waits for the optional interception footer before it answers without it. */
    private static final long INTERCEPTION_FOOTER_TIMEOUT_MS = 3_000L;

    private final TextReader textReader;
    private final Supplier<BoundedJob.Deadline> footerDeadline;

    public ReadModuleSourceTool()
    {
        this(BslModuleText::readFileText);
    }

    ReadModuleSourceTool(TextReader textReader)
    {
        this(textReader, () -> new BoundedJob.Deadline(INTERCEPTION_FOOTER_TIMEOUT_MS));
    }

    /** Seam: a test injects the footer's deadline with its own clock. */
    ReadModuleSourceTool(TextReader textReader, Supplier<BoundedJob.Deadline> footerDeadline)
    {
        this.textReader = textReader;
        this.footerDeadline = footerDeadline;
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Inspect the source of a complete BSL module. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('read_module_source')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return ModuleAddressSchema.addModule(JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project name (required)", true), true) //$NON-NLS-1$
            .integerProperty(START_LINE,
                "First line, 1-based inclusive; omit to read from the start.") //$NON-NLS-1$
            .integerProperty(END_LINE,
                "Last line, 1-based inclusive; omit to read to the end.") //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.MARKDOWN;
    }

    @Override
    public String getResultFileName(Map<String, String> params)
    {
        String name = ModuleAddressArguments.resultFileStem(params);
        return name == null ? "module-source.md" : "source-" + name + ".md"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String err = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, McpKeys.FQN);
        if (err != null)
        {
            return err;
        }

        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        int startLine = JsonUtils.extractIntArgument(params, START_LINE, -1);
        int endLine = JsonUtils.extractIntArgument(params, END_LINE, -1);

        String template = templateRefusal(JsonUtils.extractStringArgument(params, McpKeys.FQN));
        if (template != null)
        {
            return ToolResult.error(template).toJson();
        }
        ModuleAddressArguments.Outcome target = ModuleAddressArguments.read(params, ProjectContext.of(projectName),
            ModuleAddressArguments.Need.EXISTING_FILE);
        if (!target.ok())
        {
            return target.errorJson();
        }
        IFile file = target.module().file();
        ModuleAddressAnswer module = ModuleAddressAnswer.of(target.module().address());

        try
        {

            // Read the file once (UTF-8 BOM detection): the lines and the hash come from one text.
            String text = textReader.read(file);
            List<String> allLines = text.lines().toList();

            int totalLines = allLines.size();

            // Revision token for the optimistic-lock round-trip: hash the WHOLE file
            // (not the returned range) from the same canonical text write_module_source
            // recomputes (readFileText, \n-normalized), so a write with this exact
            // expectedHash matches when nothing changed. Whole-file even on a range read,
            // because a write targets the whole module.
            String contentHash = ContentHash.of(text.replace("\r\n", "\n")); //$NON-NLS-1$ //$NON-NLS-2$

            // Handle empty file
            if (totalLines == 0)
            {
                return formatOutput(projectName, module, allLines, 0, 0, 0, false, contentHash);
            }

            // A startLine past the end is refused: clamping it would answer with the last line
            // as if it were the line asked for.
            if (startLine > totalLines)
            {
                return ToolResult.error("startLine " + startLine + " is past the end of the module: totalLines is " //$NON-NLS-1$ //$NON-NLS-2$
                    + totalLines + ". Pass a startLine from 1 to " + totalLines //$NON-NLS-1$
                    + ", or omit it to read from the beginning.").toJson(); //$NON-NLS-1$
            }

            // Determine range
            int from = 1;
            int to = totalLines;

            if (startLine > 0)
            {
                from = Math.max(1, Math.min(startLine, totalLines));
            }
            if (endLine > 0)
            {
                to = Math.max(from, Math.min(endLine, totalLines));
            }

            // Clamp to the configured line limit
            int maxLines = ToolParameterSettings.getInstance()
                .getParameterValue(NAME, "maxLines", DEFAULT_MAX_LINES); //$NON-NLS-1$
            boolean truncated = false;
            if (to - from + 1 > maxLines)
            {
                to = from + maxLines - 1;
                truncated = true;
            }

            String output = formatOutput(projectName, module, allLines, from, to, totalLines, truncated, contentHash);

            // Keep the optional model footer on the windowed path; file reads also work without it.
            String interception = interceptionFooter(file);
            return interception != null ? output + interception : output;
        }
        catch (Exception e)
        {
            String refusal = Refusals.messageOf(e);
            if (refusal != null)
            {
                return ToolResult.error(refusal).toJson();
            }
            return ToolResult.error("Error reading file: " + e.getMessage()).toJson(); //$NON-NLS-1$
        }
    }

    /**
     * The refusal of a text template's FQN: a template is not a BSL module and has its own tools.
     *
     * @param fqn the requested owner, may be {@code null}
     * @return the refusal, or {@code null} when the FQN names no template
     */
    static String templateRefusal(String fqn)
    {
        if (fqn == null || fqn.isBlank())
        {
            return null;
        }
        // -1 keeps the empty segments of "." and "..": the shared validator refuses them as malformed.
        String[] parts = fqn.trim().split("\\.", -1); //$NON-NLS-1$
        boolean template = TEMPLATE_TYPE.equals(MetadataTypeUtils.toEnglishSingular(parts[0]));
        for (int i = 2; !template && i < parts.length; i += 2)
        {
            MetadataTypeUtils.NestedKindInfo kind = MetadataTypeUtils.resolveNestedKind(parts[i]);
            template = kind != null && TEMPLATE_KIND.equals(kind.getEnglish());
        }
        return template ? "'" + fqn.trim() + "' is a template, not a BSL module. Read a template with " //$NON-NLS-1$ //$NON-NLS-2$
            + "get_metadata_details and edit it with template_content." : null; //$NON-NLS-1$
    }

    /**
     * Formats module source output as YAML frontmatter + fenced BSL code block.
     *
     * @param projectName EDT project name (for frontmatter)
     * @param module the module's address (for frontmatter)
     * @param allLines all source lines of the file
     * @param from 1-based start line (inclusive); ignored when totalLines == 0
     * @param to 1-based end line (inclusive); ignored when totalLines == 0
     * @param totalLines total line count in the file (0 for empty file)
     * @param truncated true if the returned range was clamped by the configured line limit
     * @param contentHash opaque whole-file revision token to round-trip into
     *     write_module_source's expectedHash; omitted from the frontmatter when null
     * @return formatted result string
     */
    static String formatOutput(String projectName, ModuleAddressAnswer module, List<String> allLines, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        int from, int to, int totalLines, boolean truncated, String contentHash)
    {
        FrontMatter fm = FrontMatter.create()
            .put(McpKeys.PROJECT_NAME, projectName)
            .putModule(module);

        if (contentHash != null)
        {
            fm.put("contentHash", contentHash); //$NON-NLS-1$
        }

        if (totalLines > 0)
        {
            fm.put(START_LINE, from)
                .put(END_LINE, to);
        }

        fm.put("totalLines", totalLines); //$NON-NLS-1$

        if (truncated)
        {
            fm.put("truncated", true); //$NON-NLS-1$
            fm.put("nextStartLine", to + 1); //$NON-NLS-1$
            fm.put("hint", //$NON-NLS-1$
                "Output clamped to the configured line limit. " //$NON-NLS-1$
                + "To continue reading, call read_module_source again with the same projectName, fqn and moduleType " //$NON-NLS-1$
                + "and startLine=" + (to + 1) + ". " //$NON-NLS-1$
                + "For an overview of procedures, functions and regions, call get_module_structure."); //$NON-NLS-1$
        }

        StringBuilder sb = new StringBuilder();
        sb.append("```bsl\n"); //$NON-NLS-1$
        if (totalLines > 0)
        {
            for (int i = from - 1; i < to; i++)
            {
                sb.append(allLines.get(i)).append('\n');
            }
        }
        sb.append("```\n"); //$NON-NLS-1$

        return fm.wrapContent(sb.toString());
    }

    /**
     * Windowed enrichment for the file already selected by the caller. It parses the module from its
     * saved file inside a BM read and a heavy-parse slot, bounded by the footer deadline. A read EDT fails
     * while it restarts the project's context is retried once; a footer that still could not be read is
     * said so, because an omitted section means "no interceptions".
     *
     * @return the text to append, or {@code null} for nothing
     */
    private String interceptionFooter(IFile file)
    {
        if (HostKind.current() == HostKind.HEADLESS)
        {
            return null;
        }
        String projectName = file.getProject().getName();
        AtomicReference<String> footer = new AtomicReference<>();
        ReadToolExecution.dispatchReadToolOnCaller(projectName, FOOTER_LOG_CONTEXT, () -> {
            footer.set(parsedFooter(file, projectName));
            return ""; //$NON-NLS-1$
        }, e -> ""); //$NON-NLS-1$
        String read = footer.get();
        return read == null ? FOOTER_NOT_READ : read;
    }

    /** The footer, empty when the module has none, or {@code null} when it could not be read in time. */
    private String parsedFooter(IFile file, String projectName)
    {
        try
        {
            // The saved-source scope is per thread, so it opens on the job that parses; its note rides with
            // the footer, and an abandoned footer brings neither.
            return ReadToolExecution.parseOnHostBy(file.getProject(), NAME, footerDeadline.get(),
                () -> SavedModuleSource.noteUnsavedEditors(() -> {
                    Module module = BslModuleModels.loadModuleOrThrowOnRestart(file);
                    if (module == null)
                    {
                        return FOOTER_NOT_READ;
                    }
                    String section = InterceptionUtils.moduleFooterOrThrow(module);
                    return section != null ? section : ""; //$NON-NLS-1$
                }));
        }
        catch (RuntimeException e)
        {
            if (PlatformFailures.restartReason(e, projectName) != null)
            {
                throw e;
            }
            Log.warning(FOOTER_LOG_CONTEXT + " unavailable: " + e.getMessage()); //$NON-NLS-1$
            return null;
        }
    }
}
