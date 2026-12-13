/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags;

/**
 * Constants used across the tags module.
 * Centralizes magic strings and configuration values.
 * 
 * <p>Note: Metadata type constants are intentionally NOT defined here.
 * Use MdClassPackage.eINSTANCE.getEClassifiers() for reflection-based access
 * to all EClass types, and eClass().getName() for dynamic type name retrieval.
 * This approach supports new metadata types that may be added in future platform versions.</p>
 */
public final class TagConstants {
    
    private TagConstants() {
        // Utility class
    }
    
    // === Storage Constants ===
    
    /** Folder for project settings */
    public static final String SETTINGS_FOLDER = ".settings";
    
    /** YAML file for tag storage */
    public static final String TAGS_FILE = "metadata-tags.yaml";
    
    /**
     * Command ID for the toggle tag command.
     */
    public static final String TOGGLE_TAG_COMMAND_ID = "com.ditrix.edt.mcp.server.tags.toggleTag";

    /**
     * Command parameter ID for the tag index (1-10, where 10 is represented as 0).
     */
    public static final String PARAM_TAG_INDEX = "com.ditrix.edt.mcp.server.tags.toggleTag.index";

    // === Default Values ===
    
    /** Default tag color (gray) */
    public static final String DEFAULT_TAG_COLOR = "#808080";
    
    /** Default color icon size in pixels */
    public static final int COLOR_ICON_SIZE_SMALL = 12;
    public static final int COLOR_ICON_SIZE_NORMAL = 16;
    public static final int COLOR_ICON_SIZE_LARGE = 24;
}
