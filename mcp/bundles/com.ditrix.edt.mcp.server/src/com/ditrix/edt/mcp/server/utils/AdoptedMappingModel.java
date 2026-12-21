// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.md.extension.IMdAdoptedPropertyAccess;
import com._1c.g5.v8.dt.md.extension.IMdPropertyTypeProvider;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.utils.AdoptedMappingPlan.Context;
import com.ditrix.edt.mcp.server.utils.AdoptedMappingPlan.Ref;
import com.ditrix.edt.mcp.server.utils.AdoptedMappingPlan.Row;

/** EDT boundary for a mapping call. Every snapshot contains data only, including file owners. */
public final class AdoptedMappingModel implements AdoptedMappingWriter.Environment, AutoCloseable
{
    private static final String PROJECT_PREFIX = "Project '"; //$NON-NLS-1$

    private static final String ROOT = "Configuration"; //$NON-NLS-1$
    private static final String PROPERTY = "extendedConfigurationObject"; //$NON-NLS-1$
    private final IProject project;
    private final IProject base;
    private final IBmModel model;
    private final IBmModel baseModel;
    private final IMdAdoptedPropertyAccess access;
    private final IMdPropertyTypeProvider types;
    private final Version version;
    private final String operation;
    private final List<String> selectors;
    private final ProjectRestartBarrier restart;

    public AdoptedMappingModel(String projectName, String operation, List<String> selectors)
    {
        ProjectContext context = ProjectContext.of(projectName);
        project = context.project();
        requireProjectAccess(projectName, context.exists(), project != null && project.isOpen());
        requireExtensionKind(projectName, ExtensionOriginUtils.isExternalObjectsProject(project),
            ExtensionOriginUtils.isClassificationUnknown(project), ExtensionOriginUtils.isExtensionProject(project));
        this.operation = operation;
        this.selectors = List.copyOf(selectors);
        model = BmModelResolver.resolve(project).getModel();
        access = ExtensionServices.adoptedPropertyAccess();
        types = ExtensionServices.propertyTypeProvider();
        version = context.platformVersion();
        requireServices(projectName, model != null && access != null && types != null && version != null);
        base = ExtensionOriginUtils.resolveBaseProject(project);
        baseModel = base != null && base.exists() && base.isOpen() ? BmModelResolver.resolve(base).getModel() : null;
        restart = ProjectRestartBarrier.prepare(project, base == null ? List.of() : List.of(base.getName()));
        if (restart == null)
        {
            throw new IllegalStateException("EDT restart service for '" + projectName //$NON-NLS-1$
                + "' is unavailable. Retry once EDT has started."); //$NON-NLS-1$
        }
    }

    public void check()
    {
        check(true);
    }

    private void check(boolean forWrite)
    {
        requireProjectAccess(project.getName(), project.exists(), project.isOpen());
        requireExtensionKind(project.getName(), ExtensionOriginUtils.isExternalObjectsProject(project),
            ExtensionOriginUtils.isClassificationUnknown(project), ExtensionOriginUtils.isExtensionProject(project));
        if (!Objects.equals(version, ProjectContext.platformVersion(project)))
        {
            throw new IllegalStateException("Runtime version changed for '" + project.getName() //$NON-NLS-1$
                + "'; call without confirm to see the current plan."); //$NON-NLS-1$
        }
        requireWriteReady(forWrite, project.getName(), () -> ProjectStateChecker.strictWriteErrorOrNull(project));
        List<String> scope = base == null ? List.of(project.getName()) : List.of(project.getName(), base.getName());
        requireStableBase(project.getName(), PublicationAdmission.shared().reservedBy(scope) != null,
            restart.restartPending(), Objects.equals(base, ExtensionOriginUtils.resolveBaseProject(project)));
        if (forWrite && HostKind.current() == HostKind.WINDOWED)
        {
            try
            {
                requireSaved(project.getName(), UnsavedModelContexts.inspect(List.of(project), ignored -> model));
            }
            catch (RuntimeException failure)
            {
                throw new IllegalStateException("Unsaved model edits in '" + project.getName() //$NON-NLS-1$
                    + "' could not be ruled out. Save its editors in EDT and retry.", failure); //$NON-NLS-1$
            }
        }
    }

    static void requireProjectAccess(String name, boolean exists, boolean open)
    {
        if (!exists)
        {
            throw new IllegalArgumentException(ProjectContext.notFoundMessage(name));
        }
        if (!open)
        {
            throw new IllegalArgumentException(PROJECT_PREFIX + name
                + "' is closed. Open it in EDT first."); //$NON-NLS-1$
        }
    }

