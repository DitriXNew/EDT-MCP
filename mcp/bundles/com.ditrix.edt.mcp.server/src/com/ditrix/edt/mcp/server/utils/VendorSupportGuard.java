/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.core.model.EditingMode;
import com._1c.g5.v8.dt.core.model.IModelEditingSupport;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.refactoring.core.DeletionForbiddenProblem;
import com._1c.g5.v8.dt.refactoring.core.EditingForbiddenProblem;
import com._1c.g5.v8.dt.refactoring.core.IRefactoringProblem;
import com._1c.g5.wiring.ServiceAccess;
import com.e1c.g5.v8.dt.distribution.model.DistributionSupport;

/**
 * Refuses a write into an object that vendor support does not allow to change.
 *
 * <p>EDT enforces support only in its UI (read-only editors, hidden actions) and in refactorings
 * (as bypassable problems); a BM write below that succeeds silently. The verdict is EDT's own
 * {@link IModelEditingSupport}, asked in {@link EditingMode#DIRECT} about the nearest existing
 * object the operation changes. It FAILS CLOSED: no service, or a service that throws, refuses.</p>
 *
 * <p>An external-objects project is never asked: it has no support settings, and the
 * configuration its context carries is the linked BASE one. An extension project is asked about
 * its own objects, which the platform always reports editable.</p>
 */
public final class VendorSupportGuard
{
    /** What an FQN-addressed write does to its target. */
    public enum Intent
    {
        /** Not guarded. */
        NONE,
        /** Adds a node: the nearest existing ancestor (or the configuration) changes. */
        CREATE,
        /** Changes the addressed node (or its nearest existing ancestor). */
        MODIFY,
        /**
         * Renames the addressed node: judged like {@link #MODIFY}, except that a configuration ROOT
         * address is not judged at all - a rename cannot address the root (its resolver answers "not
         * found" for it), so the root's lock is never the reason it fails (issue #741).
         */
        RENAME,
        /** Removes the addressed node. */
        DELETE
    }

    /** The configuration pseudo-address used by command-interface and module paths. */
    private static final String CONFIGURATION = ConfigurationRoot.FQN;

    /** The folder of an object's commands, below the object's own folder. */
    private static final String COMMANDS = "Commands"; //$NON-NLS-1$

    /**
     * An address is resolved ({@link MetadataNodeResolver#resolveAddress}) WITH the yo fallback that
     * modify/delete use, so a yo-spelled address of an existing object is judged, not skipped.
     */
    private static final boolean YO_FALLBACK = true;

    /** The shared remedy of every lock refusal. */
    private static final String REMEDY = " Nothing was changed. Make the change in a configuration " //$NON-NLS-1$
        + "extension instead (adopt the object with adopt_metadata_object and edit the adopted " //$NON-NLS-1$
        + "copy, or create new objects in the extension project), or ask the user to allow " //$NON-NLS-1$
        + "changes in EDT's support settings (Configuration > Support > Support settings); this " //$NON-NLS-1$
        + "server does not change support settings."; //$NON-NLS-1$

    /**
     * The remedy of a refusal to change the configuration ROOT itself (issue #741). An extension is no way
     * out there: its root is its own, so what is set on it describes the extension, never the root of the
     * configuration it extends.
     */
    private static final String ROOT_REMEDY = " Nothing was changed. The root of a configuration on " //$NON-NLS-1$
        + "vendor support changes only once the user allows changes to it in EDT's support settings " //$NON-NLS-1$
        + "(Configuration > Support > Support settings); this server does not change support settings. " //$NON-NLS-1$
        + "A configuration extension does not help here: its root is its own, so what is set on it " //$NON-NLS-1$
        + "describes the extension, not this configuration."; //$NON-NLS-1$

    /** Test seam: replaces the platform service lookup when set. */
    private static final AtomicReference<Supplier<IModelEditingSupport>> SERVICE = new AtomicReference<>();

    private VendorSupportGuard()
    {
        // Utility class
    }

    /**
     * Test seam: answers {@link #service()} from {@code supplier}; {@code null} restores the platform
     * service.
     *
     * @param supplier the replacement, or {@code null}
     */
    public static void setServiceForTests(Supplier<IModelEditingSupport> supplier)
    {
        SERVICE.set(supplier);
    }

