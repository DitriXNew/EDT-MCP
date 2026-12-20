/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.LinkedHashMap;
import java.util.Map;

import org.eclipse.core.resources.IFile;

import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.google.gson.JsonObject;

/**
 * How an answer names a module: the ({@code fqn}, {@code moduleType}) pair a caller pastes into the next call,
 * read from the file path by its spelling alone ({@link BslModuleAddress#ofPath}), so thousands of rows cost no
 * model access. A resource outside the metadata tree ({@code .project}, {@code DT-INF/PROJECT.PMF}, a stray file)
 * is named by its project-relative file name and flagged {@code outsideMetadata}; it is output only.
 *
 * <p>Use it for module files. A metadata file that is not a module ({@code .mdo}, {@code .form}) is in the
 * metadata tree: name it by the object's FQN, which the caller has from elsewhere (a marker's location).</p>
 */
public final class ModuleAddressAnswer
{
    /** The table headers of the pair; a row's {@link #markdownCells()} fill them. */
    private static final String[] HEADERS = { McpKeys.FQN, McpKeys.MODULE_TYPE };

    private final BslModuleAddress address;
    private final String file;

    private ModuleAddressAnswer(BslModuleAddress address, String file)
    {
        this.address = address;
        this.file = file;
    }

    /**
     * @param address a module address
     * @return its answer
     */
    public static ModuleAddressAnswer of(BslModuleAddress address)
    {
        if (address == null)
        {
            throw new IllegalArgumentException("address is required"); //$NON-NLS-1$
        }
        return new ModuleAddressAnswer(address, null);
    }

    /**
     * The answer for a resource by its project-relative path ({@code src/...}), by spelling alone. Only a file
     * under {@code src} is in the metadata tree: {@code CommonModules/Calc/Module.bsl} at the project root is not.
     *
     * @param projectRelativePath the path relative to the project, either separator
     * @return the module's pair, or the outside-metadata file name for any other resource
     */
    public static ModuleAddressAnswer ofPath(String projectRelativePath)
    {
        if (projectRelativePath == null || projectRelativePath.isEmpty())
        {
            throw new IllegalArgumentException("projectRelativePath is required"); //$NON-NLS-1$
        }
        String path = projectRelativePath.replace('\\', '/');
        BslModuleAddress address = path.startsWith(BslModuleUtils.SOURCE_FOLDER + '/')
            ? BslModuleAddress.ofPath(path) : null;
        return address != null ? new ModuleAddressAnswer(address, null) : new ModuleAddressAnswer(null, path);
    }

    /**
     * @param sourceRelativePath a path relative to the {@code src} folder, e.g. {@code CommonModules/Calc/Module.bsl}
     * @return the answer for that file of the metadata tree
     */
    public static ModuleAddressAnswer ofSourcePath(String sourceRelativePath)
    {
        return ofPath(BslModuleUtils.SOURCE_FOLDER + '/' + sourceRelativePath);
    }

    /**
     * @param file a workspace file
     * @return the answer for its project-relative path
     */
    public static ModuleAddressAnswer ofFile(IFile file)
    {
        return ofPath(file.getProjectRelativePath().toString());
    }

    /** @return the module address, or {@code null} for an outside-metadata resource */
    public BslModuleAddress address()
    {
        return address;
    }

    /** @return whether the resource lies outside the metadata tree */
    public boolean outsideMetadata()
    {
        return address == null;
    }

    /** @return the owner's canonical FQN, or {@code null} outside metadata */
    public String fqn()
    {
        return address == null ? null : address.fqn();
    }

    /** @return the canonical module kind token, or {@code null} outside metadata */
    public String moduleType()
    {
        return address == null ? null : address.kind().token();
    }

    /** @return the project-relative file name outside metadata, or {@code null} for a module */
    public String file()
    {
        return file;
    }

    /** @return the structured fields: {@code fqn} + {@code moduleType}, or {@code file} + {@code outsideMetadata} */
    public Map<String, Object> toMap()
    {
        Map<String, Object> fields = new LinkedHashMap<>();
        if (address != null)
        {
            fields.put(McpKeys.FQN, fqn());
            fields.put(McpKeys.MODULE_TYPE, moduleType());
        }
        else
        {
            fields.put(ModuleAddressSchema.KEY_FILE, file);
            fields.put(McpKeys.OUTSIDE_METADATA, Boolean.TRUE);
        }
        return fields;
    }

    /**
     * Adds the structured fields to a JSON row.
     *
     * @param row the row
     * @return the row
     */
    public JsonObject addTo(JsonObject row)
    {
        if (address != null)
        {
            row.addProperty(McpKeys.FQN, fqn());
            row.addProperty(McpKeys.MODULE_TYPE, moduleType());
        }
        else
        {
            row.addProperty(ModuleAddressSchema.KEY_FILE, file);
            row.addProperty(McpKeys.OUTSIDE_METADATA, Boolean.TRUE);
        }
        return row;
    }

    /** @return the column headers {@code fqn}, {@code moduleType}, for {@link MarkdownUtils#tableHeader} */
    public static String[] markdownHeaders()
    {
        return HEADERS.clone();
    }

    /**
     * The two cells under {@link #markdownHeaders()}, raw: {@link MarkdownUtils#tableRow} escapes them. A module
     * gives its pair; an outside-metadata resource its file name and {@code outsideMetadata}.
     *
     * @return the cells
     */
    public String[] markdownCells()
    {
        return address != null ? new String[] { fqn(), moduleType() }
            : new String[] { file, McpKeys.OUTSIDE_METADATA };
    }

    /** @return one line of prose: {@code Catalog.Goods ObjectModule}, or {@code .project (outsideMetadata)} */
    public String label()
    {
        return address != null ? address.describe() : file + " (" + McpKeys.OUTSIDE_METADATA + ')'; //$NON-NLS-1$
    }

    @Override
    public String toString()
    {
        return label();
    }

    @Override
    public boolean equals(Object other)
    {
        return other instanceof ModuleAddressAnswer that && java.util.Objects.equals(address, that.address)
            && java.util.Objects.equals(file, that.file);
    }

    @Override
    public int hashCode()
    {
        return java.util.Objects.hash(address, file);
    }
}
