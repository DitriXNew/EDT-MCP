/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils.MetadataTypeInfo;

/**
 * How a full-text search names the file a hit is in, read off the path by its spelling alone (a search reports
 * thousands of hits; none costs a model read): a template body ({@code Template.txt}, {@code Template.dcs}) by the
 * template's FQN, the address {@code dcs} and {@code template_content} take; a BSL module by its ({@code fqn},
 * {@code moduleType}) pair ({@link ModuleAddressAnswer}); any other file by its project-relative name with
 * {@code outsideMetadata}.
 */
public final class SearchHit
{
    /** The file name EDT gives a template body, before its extension. */
    private static final String TEMPLATE_STEM = "Template."; //$NON-NLS-1$
    private static final String TEMPLATES_FOLDER = "Templates"; //$NON-NLS-1$
    private static final String TEMPLATES_FEATURE = "templates"; //$NON-NLS-1$
    private static final String TEMPLATE_KIND = ".Template."; //$NON-NLS-1$

    private final String templateFqn;
    private final ModuleAddressAnswer module;

    private SearchHit(String templateFqn, ModuleAddressAnswer module)
    {
        this.templateFqn = templateFqn;
        this.module = module;
    }

    /**
     * @param projectRelativePath the file's path relative to its project ({@code src/...}), either separator
     * @return how the file is named
     * @throws IllegalArgumentException when the path is {@code null} or empty
     */
    public static SearchHit ofPath(String projectRelativePath)
    {
        // First: it owns the refusal of a missing path.
        ModuleAddressAnswer module = ModuleAddressAnswer.ofPath(projectRelativePath);
        String template = templateFqn(projectRelativePath);
        return template != null ? new SearchHit(template, null) : new SearchHit(null, module);
    }

    /**
     * The FQN of the template whose body a file is, read off EDT's export layout:
     * {@code CommonTemplates/<Name>/Template.<ext>} is {@code CommonTemplate.<Name>};
     * {@code <TypeFolder>/<Owner>/Templates/<Name>/Template.<ext>} is {@code <Type>.<Owner>.Template.<Name>} when
     * that type owns templates. Any other layout has none, never a guessed one.
     *
     * @param path the path relative to the project ({@code src/...}) or to {@code src}; either separator
     * @return the template FQN, or {@code null}
     */
    public static String templateFqn(String path)
    {
        if (path == null)
        {
            return null;
        }
        String[] parts = path.replace('\\', '/').split("/", -1); //$NON-NLS-1$
        int start = parts.length > 0 && BslModuleUtils.SOURCE_FOLDER.equals(parts[0]) ? 1 : 0;
        int count = parts.length - start;
        if (count != 3 && count != 5)
        {
            return null;
        }
        if (hasEmptySegment(parts, start) || !isTemplateBody(parts[parts.length - 1]))
        {
            return null;
        }
        String type = MetadataTypeUtils.getTypeByDirectoryName(parts[start]);
        if (type == null)
        {
            return null;
        }
        boolean commonTemplate = MetadataTypeInfo.COMMON_TEMPLATE.getEnglishSingular().equals(type);
        if (count == 3)
        {
            return commonTemplate ? type + '.' + parts[start + 1] : null;
        }
        return !commonTemplate && TEMPLATES_FOLDER.equals(parts[start + 2])
            && MetadataTypeUtils.typeCanContain(type, TEMPLATES_FEATURE)
            ? type + '.' + parts[start + 1] + TEMPLATE_KIND + parts[start + 3] : null;
    }

    private static boolean hasEmptySegment(String[] parts, int start)
    {
        for (int i = start; i < parts.length; i++)
        {
            if (parts[i].isEmpty())
            {
                return true;
            }
        }
        return false;
    }

    /** Whether a file name is {@code Template.<ext>} with an extension other than a module's. */
    private static boolean isTemplateBody(String file)
    {
        return file.startsWith(TEMPLATE_STEM) && file.length() != TEMPLATE_STEM.length()
            && !file.endsWith(BslModuleAddress.BSL_EXTENSION);
    }

    /** @return whether the file is a template body */
    public boolean isTemplate()
    {
        return templateFqn != null;
    }

    /** @return whether the file is neither a template body nor a module of the metadata tree */
    public boolean outsideMetadata()
    {
        return templateFqn == null && module.outsideMetadata();
    }

    /** @return the template FQN or the module owner's FQN; {@code null} outside metadata */
    public String fqn()
    {
        return templateFqn != null ? templateFqn : module.fqn();
    }

    /** @return the module kind token; {@code null} for a template or outside metadata */
    public String moduleType()
    {
        return templateFqn != null ? null : module.moduleType();
    }

    /** @return the module answer; {@code null} for a template */
    public ModuleAddressAnswer module()
    {
        return module;
    }

    /** @return one line of prose: {@code Report.Stock.Template.Main}, {@code CommonModule.Calc Module}, or {@code src/x.bsl (outsideMetadata)} */
    public String label()
    {
        return templateFqn != null ? templateFqn : module.label();
    }

    /**
     * The {@code fqn} and {@code moduleType} table cells, raw ({@link MarkdownUtils#tableRow} escapes them): a template
     * has no module type; outside metadata the file name and {@code outsideMetadata}.
     *
     * @return the two cells
     */
    public String[] cells()
    {
        return templateFqn != null ? new String[] { templateFqn, "" } : module.markdownCells(); //$NON-NLS-1$
    }

    /** @return the column headers of {@link #cells()} */
    public static String[] headers()
    {
        return new String[] { McpKeys.FQN, McpKeys.MODULE_TYPE };
    }

    @Override
    public String toString()
    {
        return label();
    }
}
