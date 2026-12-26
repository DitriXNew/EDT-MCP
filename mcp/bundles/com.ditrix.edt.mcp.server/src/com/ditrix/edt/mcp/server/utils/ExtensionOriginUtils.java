/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceStatus;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.core.library.LibraryUtils;
import com._1c.g5.v8.dt.core.platform.IDependentProject;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.core.platform.ProjectManifest;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.platform.version.Version;

/**
 * Resolves the ORIGIN of a metadata object: is it a native object of the base
 * configuration ("core"), an object ADOPTED (заимствован) from the base by a
 * configuration extension, or an object the extension itself OWNS.
 *
 * <h2>Why this exists</h2>
 * A 1C configuration EXTENSION ({@link IExtensionProject}, {@code V8ExtensionNature})
 * lists, alongside its own new objects, the base-configuration objects it has
 * adopted in order to override/intercept them. Listing an extension's metadata
 * therefore mixes two very different kinds of object, and the tools previously gave
 * the caller no way to tell them apart. The single discriminator is the EMF
 * {@code MdObject.getObjectBelonging()} flag ({@link ObjectBelonging#NATIVE} vs
 * {@link ObjectBelonging#ADOPTED}) read in the context of the project type:
 * <ul>
 *   <li>In a base configuration project every object is {@code NATIVE} → "core".</li>
 *   <li>In an extension project an {@code ADOPTED} object is borrowed from the base
 *       configuration → "core (adopted)"; a {@code NATIVE} object is the extension's
 *       own → "extension".</li>
 * </ul>
 *
 * <p>Only extensions ever hold {@code ADOPTED} objects, so the project-type check is
 * what disambiguates a {@code NATIVE} object (base-config-native vs extension-own).
 *
 * <p>The discriminator is the EMF {@code MdObject.getObjectBelonging()} flag.
 */
public final class ExtensionOriginUtils
{
    private static final String NULL = "<null>"; //$NON-NLS-1$

    /** A native object of the base configuration. */
    public static final String ORIGIN_CORE = "core"; //$NON-NLS-1$

    /** A base-configuration object adopted (заимствован) by an extension to override/intercept it. */
    public static final String ORIGIN_ADOPTED = "core (adopted)"; //$NON-NLS-1$

    /** An object the extension itself defines (its own, not from the base configuration). */
    public static final String ORIGIN_EXTENSION = "extension"; //$NON-NLS-1$

    /** Origin of an object owned by an external-objects project - neither core nor extension. */
    public static final String ORIGIN_EXTERNAL = "external object"; //$NON-NLS-1$

    /** The nature that makes a project an external-objects one - a fact of {@code .project}, independent of startup. */
    private static final String NATURE_EXTERNAL_OBJECTS = "com._1c.g5.v8.dt.core.V8ExternalObjectsNature"; //$NON-NLS-1$

    /** The nature that makes a project a configuration extension - a fact of {@code .project}. */
    private static final String NATURE_EXTENSION = "com._1c.g5.v8.dt.core.V8ExtensionNature"; //$NON-NLS-1$

    // Legacy PROJECT.PMF headers still parsed by EDT 2026.1 and 2026.2. New manifests may omit
    // them, but a malformed value in an existing file must still make its base unreadable.
    private static final String LEGACY_PRODUCT_VERSION = "Product-Version"; //$NON-NLS-1$
    private static final String LEGACY_STORE_VERSION = "Store-Version"; //$NON-NLS-1$

    private ExtensionOriginUtils()
    {
        // Utility class
    }

    /**
     * @param project a workspace project handle (may be {@code null})
     * @return {@code true} when the project is a configuration EXTENSION
     *         ({@link IExtensionProject}); {@code false} for a base configuration,
     *         a non-1C project, or when the project managers are unavailable
     */
    public static boolean isExtensionProject(IProject project)
    {
        return resolveV8Project(project) instanceof IExtensionProject;
    }