    /** @return EDT's editing-support service, or {@code null} when it is not available */
    static IModelEditingSupport service()
    {
        Supplier<IModelEditingSupport> override = SERVICE.get();
        if (override != null)
        {
            return override.get();
        }
        try
        {
            return ServiceAccess.get(IModelEditingSupport.class);
        }
        catch (RuntimeException e) // NOSONAR a missing service is a verdict (refuse), not a crash
        {
            return null;
        }
    }

    /**
     * The refusal for an FQN-addressed write, with the verb its intent implies.
     *
     * @param scope the project's resolution root
     * @param normFqn the normalized FQN the call addresses
     * @param intent what the call does to it
     * @return the refusal message, or {@code null} when the write may proceed
     */
    public static String refusalForFqn(MetadataScope scope, String normFqn, Intent intent)
    {
        String verb;
        if (intent == Intent.CREATE)
        {
            verb = "created"; //$NON-NLS-1$
        }
        else if (intent == Intent.DELETE)
        {
            verb = "deleted"; //$NON-NLS-1$
        }
        else if (intent == Intent.RENAME)
        {
            verb = "renamed"; //$NON-NLS-1$
        }
        else
        {
            verb = "changed"; //$NON-NLS-1$
        }
        return refusalForFqn(scope, normFqn, intent, verb);
    }

    /**
     * The refusal for an FQN-addressed write: resolves the nearest existing object the operation
     * changes (inside a read of the project's model) and asks EDT whether it may change.
     *
     * @param scope the project's resolution root
     * @param normFqn the normalized FQN the call addresses
     * @param intent what the call does to it
     * @param verb the past participle naming the operation, e.g. {@code "renamed"}
     * @return the refusal message, or {@code null} when the write may proceed
     */
    public static String refusalForFqn(MetadataScope scope, String normFqn, Intent intent, String verb)
    {
        if (intent == null || intent == Intent.NONE || scope == null || scope.isExternalObjects()
            || normFqn == null || normFqn.isEmpty())
        {
            return null;
        }
        return inModelRead(scope.project(), normFqn, verb, () -> {
            Target target = resolveTarget(scope, normFqn, intent);
            if (target == null)
            {
                return null;
            }
            return check(target.object, intent == Intent.DELETE && target.exact, target.label,
                scope.configuration(), normFqn, verb, target.remedy);
        });
    }

    /**
     * The refusal for a change to an object the caller already resolved - inside its own read or
     * write transaction when it has one.
     *
     * @param object the object the operation changes
     * @param scope the project's resolution root (an external-objects scope is never asked)
     * @param label how to name {@code object} in the refusal
     * @param callerAddress the address the caller used
     * @param verb the past participle naming the operation
     * @return the refusal message, or {@code null} when the write may proceed
     */
    public static String refusalFor(EObject object, MetadataScope scope, String label, String callerAddress,
        String verb)
    {
        if (object == null || scope == null || scope.isExternalObjects())
        {
            return null;
        }
        return check(object, false, label, scope.configuration(), callerAddress, verb, REMEDY);
    }

    /**
     * The refusal for an operation that may edit OR delete {@code object} and does not say which
     * (a quick-fix variant): both of EDT's verdicts must allow it.
     *
     * @param object the object the operation acts on
     * @param scope the project's resolution root (an external-objects scope is never asked)
     * @param label how to name {@code object} in the refusal
     * @param callerAddress the address the caller used
     * @param verb the past participle naming the operation
     * @return the refusal message, or {@code null} when the operation may proceed
     */
    public static String refusalForEditOrDelete(EObject object, MetadataScope scope, String label,
        String callerAddress, String verb)
    {
        if (object == null || scope == null || scope.isExternalObjects())
        {
            return null;
        }
        String refusal = check(object, false, label, scope.configuration(), callerAddress, verb, REMEDY);
        return refusal != null ? refusal
            : check(object, true, label, scope.configuration(), callerAddress, verb, REMEDY);
    }

