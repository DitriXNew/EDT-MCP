/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.*;

import java.util.List;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.model.IModelObjectFactory;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.MetadataWriteServices;

/** Resolves form creation services and collects dirty model addresses for export. */
final class OwnedFormServices
{
    private OwnedFormServices() {}

    /**
     * The EDT services a form OBJECT create needs (the mdclass and form model-object factories, the
     * top-object FQN generator, the BM model and the platform version), or a ready-to-return JSON
     * error when any required service is unavailable.
     */
    static final class FormObjectServices
    {
        IModelObjectFactory mdFactory;
        IModelObjectFactory formFactory;
        ITopObjectFqnGenerator fqnGenerator;
        IBmModel bmModel;
        Version version;
        IV8Project v8Project;
        /** Non-null when resolution failed: a JSON error to return verbatim. */
        String error;

        boolean hasError()
        {
            return error != null;
        }
    }

    /**
     * Resolves the services needed to create a form OBJECT for {@code project} (named
     * {@code projectName} for error messages), or returns a holder carrying a JSON error when any
     * required service is unavailable. Side-effect-free.
     */
    static FormObjectServices resolveFormObjectServices(IProject project, String projectName)
    {
        FormObjectServices svc = new FormObjectServices();
        MetadataWriteServices shared = MetadataWriteServices.resolve(project);
        svc.formFactory = EdtAccess.projects().getFormModelObjectFactory();
        svc.fqnGenerator = EdtAccess.projects().getTopObjectFqnGenerator();
        if (shared.failure == MetadataWriteServices.Failure.SERVICES_UNAVAILABLE)
        {
            svc.error = ToolResult.error(ERR_SERVICES_UNAVAILABLE).toJson();
            return svc;
        }
        if (svc.fqnGenerator == null)
        {
            svc.error = ToolResult.error(ERR_NO_FQN_GENERATOR).toJson();
            return svc;
        }
        if (shared.error != null)
        {
            svc.error = ToolResult.error((shared.failure == MetadataWriteServices.Failure.PROJECT_UNAVAILABLE
                ? ERR_NO_V8_PROJECT : ERR_NO_BM_MODEL) + projectName).toJson();
            return svc;
        }
        svc.mdFactory = shared.factory;
        svc.version = shared.version;
        svc.v8Project = shared.v8Project;
        svc.bmModel = shared.model;
        return svc;
    }

    /**
     * Builds the force-export dirty list for a form OBJECT create: the content form's own Form.form
     * (its FQN, generated inside the tx) and the owner .mdo (which registers the form), each when
     * present. Side-effect-free.
     */
    static List<String> formObjectDirtyFqns(String contentFormFqn, String ownerFqn)
    {
        java.util.List<String> dirty = new java.util.ArrayList<>();
        if (contentFormFqn != null && !contentFormFqn.isEmpty())
        {
            dirty.add(contentFormFqn);
        }
        if (ownerFqn != null && !ownerFqn.isEmpty())
        {
            dirty.add(ownerFqn);
        }
        return dirty;
    }

    /** Builds the success JSON for a created form OBJECT. Side-effect-free: pure formatting. */
    static String buildFormObjectResult(String normFqn, String formName, boolean persisted, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        boolean setAsDefault, boolean generateContent, Props props, String synonymLanguage,
        List<String> localesMissing, boolean localeUnused, MdNameNormalizer.Report normReport)
    {
        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, VAL_CREATED)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put("kind", "Form") //$NON-NLS-1$ //$NON-NLS-2$
            .put("name", formName) //$NON-NLS-1$
            .put(KEY_PERSISTED, persisted)
            .put(KEY_SET_AS_DEFAULT, setAsDefault)
            .put(KEY_GENERATE_CONTENT, generateContent);
        if (props.synonym != null && !props.synonym.isEmpty() && synonymLanguage != null)
        {
            result.put(KEY_SYNONYM, props.synonym).put(KEY_LANGUAGE, synonymLanguage);
            if (localesMissing != null)
            {
                result.put(KEY_LOCALES_MISSING, localesMissing);
            }
            if (localeUnused)
            {
                result.put(KEY_LOCALE_UNUSED, true);
            }
        }
        normReport.addTo(result);
        return result.put(McpKeys.MESSAGE, "Created form " + MetadataTypeUtils.toCanonicalEnglishFqn(normFqn) //$NON-NLS-1$
            + ". Add structure with create_metadata on a form-member FQN " //$NON-NLS-1$
            + "(e.g. " + MetadataTypeUtils.toCanonicalEnglishFqn(normFqn) + ".Attribute.<Name>).").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