    /**
     * Resolves the BASE (parent) configuration project a dependent project derives
     * from. External-objects projects ({@code V8ExternalObjectsNature}) and
     * configuration extensions ({@code V8ExtensionNature}) both implement the EDT
     * supertype {@link IDependentProject}, whose {@code getParentProject()} returns the
     * base configuration project they depend on. Configuration projects are never
     * {@link IDependentProject} and therefore always resolve to {@code null}.
     *
     * @param project the workspace project (may be {@code null})
     * @return the base/parent {@link IProject} for a dependent project (may itself be
     *         {@code null} when the parent is unset), or {@code null} when the project
     *         is not dependent or cannot be resolved
     */
    public static IProject resolveBaseProject(IProject project)
    {
        try
        {
            IV8Project v8Project = resolveV8Project(project);
            if (v8Project instanceof IDependentProject)
            {
                return ((IDependentProject)v8Project).getParentProject();
            }
            return null;
        }
        catch (RuntimeException e)
        {
            Log.error("Error resolving base project for: " //$NON-NLS-1$
                + (project == null ? NULL : project.getName()), e);
            return null;
        }
    }

    /**
     * Whether the project is an EDT dependent project - a configuration extension or an
     * external-objects project ({@link IDependentProject}). Configuration projects are never
     * dependent.
     * <p>
     * The runtime project answers it authoritatively while EDT has the project loaded - a loaded
     * configuration is NOT dependent whatever a stale manifest says, and its manifest is not read.
     * Only while it restarts (or has not loaded the project yet) is the runtime project missing and
     * would make a dependent project look like a configuration one; then a project with the
     * extension or external-objects nature, or whose {@code DT-INF/PROJECT.PMF} declares a
     * {@code Base-Project} ({@link #readDeclaredBaseProject(IProject)}), is dependent too.
     *
     * @param project the workspace project (may be {@code null})
     * @return {@code true} for a dependent project, and also (fail closed) when the natures of an
     *         unloaded project cannot be read; {@code false} for a configuration project, a non-1C
     *         project, or when neither the project managers nor the manifest say otherwise
     */
    public static boolean isDependentProject(IProject project)
    {
        IV8Project v8Project = null;
        try
        {
            v8Project = resolveV8Project(project);
        }
        catch (RuntimeException e)
        {
            Log.error("Error checking whether a project is dependent: " //$NON-NLS-1$
                + (project == null ? NULL : project.getName()), e);
        }
        return isDependentProject(project, v8Project);
    }

    /** The decision of {@link #isDependentProject(IProject)} for an already resolved runtime project. */
    static boolean isDependentProject(IProject project, IV8Project v8Project)
    {
        if (v8Project != null)
        {
            return v8Project instanceof IDependentProject;
        }
        if (project == null || !project.isAccessible())
        {
            return false;
        }
        // The persistent natures come first: an extension without a Base-Project in its manifest is still
        // dependent, and a runtime registration that is missing for a moment must not turn it into a
        // configuration project.
        Boolean nature = hasDependentNature(project);
        if (nature == null)
        {
            return true; // fail closed: an unreadable classification is never "an ordinary configuration"
        }
        if (nature)
        {
            return true;
        }
        return readDeclaredBaseProject(project) == DeclaredBaseProject.DECLARED;
    }

    /**
     * Whether the project can be classified neither by the runtime project nor by its natures: EDT has
     * not loaded it and {@code .project} cannot be read. {@link #isDependentProject(IProject)} then
     * answers {@code true} (fail closed), and a caller that writes must refuse the project.
     *
     * @param project the workspace project (may be {@code null})
     * @return {@code true} when the classification is unknown
     */
    public static boolean isClassificationUnknown(IProject project)
    {
        IV8Project v8Project = null;
        try
        {
            v8Project = resolveV8Project(project);
        }
        catch (RuntimeException e)
        {
            Log.error("Error checking whether a project can be classified: " //$NON-NLS-1$
                + (project == null ? NULL : project.getName()), e);
        }
        return isClassificationUnknown(project, v8Project);
    }

    /** The decision of {@link #isClassificationUnknown(IProject)} for an already resolved runtime project. */
    static boolean isClassificationUnknown(IProject project, IV8Project v8Project)
    {
        return v8Project == null && project != null && project.isAccessible() && hasDependentNature(project) == null;
    }

