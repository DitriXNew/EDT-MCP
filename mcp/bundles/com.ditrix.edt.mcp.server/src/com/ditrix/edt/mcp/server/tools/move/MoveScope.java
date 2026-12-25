// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.move;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.OperationCanceledException;

import com._1c.g5.v8.dt.common.StringUtils;
import com._1c.g5.v8.dt.mcore.util.Environments;
import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.EventSubscription;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.BslModuleAddress;
import com.ditrix.edt.mcp.server.utils.BslModuleFiles;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.ExtensionServices;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceService;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectImportValidation;
import com.ditrix.edt.mcp.server.utils.ProjectLifecycle;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.ProjectState;
import com.ditrix.edt.mcp.server.utils.PublicationAdmission;
import com.ditrix.edt.mcp.server.utils.Refusals;

/**
 * Detached scope of a common-module move. Both endpoints belong to the named project. Only a
 * verified configuration extension can contribute additional callers. Read each model in its own
 * transaction, then resolve the workspace files outside the transactions.
 */
public record MoveScope(IFile source, IFile target, String fromName, String toName,
    List<IProject> projects, List<String> skippedProjects, List<String> metadata, List<String> blockers,
    String identity)
{
    private static final String COMMON_MODULE = "CommonModule."; //$NON-NLS-1$
    private static final String GLOBAL = "global"; //$NON-NLS-1$

    public static MoveScope resolve(String projectName, String fromFqn, String toFqn, List<String> methodNames,
        boolean includeExtensions)
    {
        // A dependent root would leave its own base outside both the identity and the final admission.
        // Verify the persistent nature and the live project kind, also on the recheck under the rule.
        var resolved = new AtomicReference<IProject>();
        String invalid = ProjectImportValidation.validateConfigurationBase(projectName, "common module", resolved); //$NON-NLS-1$
        if (invalid != null)
        {
            throw Refusals.argument(invalid);
        }
        IProject base = resolved.get();
        if (ExtensionOriginUtils.isDependentProject(base))
        {
            throw Refusals.argument("projectName must name the base configuration. " //$NON-NLS-1$
                + "Use scope=projectAndExtensions to include extension callers."); //$NON-NLS-1$
        }
        var snapshot = ProjectStateChecker.determineSearchDependencies(base);
        if (!snapshot.isDetermined())
        {
            throw Refusals.state("Cannot determine the extension scope for '" + projectName + "': " //$NON-NLS-1$ //$NON-NLS-2$
                + snapshot.undeterminedReason() + ". Check list_projects and retry when EDT is ready."); //$NON-NLS-1$
        }
        Selection selection = select(base, snapshot.getProjects(), snapshot.getExtensionProjects(),
            snapshot.getReadiness(), includeExtensions);
        if (PublicationAdmission.shared().reservedBy(selection.projects().stream().map(IProject::getName).toList()) != null)
        {
            throw Refusals.state("An extension is changing its base project. Retry when EDT is ready."); //$NON-NLS-1$
        }
        List<String> blockers = new ArrayList<>();
        List<String> metadata = new ArrayList<>();
        List<Overlay> extensions = new ArrayList<>();
        Endpoints endpoints = read(base, scope -> {
            Endpoints pair = endpoints(scope, fromFqn, toFqn, blockers);
            bindings(scope.configuration(), projectName, pair, methodNames, metadata);
            return pair;
        });
        for (IProject project : selection.projects())
        {
            if (!project.equals(base))
            {
                requireBase(projectName, project.getName(), ExtensionOriginUtils.readDeclaredBaseAsEdt(project));
                extensions.add(read(project, scope -> {
                    var extension = overlay(scope, project.getName(), endpoints, blockers);
                    bindings(scope.configuration(), project.getName(), endpoints, methodNames, metadata);
                    return extension;
                }));
            }
        }
        return new MoveScope(endpoints.from().file(base), endpoints.to().file(base),
            endpoints.from().name(), endpoints.to().name(), selection.projects(), selection.skipped(),
            metadata.stream().sorted().toList(), List.copyOf(blockers), identity(endpoints, extensions));
    }

    static String identity(Endpoints endpoints, List<Overlay> extensions)
    {
        return ContentHash.of(GsonProvider.toJson(List.of(endpoints, extensions)));
    }

    /**
     * The environments allowed to call the new export. The target may have no BSL file yet, so follow
     * BslOwnerComputerService's common-module mapping from metadata. ServerCall exposes server exports
     * in all calling environments without changing where the body itself compiles.
     */
    public Environments callableEnvironments()
    {
        IProject base = source.getProject();
        List<String> problems = new ArrayList<>();
        Endpoints pair = read(base, scope ->
            endpoints(scope, COMMON_MODULE + fromName, COMMON_MODULE + toName, problems));
        List<Overlay> extensions = new ArrayList<>();
        for (IProject project : projects)
        {
            if (!project.equals(base))
            {
                requireBase(base.getName(), project.getName(), ExtensionOriginUtils.readDeclaredBaseAsEdt(project));
                extensions.add(read(project, scope -> overlay(scope, project.getName(), pair, problems)));
            }
        }
        if (!identity.equals(identity(pair, extensions)) || !blockers.equals(problems))
        {
            throw Refusals.state("The common modules or their contexts changed. Preview again."); //$NON-NLS-1$
        }
        Map<String, Object> flags = pair.to().properties();
        boolean server = Boolean.TRUE.equals(flags.get("server")); //$NON-NLS-1$
        if (server && Boolean.TRUE.equals(flags.get("serverCall"))) //$NON-NLS-1$
        {
            return Environments.ALL;
        }
        Environments result = server ? Environments.ALL_SERVERS : Environments.EMPTY;
        if (Boolean.TRUE.equals(flags.get("clientManagedApplication"))) //$NON-NLS-1$
        {
            result = result.add(Environments.MNG_CLIENTS);
        }
        if (Boolean.TRUE.equals(flags.get("clientOrdinaryApplication"))) //$NON-NLS-1$
        {
            result = result.add(Environments.ORDINARY_CLIENTS);
        }
        if (Boolean.TRUE.equals(flags.get("externalConnection"))) //$NON-NLS-1$
        {
            result = result.add(Environments.EXTERNAL_CONN);
        }
        return result;
    }

    record Selection(List<IProject> projects, List<String> skipped) { }

    static Selection select(IProject base, List<IProject> projects, List<IProject> extensions,
        Map<String, ProjectState> readiness, boolean includeExtensions)
    {
        List<IProject> selected = new ArrayList<>();
        selected.add(base);
        if (includeExtensions)
        {
            extensions.stream().sorted(Comparator.comparing(IProject::getName)).forEach(selected::add);
        }
        for (IProject project : selected)
        {
            if (readiness.get(project.getName()) != ProjectState.READY)
            {
                throw Refusals.state("Cannot scan project '" + project.getName() //$NON-NLS-1$
                    + "' completely. Retry when list_projects shows it as ready."); //$NON-NLS-1$
            }
        }
        List<String> skipped = projects.stream().filter(project -> !selected.contains(project))
            .map(IProject::getName).sorted().toList();
        return new Selection(List.copyOf(selected), skipped);
    }

    static void requireBase(String base, String extension, ExtensionOriginUtils.DeclaredBase declared)
    {
        if (declared.state() != ExtensionOriginUtils.DeclaredBaseProject.DECLARED || !base.equals(declared.name()))
        {
            throw Refusals.state("Cannot verify that extension '" + extension + "' still belongs to '" + base //$NON-NLS-1$ //$NON-NLS-2$
                + "'. Check its base project in EDT and preview again."); //$NON-NLS-1$
        }
    }

    private static <T> T read(IProject project, Function<MetadataScope, T> inspect)
    {
        String lifecycle = ProjectLifecycle.writeRefusalOrNull(project.getName(), "move_methods"); //$NON-NLS-1$
        if (lifecycle != null)
        {
            throw Refusals.state(lifecycle);
        }
        String reload = ProjectStateChecker.checkoutReloadErrorOrNull(project);
        if (reload != null)
        {
            throw Refusals.state(reload);
        }
        var model = BmModelResolver.resolve(project);
        if (!model.isAvailable())
        {
            throw Refusals.state(model.actionableError("move_methods", "Nothing was written.")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        ProjectContext context = ProjectContext.of(project.getName());
        return BmTransactions.read(model.getModel(), "move_methods: check metadata", (tx, monitor) -> { //$NON-NLS-1$
            var root = context.resolveMetadataRootInTransaction();
            if (!root.ok() || root.scope().isExternalObjects() || root.configuration() == null
                || root.configuration().eIsProxy() || root.configuration().getUuid() == null)
            {
                throw Refusals.state("Cannot read the configuration of '" + project.getName() //$NON-NLS-1$
                    + "'. Choose a ready configuration or extension in list_projects."); //$NON-NLS-1$
            }
            for (CommonModule module : root.configuration().getCommonModules())
            {
                requireResolved(module);
            }
            return inspect.apply(root.scope());
        });
    }

    private static void requireResolved(MdObject object)
    {
        if (Thread.currentThread().isInterrupted())
        {
            throw new OperationCanceledException();
        }
        if (object == null || object.eIsProxy() || object.getName() == null || !StringUtils.isValidName(object.getName()))
        {
            throw Refusals.state("EDT could not resolve all metadata. Refresh the project and preview again."); //$NON-NLS-1$
        }
    }

    record Endpoint(String name, UUID uuid, Map<String, Object> properties)
    {
        IFile file(IProject project)
        {
            return BslModuleFiles.resolveAddressedModuleFile(project, BslModuleAddress.parse(COMMON_MODULE + name, null));
        }
    }

    record Endpoints(UUID configuration, Endpoint from, Endpoint to) { }

    static Endpoints endpoints(MetadataScope scope, String fromFqn, String toFqn, List<String> blockers)
    {
        Endpoint from = module(scope, fromFqn, "fromFqn"); //$NON-NLS-1$
        Endpoint to = module(scope, toFqn, "toFqn"); //$NON-NLS-1$
        if (from.name().equalsIgnoreCase(to.name()) || from.uuid().equals(to.uuid()))
        {
            throw Refusals.argument("fromFqn and toFqn must identify distinct common modules in the same project."); //$NON-NLS-1$
        }
        if (Boolean.TRUE.equals(from.properties().get(GLOBAL)) || Boolean.TRUE.equals(to.properties().get(GLOBAL)))
        {
            blockers.add("Choose two non-global common modules. Global methods can be called without a qualifier " //$NON-NLS-1$
                + "in other modules."); //$NON-NLS-1$
        }
        // A wider context can also be unsafe: serverCall exposes new entry points, privileged changes
        // access rights, and an additional client context recompiles a server-only method body.
        from.properties().forEach((key, value) -> {
            Object targetValue = to.properties().get(key);
            if (!GLOBAL.equals(key) && !value.equals(targetValue))
            {
                blockers.add(COMMON_MODULE + to.name() + " has " + key + "=" + targetValue //$NON-NLS-1$ //$NON-NLS-2$
                    + ". Choose a target matching " + COMMON_MODULE + from.name() + " (" + key + "=" + value + ")."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            }
        });
        return new Endpoints(scope.configuration().getUuid(), from, to);
    }

    private static Endpoint module(MetadataScope scope, String fqn, String parameter)
    {
        String canonical = MetadataTypeUtils.normalizeFqn(fqn);
        if (canonical == null || !canonical.startsWith(COMMON_MODULE) || canonical.length() == COMMON_MODULE.length()
            || !StringUtils.isValidName(canonical.substring(COMMON_MODULE.length())))
        {
            throw Refusals.argument(parameter + " must be a common module FQN, e.g. CommonModule.Calc."); //$NON-NLS-1$
        }
        if (!(unique(scope, canonical) instanceof CommonModule module) || module.getUuid() == null
            || ExtensionServices.isAdopted(module))
        {
            throw Refusals.argument(parameter + " '" + canonical + "' must name a common module owned by this project. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Use its programmatic Name from get_metadata_objects."); //$NON-NLS-1$
        }
        return new Endpoint(module.getName(), module.getUuid(), properties(module));
    }

    private static Map<String, Object> properties(CommonModule module)
    {
        return Collections.unmodifiableMap(new TreeMap<>(Map.of(
            GLOBAL, module.isGlobal(),
            "server", module.isServer(), "serverCall", module.isServerCall(), //$NON-NLS-1$ //$NON-NLS-2$
            "clientManagedApplication", module.isClientManagedApplication(), //$NON-NLS-1$
            "clientOrdinaryApplication", module.isClientOrdinaryApplication(), //$NON-NLS-1$
            "externalConnection", module.isExternalConnection(), "privileged", module.isPrivileged(), //$NON-NLS-1$ //$NON-NLS-2$
            "returnValuesReuse", String.valueOf(module.getReturnValuesReuse())))); //$NON-NLS-1$
    }

    private static MdObject unique(MetadataScope scope, String fqn)
    {
        try
        {
            return MetadataNodeResolver.resolveUniqueAddress(scope, fqn, false);
        }
        catch (MetadataNodeResolver.AmbiguousAddressException e)
        {
            throw Refusals.argument("Ambiguous common module '" + fqn + "'. Resolve duplicate Names in EDT."); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    record Adoption(String name, UUID local, UUID link) { }
    record Overlay(String project, UUID root, UUID base, List<Adoption> modules) { }

    /** A local module must not shadow either name. An adopted copy may be linked by name or by UUID. */
    static Overlay overlay(MetadataScope scope, String project, Endpoints pair, List<String> blockers)
    {
        List<Adoption> copies = new ArrayList<>();
        Configuration config = scope.configuration();
        UUID rootLink = effectiveLink(config);
        if (rootLink != null && !rootLink.equals(pair.configuration()))
        {
            blockers.add("Extension '" + project + "' refers to a different configuration UUID. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Verify its base project in EDT."); //$NON-NLS-1$
        }
        for (Endpoint endpoint : List.of(pair.from(), pair.to()))
        {
            String fqn = COMMON_MODULE + endpoint.name();
            MdObject local = unique(scope, fqn);
            if (local instanceof CommonModule module)
            {
                UUID link = effectiveLink(module);
                if (!ExtensionServices.isAdopted(module) || link != null && !link.equals(endpoint.uuid()))
                {
                    blockers.add("Extension '" + project + "' has a conflicting " + fqn //$NON-NLS-1$ //$NON-NLS-2$
                        + ". Check its link to the base module in EDT."); //$NON-NLS-1$
                }
                else
                {
                    checkAdoptedProperties(project, module, endpoint, blockers);
                }
                copies.add(new Adoption(module.getName(), module.getUuid(), link));
            }
            if (config.getCommonModules().stream().anyMatch(module ->
                endpoint.uuid().equals(effectiveLink(module))
                    && !endpoint.name().equalsIgnoreCase(module.getName())))
            {
                blockers.add("Extension '" + project + "' links another module name to " + fqn //$NON-NLS-1$ //$NON-NLS-2$
                    + ". Check the adopted module in EDT."); //$NON-NLS-1$
            }
        }
        return new Overlay(project, config.getUuid(), rootLink, List.copyOf(copies));
    }

    /** A property at None can still have an old in-memory value that EDT omits on disk. */
    private static UUID effectiveLink(MdObject owner)
    {
        UUID link = owner.getExtendedConfigurationObject();
        return link != null && AdoptedPropertyRouter.wouldDrop(owner,
            MdClassPackage.Literals.MD_OBJECT__EXTENDED_CONFIGURATION_OBJECT) ? null : link;
    }

    private static void checkAdoptedProperties(String project, CommonModule local, Endpoint endpoint,
        List<String> blockers)
    {
        properties(local).forEach((key, value) -> {
            var state = AdoptedPropertyRouter.stateOf(local, local.eClass().getEStructuralFeature(key));
            if (state != null && state != MdPropertyState.NONE && !value.equals(endpoint.properties().get(key)))
            {
                blockers.add("Extension '" + project + "' has a different " + key + " on " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + COMMON_MODULE + endpoint.name() + ". Check its execution properties in EDT."); //$NON-NLS-1$
            }
        });
    }

    static void bindings(Configuration config, String project, Endpoints pair, List<String> names, List<String> rows)
    {
        MetadataReferenceService.visitMethodBindings(config, pair.from().name(), owner -> {
            requireResolved(owner);
            return false;
        }, (owner, method) -> {
            if (names.stream().anyMatch(method::equalsIgnoreCase))
            {
                String property = owner instanceof EventSubscription ? "handler" : "methodName"; //$NON-NLS-1$ //$NON-NLS-2$
                if (AdoptedPropertyRouter.wouldDrop(owner, owner.eClass().getEStructuralFeature(property)))
                {
                    return;
                }
                if (rows.size() >= MovePlan.MAX_ROWS)
                {
                    throw Refusals.state("More than " + MovePlan.MAX_ROWS //$NON-NLS-1$
                        + " metadata bindings. Split methodNames into smaller batches."); //$NON-NLS-1$
                }
                rows.add(project + " " + MetadataNodeResolver.addressOf(owner) + "." + property //$NON-NLS-1$ //$NON-NLS-2$
                    + " - update manually from " + COMMON_MODULE + pair.from().name() + "." + method //$NON-NLS-1$ //$NON-NLS-2$
                    + " to " + COMMON_MODULE + pair.to().name() + "." + method); //$NON-NLS-1$ //$NON-NLS-2$
            }
        });
    }
}