    static void requireExtensionKind(String name, boolean external, boolean unknown, boolean extension)
    {
        if (external || unknown || !extension)
        {
            throw new IllegalArgumentException(PROJECT_PREFIX + name
                + "' is not a classified extension. Use list_projects to select an extension project."); //$NON-NLS-1$
        }
    }

    static void requireServices(String name, boolean available)
    {
        if (!available)
        {
            throw new IllegalStateException("EDT mapping services for '" + name //$NON-NLS-1$
                + "' are unavailable. Retry once EDT has started."); //$NON-NLS-1$
        }
    }

    static void requireWriteReady(boolean forWrite, String name, Supplier<String> readiness)
    {
        if (forWrite)
        {
            requireReady(name, readiness.get());
        }
    }

    static void requireReady(String name, String refusal)
    {
        if (refusal != null)
        {
            throw new IllegalStateException(PROJECT_PREFIX + name + "': " + refusal //$NON-NLS-1$
                + ". Retry once EDT is ready."); //$NON-NLS-1$
        }
    }

    static void requireStableBase(String name, boolean reserved, boolean pending, boolean sameBase)
    {
        if (reserved || pending)
        {
            throw new IllegalStateException("A base project change is in progress for '" + name //$NON-NLS-1$
                + "'; retry after it ends."); //$NON-NLS-1$
        }
        if (!sameBase)
        {
            throw new IllegalStateException("The base changed for '" + name //$NON-NLS-1$
                + "'; call without confirm to see the current plan."); //$NON-NLS-1$
        }
    }

    static void requireSaved(String name, UnsavedModelContexts.Result dirty)
    {
        if (!dirty.isVerified() || !dirty.dirtyProjects().isEmpty())
        {
            throw new IllegalStateException("Unsaved model edits in '" + name //$NON-NLS-1$
                + "' could not be ruled out. Save its editors in EDT and retry."); //$NON-NLS-1$
        }
    }

    /** Initial extension and base reads are sequential. Within write, BM borrows E's current transaction. */
    @Override
    public AdoptedMappingPlan replan()
    {
        return readPlan(true);
    }

    /** A committed write is read under BM read transactions, without a new-write readiness gate. */
    public AdoptedMappingPlan readback()
    {
        return readPlan(false);
    }

    public BuildUtils.DerivedDataState awaitVerification(long timeoutMs)
    {
        return BuildUtils.awaitDerivedDataWithin(project, timeoutMs);
    }

    private AdoptedMappingPlan readPlan(boolean forWrite)
    {
        check(forWrite);
        Snapshot snapshot = readSnapshot(model, selectors, types, version, ReferencedTopObjects::fileOwnerFqn);
        BaseIndex index = baseIndex(snapshot.refs());
        String baseName = base == null ? null : base.getName();
        ExtensionOriginUtils.DeclaredBase declared = ExtensionOriginUtils.readDeclaredBaseAsEdt(project);
        requireBase(operation, baseName, declared, index.available());
        Context context = new Context(project.getName(), snapshot.uuid(), baseName, declared.name(),
            index.uuid(), index.available(), snapshot.keepMapping());
        check(forWrite);
        return AdoptedMappingPlan.build(operation, context, snapshot.refs(), index.uuids());
    }

    static Snapshot readSnapshot(IBmModel model, List<String> selectors, IMdPropertyTypeProvider types,
        Version version, Function<MdObject, String> fileOwner)
    {
        return BmTransactions.read(model, "Read adopted mapping", (tx, monitor) -> //$NON-NLS-1$
            snapshot(root(tx), selectors, types, version, fileOwner));
    }

    static void requireBase(String operation, String baseName, ExtensionOriginUtils.DeclaredBase declared,
        boolean available)
    {
        if (AdoptedMappingPlan.RELINK.equals(operation))
        {
            if (!available)
            {
                throw new IllegalStateException("Base '" + baseName //$NON-NLS-1$
                    + "' is unavailable. Open it, or change the base with set_extension_base_project."); //$NON-NLS-1$
            }
            if (declared.state() != ExtensionOriginUtils.DeclaredBaseProject.DECLARED
                || !Objects.equals(baseName, declared.name()))
            {
                throw new IllegalStateException("Runtime base '" + baseName //$NON-NLS-1$
                    + "' differs from manifest base '" //$NON-NLS-1$
                    + declared.name()
                        + "'. Use set_extension_base_project to align them, then preview again."); //$NON-NLS-1$
            }
        }
    }