    /** @return whether a dependent nature is set, or {@code null} when the natures cannot be read */
    private static Boolean hasDependentNature(IProject project)
    {
        try
        {
            return project.hasNature(NATURE_EXTENSION) || project.hasNature(NATURE_EXTERNAL_OBJECTS);
        }
        catch (CoreException e)
        {
            Log.error("Error reading the natures of project: " + project.getName(), e); //$NON-NLS-1$
            return null; // NOSONAR tri-state: null = natures unreadable, never a plain no
        }
    }

    /**
     * Whether the project is an external-objects project: dependent, but not a configuration
     * extension ({@link IExtensionProject}). A loaded project is classified by its runtime project;
     * while EDT has not loaded it, by its stable {@code V8ExternalObjectsNature} in {@code .project},
     * so a transient runtime state never changes this destructive-path classification. When neither the
     * runtime project nor the nature can be read, the answer is {@code true} (fail closed).
     *
     * @param project the workspace project (may be {@code null})
     * @return {@code true} for an external-objects project
     */
    public static boolean isExternalObjectsProject(IProject project)
    {
        return classifyExternalObjects(project, () -> resolveV8Project(project));
    }

    /**
     * {@link #isExternalObjectsProject(IProject)} with the runtime lookup injectable. A lookup that
     * throws is "runtime unavailable" - the same as {@link #isDependentProject(IProject)} treats it - so
     * the project is classified by its stable nature instead of being assumed not external.
     */
    static boolean classifyExternalObjects(IProject project, Supplier<IV8Project> runtimeLookup)
    {
        IV8Project v8Project = null;
        try
        {
            v8Project = runtimeLookup.get();
        }
        catch (RuntimeException e)
        {
            Log.error("Error checking whether a project is an external-objects project: " //$NON-NLS-1$
                + (project == null ? NULL : project.getName()), e);
        }
        return isExternalObjectsProject(project, v8Project);
    }

    /** The decision of {@link #isExternalObjectsProject(IProject)} for an already resolved runtime project. */
    static boolean isExternalObjectsProject(IProject project, IV8Project v8Project)
    {
        if (v8Project != null)
        {
            return v8Project instanceof IDependentProject && !(v8Project instanceof IExtensionProject);
        }
        try
        {
            return project != null && project.isAccessible() && project.hasNature(NATURE_EXTERNAL_OBJECTS);
        }
        catch (CoreException e)
        {
            // Fail closed: the callers refuse a destructive redirect for an external-objects project, and a
            // project that cannot be classified must not be treated as an extension.
            Log.error("Error reading the natures of project: " + project.getName(), e); //$NON-NLS-1$
            return true;
        }
    }

    /**
     * Whether a dependent project PERMANENTLY declares a base project, read from its
     * {@code DT-INF/PROJECT.PMF} manifest. See {@link #readDeclaredBaseProject(IProject)} for why the
     * runtime parent cannot answer this.
     */
    public enum DeclaredBaseProject
    {
        /** The manifest exists and declares no {@code Base-Project} - the project is genuinely unlinked. */
        NONE,
        /** The manifest declares a {@code Base-Project}. */
        DECLARED,
        /** The manifest could not be read, so neither answer is proven. */
        UNREADABLE
    }

    /**
     * Reads the base project a dependent project PERMANENTLY declares in {@code DT-INF/PROJECT.PMF}.
     * <p>
     * {@link #resolveBaseProject(IProject)} cannot answer "is this project linked?": EDT's
     * {@code AbstractDependentProject.getParent()} returns {@code null} when the parent field is not
     * yet wired, when the parent has no workspace project, AND when the parent project is merely not
     * {@code isAccessible()} - so a LINKED project reports a null parent while its base is closed or
     * still opening, indistinguishable from a genuinely unlinked one. The manifest is the permanent
     * artifact that makes a project linked (EDT itself reads {@code Base-Project} from it), which is
     * the same reason this file prefers permanent natures over runtime registrations elsewhere.
     * <p>
     * Every DT project kind carries this manifest - it also holds the mandatory {@code Manifest-Version}
     * and {@code Runtime-Version} headers - so a missing or unparseable file is a malformed project,
     * reported as {@link DeclaredBaseProject#UNREADABLE} rather than as "declares none".
     *
     * @param project the workspace project (may be {@code null})
     * @return whether a base project is declared, or {@link DeclaredBaseProject#UNREADABLE}
     */
    public static DeclaredBaseProject readDeclaredBaseProject(IProject project)
    {
        return readDeclaredBase(project).state();
    }

