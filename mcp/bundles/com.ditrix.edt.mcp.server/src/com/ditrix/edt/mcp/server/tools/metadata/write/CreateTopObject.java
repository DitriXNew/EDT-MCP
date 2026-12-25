/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.*;
import static com.ditrix.edt.mcp.server.tools.metadata.write.CreationModel.BmContext;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EReference;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.core.model.IModelObjectFactory;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ScriptVariant;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.Session;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver.CreateTarget;
import com.ditrix.edt.mcp.server.utils.MetadataOrdering;
import com.ditrix.edt.mcp.server.utils.QueryValidationJobs;
import com.ditrix.edt.mcp.server.utils.RoleRightsWriter;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.TemplateContentSupport;

/** Creates one configuration object, initializes its content and registers the object. */
public final class CreateTopObject
{
    private final Session session;

    CreateTopObject(Session session)
    {
        this.session = session;
    }

    /**
     * Immutable inputs for a top-level object create, grouping the request so
     * {@link #createTopLevel(TopLevelRequest)} takes one holder instead of a long argument list.
     */
    static final class TopLevelRequest
    {
        final IProject project;
        final Configuration config;
        final String projectName;
        final CreateTarget target;
        final String normFqn;
        final Props props;
        final Map<String, String> synonyms;
        /** Declared locales with no synonym yet; {@code null} when no synonym was written. */
        final List<String> localesMissing;
        /** Whether the synonym went to a declared language the configuration itself does not use. */
        final boolean localeUnused;
        final TypeSpecific typeSpecific;
        final MdNameNormalizer.Report normReport;

        TopLevelRequest(IProject project, Configuration config, String projectName, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
            CreateTarget target, String normFqn, Props props, Map<String, String> synonyms,
            List<String> localesMissing, boolean localeUnused, TypeSpecific typeSpecific,
            MdNameNormalizer.Report normReport)
        {
            this.localesMissing = localesMissing;
            this.localeUnused = localeUnused;
            this.project = project;
            this.config = config;
            this.projectName = projectName;
            this.target = target;
            this.normFqn = normFqn;
            this.props = props;
            this.synonyms = synonyms;
            this.typeSpecific = typeSpecific;
            this.normReport = normReport;
        }
    }

