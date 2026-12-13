/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.function.Supplier;

import com._1c.g5.v8.dt.form.service.attribute.FormAttributeManagementService;
import com._1c.g5.v8.dt.form.service.datasourceinfo.IDataSourceInfoAssociationService;
import com._1c.g5.wiring.ServiceAccess;

/** Supplies the EDT data tree and attribute services shared by form writers. */
final class FormDataServices
{
    private FormDataServices() {}

    /** Same service-access pattern as UseAlwaysSupport; replaceable only by headless tests. */
    static Supplier<IDataSourceInfoAssociationService> dataSourcesSource =
        () -> ServiceAccess.get(IDataSourceInfoAssociationService.class);

    static Supplier<FormAttributeManagementService> attributeManagementSource = () -> {
        EdtAccess.Editors editors = EdtAccess.editors();
        return editors == null ? null : editors.getFormAttributeManagementService();
    };
}