    /** What {@link #readDeclaredBase(IProject)} read: the answer and, when a base is declared, its name. */
    public record DeclaredBase(DeclaredBaseProject state, String name)
    {
        static final DeclaredBase UNREADABLE = new DeclaredBase(DeclaredBaseProject.UNREADABLE, null);
    }

    /**
     * {@link #readDeclaredBaseProject(IProject)} together with the declared name, from the same guarded read: a
     * caller that compares the name must not take a manifest it could not read for one that declares no base,
     * which is what {@link #declaredBaseProjectName(IProject)} (a name for a message) answers for both.
     *
     * @param project the workspace project (may be {@code null})
     * @return the state and, for {@link DeclaredBaseProject#DECLARED}, the trimmed name; never {@code null}
     */
    public static DeclaredBase readDeclaredBase(IProject project)
    {
        return readDeclaredBase(project, ExtensionOriginUtils::classifyManifest);
    }

    /**
     * {@link #readDeclaredBase(IProject)} by EDT's own rules of what a valid manifest is
     * ({@link #classifyManifestAsEdt(Map)}), for a caller that compares the declaration with what EDT resolved
     * from the same file: a manifest EDT loads must not be "unreadable" to it. The read is guarded the same way
     * (the modification stamp, two parses that agree), so a manifest that is missing, does not parse or is being
     * rewritten is still {@link DeclaredBaseProject#UNREADABLE}, never "declares none".
     *
     * @param project the workspace project (may be {@code null})
     * @return the state and, for {@link DeclaredBaseProject#DECLARED}, the trimmed name; never {@code null}
     */
    public static DeclaredBase readDeclaredBaseAsEdt(IProject project)
    {
        return readDeclaredBase(project, ExtensionOriginUtils::classifyManifestAsEdt);
    }

    private static DeclaredBase readDeclaredBase(IProject project,
        Function<Map<String, String>, DeclaredBaseProject> classifier)
    {
        if (project == null)
        {
            return DeclaredBase.UNREADABLE;
        }
        try
        {
            IFile manifestFile = project.getFile(ProjectManifest.DT_PROJECT_MANIFEST);
            if (manifestFile == null || !manifestFile.exists())
            {
                return DeclaredBase.UNREADABLE;
            }
            // A manifest being rewritten (save, refresh, git checkout) can be read back truncated,
            // and a truncation that lands past the mandatory headers but before Base-Project parses
            // cleanly into a map that merely LOOKS unlinked. Bracket the read with the resource
            // modification stamp - the same change-detection this search already applies to the Xtext
            // index - so a concurrently written manifest proves nothing instead of proving "unlinked".
            long stampBefore = manifestFile.getModificationStamp();
            if (stampBefore == IResource.NULL_STAMP)
            {
                return DeclaredBase.UNREADABLE;
            }
            Map<String, String> headers = parseManifest(project, manifestFile);
            if (manifestFile.getModificationStamp() != stampBefore)
            {
                return DeclaredBase.UNREADABLE;
            }
            // The workspace stamp only moves for a workspace-mediated write. A rewrite performed
            // OUTSIDE Eclipse (a checkout, an external editor) is invisible to it until a refresh,
            // and getContents(true) reads the local file - so a single read can land mid-write.
            // Reading a second time and requiring identical headers catches a manifest still in
            // flight. A manifest that is STABLY truncated is a corrupt project, which no cheap check
            // can tell apart from a legitimately unlinked one; that residual case is why the caller
            // additionally requires the project to have SETTLED before it acts on NONE.
            if (headers == null || !headers.equals(parseManifest(project, manifestFile)))
            {
                return DeclaredBase.UNREADABLE;
            }
            DeclaredBaseProject state = classifier.apply(headers);
            return new DeclaredBase(state,
                state == DeclaredBaseProject.DECLARED ? declaredBaseProjectName(headers) : null);
        }
        catch (Exception e)
        {
            // Deliberately broad: parsing, I/O and workspace access each fail differently and EVERY
            // failure must reach the same fail-closed answer. Nothing here is swallowed into a
            // cheerful default - UNREADABLE is what callers treat as "not proven".
            if (e instanceof CoreException missing
                && ResourcesPlugin.PI_RESOURCES.equals(missing.getStatus().getPlugin())
                && missing.getStatus().getCode() == IResourceStatus.RESOURCE_NOT_FOUND)
            {
                return DeclaredBase.UNREADABLE; // Deleted on disk before Eclipse refreshed its resource tree.
            }
            // A parser exception can repeat a private header or a file location.
            Log.warning("Cannot read project manifest for '" + project.getName() + "' (" //$NON-NLS-1$ //$NON-NLS-2$
                + e.getClass().getSimpleName() + ")."); //$NON-NLS-1$
            return DeclaredBase.UNREADABLE;
        }
    }