    Supplier<String> createTopLevel(TopLevelRequest req)
    {
        // Any configuration top-level type resolved by MetadataTypeUtils is attempted: the EDT
        // model-object factory produces the EDT "New"-wizard default content. A type the factory
        // cannot instantiate fails gracefully below (clean error, no crash) rather than via a
        // hand-maintained allow-list.
        EClass eClass = CreationModel.resolveCollectionElementType(req.config, req.target.configFeatureName);
        if (eClass == null)
        {
            return () -> ToolResult.error("Could not resolve configuration collection '" //$NON-NLS-1$
                + req.target.configFeatureName + "'").toJson(); //$NON-NLS-1$
        }

        BmContext bm = CreationModel.resolveBmContext(req.project, req.projectName);
        if (bm.hasError())
        {
            return () -> bm.error;
        }
        if (!(req.config instanceof IBmObject))
        {
            return () -> ToolResult.error("Configuration is not a BM object").toJson(); //$NON-NLS-1$
        }
        final long configBmId = ((IBmObject)req.config).bmGetId();
        final String configFqn = ((IBmObject)req.config).bmGetFqn();
        final String name = req.target.childName;
        final String configFeatureName = req.target.configFeatureName;
        final IModelObjectFactory factory = bm.factory;
        final Version version = bm.version;
        final IV8Project v8Project = bm.v8Project;
        final IEObjectProvider typeProvider = MemberTypeDefaults.typeProviderFor(eClass, version);
        // Needed to name the external-property content of a CommonForm, of an XDTOPackage and the
        // rights model of a Role (all below); resolved up front like the rest of the BM services
        // this method uses, not inside the transaction.
        final ITopObjectFqnGenerator fqnGenerator = EdtAccess.projects().getTopObjectFqnGenerator();
        // The FORM factory + script variant build that content form the same way the owned-form path
        // does (issue #297).
        final IModelObjectFactory formFactory = EdtAccess.projects().getFormModelObjectFactory();
        final boolean russianAutoNames = req.config.getScriptVariant() == ScriptVariant.RUSSIAN;
        // For a FORM the generator is mandatory, exactly as on the owned-form path: a form whose
        // content could not be attached under its canonical FQN is precisely the half-created object
        // issue #297 is about, so refuse rather than report success for a form nothing can be added
        // to. A ROLE is the same case for a harder reason (below). The XDTOPackage content stays
        // best-effort by design, so the checks cover these two types only.
        if (fqnGenerator == null && MdClassPackage.Literals.ROLE.isSuperTypeOf(eClass))
        {
            return () -> ToolResult.error(ERR_NO_ROLE_FQN_GENERATOR).toJson();
        }
        if (fqnGenerator == null && MdClassPackage.Literals.BASIC_FORM.isSuperTypeOf(eClass))
        {
            return () -> ToolResult.error(ERR_NO_FQN_GENERATOR).toJson();
        }

        final CreatedObjectContent content = new CreatedObjectContent(formFactory, fqnGenerator, russianAutoNames);
        return () -> {
            final EClass createdKind;
            final String binaryNote;
            try (TemplateContentSupport.Context templates = new TemplateContentSupport.Context(req.project, req.props.templateFile))
            {
                createdKind = BmTransactions.<EClass>write(bm.bmModel, "CreateMetadataObject", (tx, pm) -> //$NON-NLS-1$
                {
                    Configuration cfg = CreationModel.transactionConfiguration(tx, configBmId);
                    EReference destination = (EReference)cfg.eClass().getEStructuralFeature(configFeatureName);
                    MetadataOrdering.validateInsertPosition(req.props.insertPosition,
                        MetadataOrdering.members(cfg, destination).size());
                    MdObject newObject = CreationModel.newTopObject(factory, eClass, v8Project, name, typeProvider);
                    if (newObject == null)
                    {
                        throw new RuntimeException("the EDT factory cannot create a '" + eClass.getName() //$NON-NLS-1$
                            + "' object"); //$NON-NLS-1$
                    }
                    CreationFeatures.applyScalarProps(newObject, req.props, req.synonyms);
                    // Type-specific defaults applied on top of the factory's default content (sets the
                    // namespace for an XDTOPackage - always non-empty, defaulted when omitted).
                    req.typeSpecific.applyTo(newObject);
                    tx.attachTopObject((IBmObject)newObject, req.normFqn);
                    CreationFeatures.addToCollection(cfg, configFeatureName, newObject);
                    MetadataOrdering.positionCreated(cfg, destination, newObject, req.props.insertPosition,
                        bm.autosort.forCollection(destination));
                    content.initialize(tx, newObject, req, bm, templates);
                    return newObject.eClass();
                });
                templates.commit();
                binaryNote = templates.binaryNote();
            }
            catch (RoleRightsWriter.RoleWriteException e)
            {
                return TemplateContentSupport.failureAnswer(e,
                    roleCreationFailure(name, RoleRightsWriter.extractErrorMessage(e)));
            }
            catch (Exception e)
            {
                Refusals.log("Error creating metadata object", e); //$NON-NLS-1$
                String message = CreationLifecycle.describeCreateFailure(Session.failure(e), req.project.getName(),
                    QueryValidationJobs.shared());
                return TemplateContentSupport.failureAnswer(e,
                    ToolResult.error("Failed to create object: " + message).toJson()); //$NON-NLS-1$
            }

            List<String> exportFqns = content.exportFqns(req, configFqn);
            boolean persisted = BmTransactions.forceExportToDisk(req.project, exportFqns);
            return session.created(new SuccessInfo(req.normFqn, createdKind, name, persisted, req.props,
                req.synonyms, req.localesMissing, req.localeUnused, req.typeSpecific,
                req.normReport), binaryNote);
        };
    }

    /** Adds the rolled-back create context without nesting the writer's error JSON. */
    public static String roleCreationFailure(String roleName, String writerMessage)
    {
        return ToolResult.error("Role '" + roleName + "' was not created. " + writerMessage).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