    private BaseIndex baseIndex(List<Ref> refs)
    {
        if (baseModel == null || base == null || !base.isOpen())
        {
            return new BaseIndex(false, null, Map.of());
        }
        try
        {
            return BmTransactions.read(baseModel, "Read mapping base", (tx, monitor) -> { //$NON-NLS-1$
                Configuration root = root(tx);
                return new BaseIndex(true, root.getUuid(), indexBase(root, refs));
            });
        }
        catch (MetadataNodeResolver.AmbiguousAddressException failure)
        {
            throw failure;
        }
        catch (RuntimeException failure)
        {
            // Disable needs no base. Relink refuses this unavailable reading before any write.
            return new BaseIndex(false, null, Map.of());
        }
    }

    static Map<String, UUID> indexBase(Configuration root, List<Ref> refs)
    {
        Map<String, UUID> index = new LinkedHashMap<>();
        for (Ref ref : refs)
        {
            MdObject found = resolve(root, ref.fqn());
            if (found != null && found.getUuid() != null)
            {
                index.put(ref.fqn(), found.getUuid());
            }
        }
        return index;
    }

    @Override
    public void write(Runnable work)
    {
        writeBoundary(model, work);
    }

    static void writeBoundary(IBmModel model, Runnable work)
    {
        AtomicBoolean bodyCompleted = new AtomicBoolean();
        try
        {
            BmTransactions.write(model, "Set extension object mapping", (tx, monitor) -> { //$NON-NLS-1$
                work.run();
                bodyCompleted.set(true);
                return null;
            });
        }
        catch (RuntimeException | Error failure)
        {
            if (bodyCompleted.get())
            {
                throw new AdoptedMappingWriter.UncertainWriteException(failure);
            }
            throw failure;
        }
    }

    @Override
    public void apply(Row row)
    {
        // write() has opened the transaction; read() borrows it rather than opening another one.
        BmTransactions.read(model, "Bind adopted mapping row", (tx, monitor) -> { //$NON-NLS-1$
            MdObject target = resolve(root(tx), row.ref().fqn());
            if (target == null || !ExtensionServices.isAdopted(target))
            {
                throw new IllegalStateException("Mapping target disappeared; preview again."); //$NON-NLS-1$
            }
            if (AdoptedMappingPlan.RELINK.equals(operation))
            {
                target.setExtendedConfigurationObject(row.baseUuid());
            }
            access.setPropertyState(target, target.eClass().getEStructuralFeature(PROPERTY),
                MdPropertyState.get(row.to()));
            return null;
        });
    }

    public void export(AdoptedMappingPlan plan)
    {
        if (!BmTransactions.forceExportToDisk(project, plan.fileOwners()))
        {
            throw new IllegalStateException("EDT did not accept every mapping export; inspect the " //$NON-NLS-1$
                + "project files."); //$NON-NLS-1$
        }
    }

    @Override
    public void close()
    {
        restart.close();
    }

    private static Configuration root(IBmTransaction tx)
    {
        if (tx.getTopObjectByFqn(ROOT) instanceof Configuration configuration)
        {
            return configuration;
        }
        throw new IllegalStateException("EDT configuration model is unavailable; retry once EDT " //$NON-NLS-1$
            + "has started."); //$NON-NLS-1$
    }

    private record BaseIndex(boolean available, UUID uuid, Map<String, UUID> uuids)
    {
    }

    record Snapshot(UUID uuid, boolean keepMapping, List<Ref> refs)
    {
    }

    /** Address resolution is shared with metadata writers, including both dialects and yo fallback. */
    static MdObject resolve(Configuration root, String fqn)
    {
        MetadataScope scope = MetadataScope.ofConfiguration(root);
        ConfigurationRoot.Resolution configuration = ConfigurationRoot.resolve(scope, fqn);
        if (configuration == null)
        {
            return MetadataNodeResolver.resolveUniqueAddress(scope, fqn, true);
        }
        return configuration.node == null ? null : configuration.node.object;
    }