    /**
     * Classifies already-parsed {@code DT-INF/PROJECT.PMF} headers.
     * <p>
     * Manifest-Version and Runtime-Version are mandatory in every DT project kind (verified on
     * configuration, extension, external-objects and a freshly created external-objects project).
     * Their absence means this is not a complete manifest, however well it parsed.
     *
     * @param headers the parsed manifest headers (may be {@code null})
     * @return {@link DeclaredBaseProject#UNREADABLE} for an incomplete manifest, otherwise whether
     *     a {@code Base-Project} is declared
     */
    public static DeclaredBaseProject classifyManifest(Map<String, String> headers)
    {
        if (headers == null || isBlank(headers.get(ProjectManifest.MANIFEST_VERSION))
            || isBlank(headers.get(ProjectManifest.RUNTIME_VERSION)))
        {
            return DeclaredBaseProject.UNREADABLE;
        }
        return isBlank(headers.get(ProjectManifest.BASE_PROJECT))
            ? DeclaredBaseProject.NONE : DeclaredBaseProject.DECLARED;
    }

    /**
     * Classifies already-parsed {@code DT-INF/PROJECT.PMF} headers the way EDT reads them.
     * <p>
     * EDT (2026.2, {@code ProjectManifestFactory.loadManifest}) starts from a manifest model filled with
     * defaults and overrides it from the headers that are present ({@code V8ProjectManifestModel.parse},
     * {@code DependentProjectManifestModel.parse}): no header is mandatory, not {@code Manifest-Version} (never
     * read, only written) and not {@code Runtime-Version} (absent = the default runtime). What EDT does refuse
     * is a version header that is present and malformed - {@code Runtime-Version}, {@code Product-Version},
     * {@code Store-Version} - a {@code Library-Dependency} that is not blank and that EDT's own parser refuses
     * ({@code ExtensionProjectManifestModel.parse}), and a file that does not parse. {@code Base-Project} is
     * "none" when absent or empty. These are all the headers the manifest model of an extension reads. The
     * project being loaded in EDT does not replace the check: EDT keeps the model it parsed while the file is
     * rewritten outside it.
     *
     * @param headers the parsed manifest headers (may be {@code null})
     * @return {@link DeclaredBaseProject#UNREADABLE} for a manifest EDT would not load, otherwise whether a
     *     {@code Base-Project} is declared
     */
    public static DeclaredBaseProject classifyManifestAsEdt(Map<String, String> headers)
    {
        if (headers == null || !isVersionEdtAccepts(headers.get(ProjectManifest.RUNTIME_VERSION), true)
            || !isVersionEdtAccepts(headers.get(LEGACY_PRODUCT_VERSION), false)
            || !isVersionEdtAccepts(headers.get(LEGACY_STORE_VERSION), false)
            || !libraryDependenciesParseAsInEdt(headers.get(ProjectManifest.LIBRARY_DEPENDENCY)))
        {
            return DeclaredBaseProject.UNREADABLE;
        }
        return isBlank(headers.get(ProjectManifest.BASE_PROJECT))
            ? DeclaredBaseProject.NONE : DeclaredBaseProject.DECLARED;
    }