    /**
     * The refusal for writing a BSL module: the module itself (what EDT's BSL editor asks) and the
     * object that owns it, resolved from the path, so the verdict does not depend on the parsed
     * module's owner link resolving.
     *
     * @param project the project holding the module
     * @param scope the project's resolution root (an external-objects scope is never asked)
     * @param projectRelativePath the module's project-relative path, e.g. {@code src/CommonModules/X/Module.bsl}
     * @param module the loaded module, or {@code null} for a module file that does not exist yet
     * @return the refusal message, or {@code null} when the write may proceed
     */
    public static String refusalForModule(IProject project, MetadataScope scope, String projectRelativePath,
        EObject module)
    {
        return refusalForModule(project, scope, projectRelativePath, projectRelativePath, module);
    }

    private static String refusalForModule(IProject project, MetadataScope scope, String projectRelativePath,
        String callerAddress, EObject module)
    {
        if (scope == null || scope.isExternalObjects())
        {
            return null;
        }
        String verb = "written"; //$NON-NLS-1$
        return inModelRead(project, callerAddress, verb, () -> {
            Configuration configuration = scope.configuration();
            String ownerFqn = moduleOwnerFqn(projectRelativePath);
            EObject owner;
            if (ownerFqn == null)
            {
                owner = null;
            }
            else if (CONFIGURATION.equals(ownerFqn))
            {
                owner = configuration;
            }
            else
            {
                owner = MetadataNodeResolver.resolveAddress(scope, ownerFqn, YO_FALLBACK);
            }
            String label = ownerFqn;
            if (owner == null || owner == configuration)
            {
                // An owner the path does not name: the configuration is the object it belongs to.
                owner = configuration;
                label = configurationLabel(configuration);
            }
            String refusal = owner == null ? null
                : check(owner, false, label, configuration, callerAddress, verb, REMEDY);
            if (refusal != null || module == null)
            {
                return refusal;
            }
            return check(module, false, "the module", configuration, callerAddress, verb, REMEDY); //$NON-NLS-1$
        });
    }

    /**
     * The refusal for writing a module file: {@link #refusalForModule} with the module loaded when
     * the file exists.
     *
     * @param project the project that owns {@code file}
     * @param scope that project's resolution root (an external-objects scope is never asked)
     * @param file the module file
     * @return the refusal message, or {@code null} when the write may proceed
     * @throws RuntimeException the load failure of a module EDT is re-indexing: its own lock was not
     *             checked, so the caller retries through {@link ReadToolExecution} or refuses
     */
    public static String refusalForModuleFile(IProject project, MetadataScope scope, IFile file)
    {
        return refusalForModuleFile(project, scope, file, false);
    }

    /** Checks an owned module resolved inside a supported source root, not necessarily src/. */
    public static String refusalForSourceRelativeModuleFile(IProject project, MetadataScope scope, IFile file)
    {
        return refusalForModuleFile(project, scope, file, true);
    }