    static Snapshot snapshot(Configuration root, List<String> selectors, IMdPropertyTypeProvider types,
        Version version, Function<MdObject, String> fileOwner)
    {
        Set<MdObject> selected = Collections.newSetFromMap(new IdentityHashMap<>());
        List<String> invalid = new ArrayList<>();
        for (String input : selectors)
        {
            MdObject found = resolve(root, input);
            if (found == null)
            {
                invalid.add("'" + input + "' is not an addressable metadata object"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            else if (!ExtensionServices.isAdopted(found) || found.getExtension() == null)
            {
                invalid.add("'" + input //$NON-NLS-1$
                    + "' is not an adopted object with an extension block"); //$NON-NLS-1$
            }
            else
            {
                selected.add(found);
            }
        }
        if (!invalid.isEmpty())
        {
            throw new IllegalArgumentException(String.join("; ", invalid) //$NON-NLS-1$
                + ". Use get_metadata_objects/get_metadata_details to select adopted objectFqns."); //$NON-NLS-1$
        }
        Map<String, Ref> refs = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        Set<MdObject> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        if (selectors.isEmpty() || selected.contains(root))
        {
            walk(root, refs, seen, types, version, fileOwner);
        }
        else
        {
            selected.forEach(object -> walk(object, refs, seen, types, version, fileOwner));
        }
        return new Snapshot(root.getUuid(), root.isKeepMappingToExtendedConfigurationObjectsByIDs(),
            List.copyOf(refs.values()));
    }

    /** The address an adopted object is mapped under: the root, a subsystem's whole chain, or its metadata address. */
    private static String adoptedAddress(MdObject object)
    {
        if (object instanceof Configuration)
        {
            return ROOT;
        }
        if (object instanceof Subsystem subsystem)
        {
            return SubsystemUtils.confirmedChainFqn(subsystem);
        }
        return MetadataNodeResolver.addressOf(object);
    }

    private static void walk(MdObject object, Map<String, Ref> refs, Set<MdObject> seen,
        IMdPropertyTypeProvider types, Version version, Function<MdObject, String> fileOwner)
    {
        if (!seen.add(object))
        {
            return;
        }
        if (ExtensionServices.isAdopted(object))
        {
            addRef(object, refs, types, version, fileOwner);
        }
        if (object instanceof Configuration root)
        {
            walkConfiguration(root, refs, seen, types, version, fileOwner);
        }
        else
        {
            walkReferences(object, refs, seen, types, version, fileOwner);
        }
    }

    /** Records the mapping of one adopted object under its address. */
    private static void addRef(MdObject object, Map<String, Ref> refs, IMdPropertyTypeProvider types,
        Version version, Function<MdObject, String> fileOwner)
    {
        String fqn = adoptedAddress(object);
        if (fqn == null)
        {
            throw new IllegalStateException("An adopted object has no metadata address; inspect it " //$NON-NLS-1$
                + "in EDT."); //$NON-NLS-1$
        }
        EStructuralFeature feature = object.eClass().getEStructuralFeature(PROPERTY);
        EStructuralFeature state = AdoptedStateFeatures.stateFeatures(object).get(PROPERTY);
        Object value = state == null ? MdPropertyState.NONE : object.getExtension().eGet(state);
        MdPropertyState current = value instanceof MdPropertyState held ? held : MdPropertyState.NONE;
        Collection<com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyType> offered =
            types.getPropertyTypes(object, feature, version);
        boolean checkedOffered = offered != null
            && AdoptedStateFeatures.offered(offered).contains(MdPropertyState.CHECKED);
        Ref previous = refs.putIfAbsent(fqn, new Ref(fqn, fileOwner.apply(object), current.getLiteral(),
            object.getExtendedConfigurationObject(), state != null, checkedOffered));
        if (previous != null)
        {
            throw new IllegalStateException("Duplicate adopted FQN '" + fqn //$NON-NLS-1$
                + "'; resolve duplicate programmatic Names in EDT, then preview again."); //$NON-NLS-1$
        }
    }

    /** Walks the top objects of every metadata type of the configuration. */
    private static void walkConfiguration(Configuration root, Map<String, Ref> refs, Set<MdObject> seen,
        IMdPropertyTypeProvider types, Version version, Function<MdObject, String> fileOwner)
    {
        for (String type : MetadataTypeUtils.getAllEnglishSingularNames())
        {
            List<? extends MdObject> objects = MetadataTypeUtils.getObjects(root, type);
            if (objects != null)
            {
                objects.forEach(child -> walk(child, refs, seen, types, version, fileOwner));
            }
        }
    }

    /** Walks the metadata objects an object contains, nests as subsystems or references as top collections. */
    private static void walkReferences(MdObject object, Map<String, Ref> refs, Set<MdObject> seen,
        IMdPropertyTypeProvider types, Version version, Function<MdObject, String> fileOwner)
    {
        for (EReference feature : object.eClass().getEAllReferences())
        {
            boolean nestedSubsystem = object instanceof Subsystem
                && "subsystems".equals(feature.getName()); //$NON-NLS-1$
            boolean childCollection = feature.isContainment() || nestedSubsystem
                || ReferencedTopObjects.isReferencedTopCollection(feature);
            if (!feature.isTransient() && childCollection
                && MdClassPackage.Literals.MD_OBJECT.isSuperTypeOf(feature.getEReferenceType()))
            {
                Object children = object.eGet(feature);
                if (children instanceof Collection<?> collection)
                {
                    collection.forEach(child -> walk((MdObject)child, refs, seen, types, version, fileOwner));
                }
                else if (children instanceof MdObject child)
                {
                    walk(child, refs, seen, types, version, fileOwner);
                }
            }
        }
    }
}