    /**
     * Absent or blank dependencies are none (EDT asks {@code String.isBlank}); anything else has to pass EDT's
     * own parser, the one its manifest model calls.
     */
    private static boolean libraryDependenciesParseAsInEdt(String value)
    {
        if (value == null || value.isBlank())
        {
            return true;
        }
        try
        {
            LibraryUtils.parseLibraryDependencies(value);
            return true;
        }
        catch (RuntimeException e)
        {
            return false;
        }
    }

    /** An absent version header keeps EDT's default; one that is present has to parse, as EDT parses it. */
    private static boolean isVersionEdtAccepts(String value, boolean runtime)
    {
        if (value == null)
        {
            return true;
        }
        try
        {
            if (runtime)
            {
                Version.parseVersion(value);
            }
            else
            {
                org.osgi.framework.Version.parseVersion(value);
            }
            return true;
        }
        catch (RuntimeException e)
        {
            return false;
        }
    }

    /**
     * Reads {@code DT-INF/PROJECT.PMF} headers straight from a project folder, for a project that
     * is not in the workspace yet.
     *
     * @param manifest the manifest file path
     * @return the parsed headers, or {@code null} when the file is missing or cannot be parsed
     */
    public static Map<String, String> readManifestHeaders(Path manifest)
    {
        try (InputStream contents = Files.newInputStream(manifest))
        {
            return ProjectManifest.parseProjectManifest(contents);
        }
        catch (Exception e) // NOSONAR an unreadable manifest is reported as "not proven" by the caller
        {
            return null; // NOSONAR null = missing or unparsable manifest, distinct from no headers
        }
    }

    /**
     * @param headers parsed manifest headers (may be {@code null})
     * @return the trimmed {@code Base-Project} value, or {@code null} when none is declared
     */
    public static String declaredBaseProjectName(Map<String, String> headers)
    {
        String base = headers == null ? null : headers.get(ProjectManifest.BASE_PROJECT);
        return isBlank(base) ? null : base.trim();
    }

    /**
     * The name of an extension's base project: the linked one ({@link #resolveBaseProject(IProject)}), else the one
     * its manifest declares ({@link #declaredBaseProjectName(IProject)}), else {@code null}.
     *
     * @param extensionProject the extension project (may be {@code null})
     * @return the base project's name, or {@code null} when none can be named
     */
    public static String baseProjectName(IProject extensionProject)
    {
        IProject base = resolveBaseProject(extensionProject);
        return base != null ? base.getName() : declaredBaseProjectName(extensionProject);
    }

    /**
     * The name of the base project a dependent project declares in {@code DT-INF/PROJECT.PMF}
     * ({@code Base-Project}) - what a message names while the runtime parent
     * ({@link #resolveBaseProject(IProject)}) is not wired yet. Read once and not guarded like
     * {@link #readDeclaredBaseProject(IProject)}: it only names a project, it decides nothing.
     *
     * @param project the workspace project (may be {@code null})
     * @return the declared base project's name, or {@code null} when none can be read
     */
    public static String declaredBaseProjectName(IProject project)
    {
        if (project == null)
        {
            return null;
        }
        try
        {
            IFile manifestFile = project.getFile(ProjectManifest.DT_PROJECT_MANIFEST);
            if (manifestFile == null || !manifestFile.exists())
            {
                return null;
            }
            return declaredBaseProjectName(parseManifest(project, manifestFile));
        }
        catch (Exception e) // NOSONAR a name for a message only: an unreadable manifest names nothing
        {
            return null;
        }
    }