    /**
     * A batch must check both the owner and the existing module every time it validates its plan.
     * Only a genuinely new file can rely on the owner alone. Call inside the read that loaded the module.
     */
    public static String refusalForBatchModuleFile(MetadataScope scope, IFile file, Module module)
    {
        String label = ModuleAddressAnswer.ofFile(file).label();
        if (scope == null || scope.isExternalObjects() || scope.configuration() == null
            || scope.configuration().eIsProxy())
        {
            return uncheckedRefusal(label, "written", "the owning configuration is unavailable"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (file.exists() && (module == null || module.eIsProxy()))
        {
            return uncheckedRefusal(label, "written", "EDT could not load the existing module"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return refusalForModule(file.getProject(), scope, BslModuleFiles.sourceRelativePath(file), label, module);
    }

    private static String refusalForModuleFile(IProject project, MetadataScope scope, IFile file,
        boolean sourceRelative)
    {
        if (scope == null || scope.isExternalObjects())
        {
            return null;
        }
        EObject module = file.exists() ? BslModuleModels.loadModuleOrThrowOnRestart(file) : null;
        String path = sourceRelative ? BslModuleFiles.sourceRelativePath(file) : file.getProjectRelativePath().toString();
        // The message names the module by its address, never by its file.
        return refusalForModule(project, scope, path, ModuleAddressAnswer.ofFile(file).label(), module);
    }

    /**
     * The refusal for a write whose target could not be judged at all (fail closed).
     *
     * @param callerAddress the address the call named
     * @param verb the past participle naming the operation
     * @param cause why the check could not be made
     * @return the refusal message
     */
    public static String uncheckedRefusal(String callerAddress, String verb, String cause)
    {
        return checkFailed(callerAddress, verb, cause);
    }

    /**
     * The refusal for a write whose CASCADE would change objects vendor support locks: the caller
     * lists them before changing anything.
     *
     * @param callerAddress the address the call named
     * @param verb the past participle naming the operation
     * @param cascade what the cascade would do to them, e.g. "its namespace change would rewrite XDTO packages"
     * @param lockedNames the locked objects the cascade would change (at least one)
     * @return the refusal message
     */
    public static String cascadeRefusal(String callerAddress, String verb, String cascade, List<String> lockedNames)
    {
        return "'" + callerAddress + "' cannot be " + verb + ": " + cascade + " " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            + String.join(", ", lockedNames) //$NON-NLS-1$
            + ", which vendor support does not allow changing (or that could not be checked)." + REMEDY; //$NON-NLS-1$
    }

    /**
     * Whether EDT allows editing {@code object}; {@code false} also when that cannot be established.
     *
     * @param object the object to ask about
     * @return {@code true} only on the platform's explicit yes
     */
    public static boolean allowsEdit(EObject object)
    {
        IModelEditingSupport support = service();
        if (support == null || object == null)
        {
            return false;
        }
        try
        {
            return support.canEdit(object, EditingMode.DIRECT);
        }
        catch (RuntimeException e) // NOSONAR fail closed: an unanswerable question is a "no"
        {
            return false;
        }
    }

    /**
     * The first object of {@code configuration} that EDT does not allow to edit, for a write that
     * touches every object. EDT locks per object, so an editable root proves nothing; a
     * configuration that is not on support is not walked. Runs inside a read of the project's model
     * when there is one; a walk that fails is answered as locked (fail closed).
     *
     * @param project the project holding the configuration, or {@code null} for a bare configuration
     * @param configuration the configuration to walk
     * @return the address of the locked (or unanswerable) object, or {@code null} when none is locked
     */
    public static String firstLockedObject(IProject project, Configuration configuration)
    {
        if (configuration == null)
        {
            return null;
        }
        try
        {
            IBmModel model = modelOf(project);
            return model == null ? firstLockedIn(configuration)
                : BmTransactions.read(model, "VendorSupportWalk", (tx, monitor) -> firstLockedIn(configuration)); //$NON-NLS-1$
        }
        catch (RuntimeException e)
        {
            Log.log(new Status(IStatus.WARNING, Log.pluginId(),
                "Vendor-support walk failed for " + configuration.getName(), e)); //$NON-NLS-1$
            return "one of its objects (the support check failed: " + PlatformFailures.describe(e) + ")"; //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Whether EDT keeps support settings for {@code configuration}: only a native root carries
     * them, and only one with a parent configuration is on support (EDT's own "on support" test).
     *
     * @param configuration the configuration
     * @return {@code true} when its objects may carry per-object locks
     */
    static boolean isOnSupport(Configuration configuration)
    {
        if (configuration == null || configuration.getObjectBelonging() != ObjectBelonging.NATIVE)
        {
            return false;
        }
        DistributionSupport settings = configuration.getDistributionSettings();
        return settings != null && !settings.eIsProxy() && !settings.getParentConfigurationInfos().isEmpty();
    }

    private static String firstLockedIn(Configuration configuration)
    {
        if (!isOnSupport(configuration))
        {
            return null;
        }
        Set<EObject> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        String locked = firstLockedBelow(configuration, seen);
        if (locked != null)
        {
            return locked;
        }
        for (EReference reference : configuration.eClass().getEAllReferences())
        {
            // Top objects are non-containment collections of the root; derived/transient ones are skipped unread.
            if (reference.isContainment() || !reference.isMany() || reference.isDerived() || reference.isTransient()
                || !MdClassPackage.Literals.MD_OBJECT.isSuperTypeOf(reference.getEReferenceType()))
            {
                continue;
            }
            locked = firstLockedAmongTops((List<?>)configuration.eGet(reference), seen);
            if (locked != null)
            {
                return locked;
            }
        }
        return null;
    }

    /** The first locked object among one top-object collection of the root and their descendants. */
    private static String firstLockedAmongTops(List<?> elements, Set<EObject> seen)
    {
        for (Object element : elements)
        {
            if (!(element instanceof MdObject) || ((MdObject)element).eIsProxy() || !seen.add((MdObject)element))
            {
                continue;
            }
            MdObject top = (MdObject)element;
            String locked = !allowsEdit(top) ? objectAddress(top) : firstLockedBelow(top, seen);
            if (locked != null)
            {
                return locked;
            }
        }
        return null;
    }

    /** The first locked MdObject among {@code owner}'s persisted descendants. */
    private static String firstLockedBelow(EObject owner, Set<EObject> seen)
    {
        for (EObject child : PersistedContents.descendants(owner))
        {
            if (child instanceof MdObject && seen.add(child) && !allowsEdit(child))
            {
                return objectAddress((MdObject)child);
            }
        }
        return null;
    }

    /** The FQN-style address of a walked object: its type and name, then {@code Kind.Name} per level. */
    private static String objectAddress(MdObject object)
    {
        return MetadataNodeResolver.addressOf(object);
    }

    /**
     * Whether EDT's editing support confirms that {@code object} is locked - the test that tells a
     * support-derived refactoring prohibition from any other. Unanswerable counts as locked.
     *
     * @param object the object a refactoring problem names (may be {@code null})
     * @param deletion whether the problem forbids a deletion rather than an edit
     * @return {@code true} when the object may not be edited (or, for a deletion, deleted)
     */
    public static boolean confirmsLock(EObject object, boolean deletion)
    {
        IModelEditingSupport support = service();
        if (support == null || object == null)
        {
            return true;
        }
        try
        {
            return !support.canEdit(object, EditingMode.DIRECT)
                || deletion && !support.canDelete(object, EditingMode.DIRECT);
        }
        catch (RuntimeException e) // NOSONAR fail closed
        {
            return true;
        }
    }

    /**
     * Whether a refactoring problem is a vendor-support lock. EDT raises
     * {@link EditingForbiddenProblem} / {@link DeletionForbiddenProblem} from its editing-support
     * check - and still performs the edit - and once from a file-read failure; asking that check
     * again about the problem's object tells the two apart.
     *
     * @param problem the refactoring problem
     * @return {@code true} for a support lock (including one the check cannot answer)
     */
    public static boolean isSupportLockProblem(IRefactoringProblem problem)
    {
        boolean deletion = problem instanceof DeletionForbiddenProblem;
        if (!deletion && !(problem instanceof EditingForbiddenProblem))
        {
            return false;
        }
        EObject object;
        try
        {
            object = problem.getObject();
        }
        catch (RuntimeException e) // NOSONAR an unreadable object cannot prove the lock away
        {
            object = null;
        }
        return confirmsLock(object, deletion);
    }

    /**
     * The {@code get_metadata_details} line for a locked object; empty when it is editable and
     * deletable, or when that cannot be established (a read tool must not fail on it).
     *
     * @param object the rendered object
     * @param scope the project's resolution root
     * @return the markdown line with its trailing newline, or {@code ""}
     */
    public static String detailsLine(MdObject object, MetadataScope scope)
    {
        IModelEditingSupport support = service();
        if (object == null || scope == null || scope.isExternalObjects() || support == null)
        {
            return ""; //$NON-NLS-1$
        }
        boolean editable;
        boolean deletable;
        boolean configurationLocked = false;
        try
        {
            editable = support.canEdit(object, EditingMode.DIRECT);
            deletable = support.canDelete(object, EditingMode.DIRECT);
            Configuration configuration = scope.configuration();
            if ((!editable || !deletable) && configuration != null && configuration != object)
            {
                configurationLocked = !support.canEdit(configuration, EditingMode.DIRECT);
            }
        }
        catch (RuntimeException e) // NOSONAR a read tool degrades to saying nothing
        {
            return ""; //$NON-NLS-1$
        }
        if (editable && deletable)
        {
            return ""; //$NON-NLS-1$
        }
        return "**Vendor support:** " + (editable ? "editable" : "not editable") + ", " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            + (deletable ? "deletable" : "not deletable") //$NON-NLS-1$ //$NON-NLS-2$
            + (configurationLocked ? " (the configuration itself is locked)" : "") + "\n"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * The FQN of the metadata object that owns a module, read off its project-relative path:
     * {@code Configuration} for a configuration module, {@code Type.Name}, {@code Type.Name.Form.F}
     * or {@code Type.Name.Command.C}. Pure. The guard's own, lenient reading of
     * {@link #moduleOwnerFqn(String, boolean)}.
     *
     * @param projectRelativePath the module path, with or without the leading {@code src/}
     * @return the owner FQN, or {@code null} when the path names no known metadata directory
     */
    public static String moduleOwnerFqn(String projectRelativePath)
    {
        return moduleOwnerFqn(projectRelativePath, false);
    }

    /**
     * The FQN of the metadata object that owns a module, read off its project-relative path - ONE
     * reading of a module path for every caller, with how far it reaches as the parameter. Pure.
     * <p>
     * Lenient ({@code strict = false}, the guard's): any path below {@code Configuration/} belongs to
     * the configuration; any other path below a metadata directory belongs to the form or command
     * whose folder it is in ({@code Type.Name.Form.F}, {@code Type.Name.Command.C}), or else to its
     * top object {@code Type.Name} - the object whose editability a write there depends on.
     * <p>
     * Strict ({@code strict = true}): only a module file its owner holds ITSELF, in one of three
     * shapes - {@code Configuration/<Stem>.bsl}, {@code <Dir>/<Name>/<Stem>.bsl} and
     * {@code <Dir>/<Name>/Commands/<Command>/CommandModule.bsl}, with no empty segment. Any other path
     * names a NESTED object - a form, a recalculation, an external data source's table - whose module
     * the lenient reading hands to an object above it (a recalculation's {@code RecordSetModule.bsl}
     * to its register), and answers {@code null}.
     *
     * @param projectRelativePath the module path, with or without the leading {@code src/}, with
     *     {@code /} or {@code \} as separators
     * @param strict whether to read only the three shapes of a module its owner holds itself
     * @return the owner FQN, or {@code null} when the path names no known metadata directory or,
     *     strictly read, is none of the three shapes
     */
    public static String moduleOwnerFqn(String projectRelativePath, boolean strict)
    {
        if (projectRelativePath == null)
        {
            return null;
        }
        // The strict reading keeps a trailing empty segment: a path ending in a separator names no file.
        String[] parts = projectRelativePath.replace('\\', '/').split("/", strict ? -1 : 0); //$NON-NLS-1$
        int start = parts.length > 0 && BslModuleUtils.SOURCE_FOLDER.equals(parts[0]) ? 1 : 0;
        String[] rest = Arrays.copyOfRange(parts, start, parts.length);
        if (strict && !isModuleItsOwnerHolds(rest))
        {
            return null;
        }
        return configurationOwner(rest);
    }

    private static String configurationOwner(String[] rest)
    {
        if (rest.length >= 2 && CONFIGURATION.equals(rest[0]))
        {
            return CONFIGURATION;
        }
        if (rest.length < 3)
        {
            return null;
        }
        String type = MetadataTypeUtils.getTypeByDirectoryName(rest[0]);
        if (type == null)
        {
            return null;
        }
        String fqn = type + '.' + rest[1];
        if (rest.length >= 5 && "Forms".equals(rest[2])) //$NON-NLS-1$
        {
            return fqn + ".Form." + rest[3]; //$NON-NLS-1$
        }
        if (rest.length >= 5 && COMMANDS.equals(rest[2]))
        {
            return fqn + ".Command." + rest[3]; //$NON-NLS-1$
        }
        return fqn;
    }

    /**
     * Whether the segments below {@code src/} are one of the three shapes of a module file its owner
     * holds itself - the strict reading of {@link #moduleOwnerFqn(String, boolean)}: no empty segment,
     * a {@code <Stem>.bsl} file name, and {@code Configuration/<file>}, {@code <Dir>/<Name>/<file>} or
     * {@code <Dir>/<Name>/Commands/<Command>/CommandModule.bsl}.
     */
    private static boolean isModuleItsOwnerHolds(String[] rest)
    {
        for (String part : rest)
        {
            if (part.isEmpty())
            {
                return false;
            }
        }
        String file = rest.length == 0 ? "" : rest[rest.length - 1]; //$NON-NLS-1$
        if (!file.endsWith(BslModuleAddress.BSL_EXTENSION) || file.length() == BslModuleAddress.BSL_EXTENSION.length())
        {
            return false;
        }
        boolean root = CONFIGURATION.equals(rest[0]);
        switch (rest.length)
        {
        case 2:
            return root;
        case 3:
            return !root;
        case 5:
            return !root && COMMANDS.equals(rest[2]) && BslModuleAddress.Kind.COMMAND_MODULE.fileName().equals(file);
        default:
            return false;
        }
    }

    /** The object a write is judged on and the address that named it. */
    static final class Target
    {
        final EObject object;
        final String label;
        final boolean exact;
        /** The way out a refusal names: the shared one, or the configuration root's own. */
        final String remedy;

        Target(EObject object, String label, boolean exact)
        {
            this(object, label, exact, REMEDY);
        }

        Target(EObject object, String label, boolean exact, String remedy)
        {
            this.object = object;
            this.label = label;
            this.exact = exact;
            this.remedy = remedy;
        }
    }

    /**
     * The nearest existing object an FQN-addressed write changes. A CREATE starts from the
     * parent (the node itself does not exist yet) and falls back to the configuration for a
     * top-level {@code Type.Name}; a MODIFY / RENAME / DELETE starts from the node itself. A MODIFY of
     * the configuration root ({@link ConfigurationRoot}) changes the configuration itself - judged only
     * when the address names THIS project's root, so {@code Configuration.OtherName} is not answered
     * about a configuration the caller never named (the write path refuses that address on its own). A
     * RENAME of a root address is not judged: the rename cannot address the root at all.
     * Package-visible for tests.
     *
     * @param scope the resolution root
     * @param normFqn the normalized FQN
     * @param intent the operation
     * @return the target, or {@code null} when nothing the call could change resolves
     */
    static Target resolveTarget(MetadataScope scope, String normFqn, Intent intent)
    {
        CommandInterfaceAddress commandInterface = CommandInterfaceAddress.parse(normFqn);
        if (commandInterface != null)
        {
            String owner = commandInterface.ownerFqn();
            EObject object = CONFIGURATION.equals(owner) ? scope.configuration()
                : MetadataNodeResolver.resolveAddress(scope, owner, YO_FALLBACK);
            if (object == null)
            {
                return null;
            }
            return new Target(object, CONFIGURATION.equals(owner) ? configurationLabel(scope.configuration()) : owner,
                false);
        }
        if (intent == Intent.MODIFY && ConfigurationRoot.isAddress(normFqn))
        {
            // An external-objects scope resolves to no node: its configuration is the LINKED base.
            ConfigurationRoot.Resolution root = ConfigurationRoot.resolve(scope, normFqn);
            return root == null || root.node == null ? null
                : new Target(root.node.object, configurationLabel(scope.configuration()), true, ROOT_REMEDY);
        }
        String[] parts = Objects.requireNonNull(normFqn).split("\\."); //$NON-NLS-1$
        return findExistingAncestor(scope, intent, parts);
    }

    private static Target findExistingAncestor(MetadataScope scope, Intent intent, String[] parts)
    {
        int longest = intent == Intent.CREATE ? parts.length - 1 : parts.length;
        for (int length = longest; length >= 2; length--)
        {
            String prefix = String.join(".", Arrays.copyOf(parts, length)); //$NON-NLS-1$
            MdObject found = MetadataNodeResolver.resolveAddress(scope, prefix, YO_FALLBACK);
            if (found != null)
            {
                return new Target(found, prefix, length == parts.length);
            }
        }
        if (intent == Intent.CREATE && parts.length == 2 && scope.configuration() != null)
        {
            return new Target(scope.configuration(), configurationLabel(scope.configuration()), false);
        }
        return null;
    }

    /** Asks EDT about one object and words the refusal, ending it with {@code remedy}. */
    private static String check(EObject object, boolean delete, String label, Configuration configuration,
        String callerAddress, String verb, String remedy)
    {
        IModelEditingSupport support = service();
        if (support == null)
        {
            return "Cannot check whether '" + callerAddress + "' may be " + verb //$NON-NLS-1$ //$NON-NLS-2$
                + ": EDT's editing-support service (IModelEditingSupport) is not available, and a " //$NON-NLS-1$
                + "write that cannot be checked against vendor support is refused. Nothing was " //$NON-NLS-1$
                + "changed. Retry once list_projects reports the project ready."; //$NON-NLS-1$
        }
        boolean allowed;
        try
        {
            allowed = delete ? support.canDelete(object, EditingMode.DIRECT)
                : support.canEdit(object, EditingMode.DIRECT);
        }
        catch (RuntimeException e)
        {
            Log.log(new Status(IStatus.WARNING, Log.pluginId(),
                "Vendor-support check failed for " + callerAddress, e)); //$NON-NLS-1$
            return checkFailed(callerAddress, verb, PlatformFailures.describe(e));
        }
        if (allowed)
        {
            return null;
        }
        String subject = label == null || label.equals(callerAddress) ? "it" : label; //$NON-NLS-1$
        String reason = delete
            ? "vendor support does not allow deleting " + subject //$NON-NLS-1$
                + " (it, one of its members, or the object that contains it is locked by its support rule)" //$NON-NLS-1$
            : subject + " is under vendor support and its support rule does not allow changes"; //$NON-NLS-1$
        return "'" + callerAddress + "' cannot be " + verb + ": " + reason + "." //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            + configurationClause(support, object, configuration) + remedy;
    }

    /** The "configuration itself is locked" sentence, computed only for a refusal. */
    private static String configurationClause(IModelEditingSupport support, EObject object,
        Configuration configuration)
    {
        if (configuration == null || configuration == object)
        {
            return ""; //$NON-NLS-1$
        }
        try
        {
            return support.canEdit(configuration, EditingMode.DIRECT) ? "" //$NON-NLS-1$
                : " The configuration '" + configuration.getName() + "' itself is locked as well."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        catch (RuntimeException e) // NOSONAR the clause is decoration; the refusal stands without it
        {
            return ""; //$NON-NLS-1$
        }
    }

    private static String configurationLabel(Configuration configuration)
    {
        return "the configuration '" + (configuration == null ? "?" : configuration.getName()) + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private static String checkFailed(String callerAddress, String verb, String cause)
    {
        return "Cannot check whether '" + callerAddress + "' may be " + verb //$NON-NLS-1$ //$NON-NLS-2$
            + ": EDT's vendor-support check failed (" + cause + "), and a write that cannot be " //$NON-NLS-1$ //$NON-NLS-2$
            + "checked is refused. Nothing was changed. Retry once list_projects reports the " //$NON-NLS-1$
            + "project ready; if it keeps failing, check the EDT log."; //$NON-NLS-1$
    }

    /**
     * Runs {@code work} inside a read of the project's model when there is one (the platform check
     * joins that transaction); a bare scope without a project runs it directly.
     */
    private static String inModelRead(IProject project, String callerAddress, String verb, Supplier<String> work)
    {
        IBmModel model = modelOf(project);
        if (model == null)
        {
            return work.get();
        }
        try
        {
            return BmTransactions.read(model, "VendorSupportCheck", (tx, monitor) -> work.get()); //$NON-NLS-1$
        }
        catch (RuntimeException e)
        {
            Log.log(new Status(IStatus.WARNING, Log.pluginId(),
                "Vendor-support check failed for " + callerAddress, e)); //$NON-NLS-1$
            return checkFailed(callerAddress, verb, PlatformFailures.describe(e));
        }
    }

    private static IBmModel modelOf(IProject project)
    {
        EdtAccess.Projects activator = project == null ? null : EdtAccess.projects();
        IBmModelManager manager = activator == null ? null : activator.getBmModelManager();
        if (manager == null)
        {
            return null;
        }
        try
        {
            return BmModelResolver.resolve(project, manager).getModel();
        }
        catch (RuntimeException e) // NOSONAR no model: the platform check opens its own read
        {
            return null;
        }
    }
}