    /** Check containment at every open, including the second read used to prove a stable declaration. */
    private static Map<String, String> parseManifest(IProject project, IFile manifestFile) throws Exception
    {
        if (!WorkspacePaths.physicallyInside(project, manifestFile))
        {
            return null; // No trusted declaration, distinct from a manifest with no Base-Project header.
        }
        try (InputStream contents = manifestFile.getContents(true))
        {
            return ProjectManifest.parseProjectManifest(contents);
        }
    }

    /** A header is present only when it carries a non-blank value. */
    private static boolean isBlank(String value)
    {
        return value == null || value.trim().isEmpty();
    }

    /**
     * The origin label for an object of the given belonging listed in a project of
     * the given type. Pure decision (no workspace access) so callers compute
     * {@code isExtensionProject} once per request via
     * {@link #isExtensionProject(IProject)} and reuse it for every row, reading each
     * object's {@code MdObject.getObjectBelonging()} as they iterate.
     *
     * @param belonging the object's {@link ObjectBelonging} (may be {@code null} →
     *        treated as {@code NATIVE})
     * @param isExtensionProject whether the owning project is a configuration extension
     * @return one of {@link #ORIGIN_CORE}, {@link #ORIGIN_ADOPTED}, {@link #ORIGIN_EXTENSION}
     */
    public static String originLabel(ObjectBelonging belonging, boolean isExtensionProject)
    {
        return originLabel(belonging, isExtensionProject, false);
    }

    /**
     * The origin label, told which KIND of project the object came from.
     *
     * <p>An external data processor / report is owned by its external-objects project. It is not
     * a configuration object at all, so the two-valued core/extension question does not apply to
     * it - and answering {@code core} states that it belongs to a base configuration, which is
     * the very confusion this whole area exists to remove (issue #309).</p>
     *
     * @param belonging the object's belonging, or {@code null}
     * @param isExtensionProject whether the owning project is a configuration EXTENSION
     * @param isExternalObjectsProject whether the owning project is an EXTERNAL-OBJECTS project
     * @return one of {@link #ORIGIN_CORE}, {@link #ORIGIN_ADOPTED}, {@link #ORIGIN_EXTENSION},
     *     {@link #ORIGIN_EXTERNAL}
     */
    public static String originLabel(ObjectBelonging belonging, boolean isExtensionProject,
        boolean isExternalObjectsProject)
    {
        if (isExternalObjectsProject)
        {
            return ORIGIN_EXTERNAL;
        }
        if (!isExtensionProject)
        {
            // A base configuration only ever holds native objects.
            return ORIGIN_CORE;
        }
        return belonging == ObjectBelonging.ADOPTED
            ? ORIGIN_ADOPTED
            : ORIGIN_EXTENSION;
    }

    /**
     * Resolves a workspace {@link IProject} to its {@link IV8Project} (configuration
     * or extension) via the EDT project managers, mirroring the resolution used by
     * {@code GetConfigurationPropertiesTool}.
     *
     * @param project the workspace project (may be {@code null})
     * @return the IV8Project, or {@code null} when it cannot be resolved
     */
    public static IV8Project resolveV8Project(IProject project)
    {
        if (project == null)
        {
            return null;
        }
        EdtAccess.Projects activator = EdtAccess.projects();
        if (activator == null)
        {
            return null;
        }
        IDtProjectManager dtProjectManager = activator.getDtProjectManager();
        IV8ProjectManager v8ProjectManager = activator.getV8ProjectManager();
        if (dtProjectManager == null || v8ProjectManager == null)
        {
            return null;
        }
        IDtProject dtProject = dtProjectManager.getDtProject(project);
        if (dtProject == null)
        {
            return null;
        }
        return v8ProjectManager.getProject(dtProject);
    }

    /** Identifies the other project without implying that an extension includes its contents. */
    public static String extensionScope(String subject, String base)
    {
        return "**Extension scope:** " + subject + " only. For adopted objects, also read the base project"
            + (base == null ? "" : " '" + base + "'") + ".\n\n";
    }

    public static String moduleScope(IProject project)
    {
        return isExtensionProject(project)
            ? extensionScope("This extension's modules (possibly just interceptors)", baseProjectName(project)) : "";
    }
}
