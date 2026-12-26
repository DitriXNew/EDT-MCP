/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceStatus;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;

import org.junit.Test;

import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IExternalObjectProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.ProjectManifest;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com.ditrix.edt.mcp.server.PluginLog;

/**
 * Tests for {@link ExtensionOriginUtils#originLabel(ObjectBelonging, boolean)} — the
 * pure decision that turns an object's belonging plus its owning-project type into a
 * core / core (adopted) / extension label. The {@code isExtensionProject(IProject)}
 * resolver needs a live workbench (project managers) and is e2e-covered; this
 * unit-tests only the pure label logic.
 */
public class ExtensionOriginUtilsTest
{
    @Test
    public void testBaseProjectIsAlwaysCore()
    {
        // A base configuration never holds adopted objects; every object is core
        // regardless of its (always NATIVE) belonging.
        assertEquals(ExtensionOriginUtils.ORIGIN_CORE,
            ExtensionOriginUtils.originLabel(ObjectBelonging.NATIVE, false));
        // Defensive: even an (impossible) ADOPTED flag in a base project reads as core.
        assertEquals(ExtensionOriginUtils.ORIGIN_CORE,
            ExtensionOriginUtils.originLabel(ObjectBelonging.ADOPTED, false));
    }

    @Test
    public void testExtensionAdoptedObjectIsCoreAdopted()
    {
        // In an extension an ADOPTED object is borrowed from the base configuration.
        assertEquals(ExtensionOriginUtils.ORIGIN_ADOPTED,
            ExtensionOriginUtils.originLabel(ObjectBelonging.ADOPTED, true));
    }

    @Test
    public void testExtensionNativeObjectIsExtensionOwn()
    {
        // In an extension a NATIVE object is the extension's own new object.
        assertEquals(ExtensionOriginUtils.ORIGIN_EXTENSION,
            ExtensionOriginUtils.originLabel(ObjectBelonging.NATIVE, true));
    }

    @Test
    public void testNullBelongingTreatedAsNative()
    {
        // A null belonging (defensive) is treated as NATIVE: extension-own in an
        // extension, core in a base configuration.
        assertEquals(ExtensionOriginUtils.ORIGIN_EXTENSION,
            ExtensionOriginUtils.originLabel(null, true));
        assertEquals(ExtensionOriginUtils.ORIGIN_CORE,
            ExtensionOriginUtils.originLabel(null, false));
    }

    /**
     * An external data processor / report belongs to its external-objects project. The
     * core/extension question does not apply to it, and answering "core" states that it belongs
     * to a base configuration - the exact confusion issue #309 exists to remove.
     */
    @Test
    public void testExternalObjectsProjectIsNeitherCoreNorExtension()
    {
        assertEquals(ExtensionOriginUtils.ORIGIN_EXTERNAL,
            ExtensionOriginUtils.originLabel(ObjectBelonging.NATIVE, false, true));
        // The external answer wins even if something claimed extension too - there is no
        // project that is both, and "external" is the one that names the owner.
        assertEquals(ExtensionOriginUtils.ORIGIN_EXTERNAL,
            ExtensionOriginUtils.originLabel(ObjectBelonging.ADOPTED, true, true));
        // The two-argument form is unchanged for every existing caller.
        assertEquals(ExtensionOriginUtils.originLabel(ObjectBelonging.NATIVE, true),
            ExtensionOriginUtils.originLabel(ObjectBelonging.NATIVE, true, false));
        assertEquals(ExtensionOriginUtils.ORIGIN_CORE,
            ExtensionOriginUtils.originLabel(ObjectBelonging.NATIVE, false, false));
    }

    /**
     * The manifest is the PERMANENT proof of a dependent project's link, because a null runtime
     * parent also means "not wired yet" or "parent not accessible". These cases pin what counts as
     * proof: only a complete manifest without Base-Project may be read as genuinely unlinked.
     */
    @Test
    public void declaredBaseProjectReadsTheManifest() throws Exception
    {
        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.NONE,
            ExtensionOriginUtils.readDeclaredBaseProject(projectWithManifest(
                "Manifest-Version: 1.0\nRuntime-Version: 8.3.27\n"))); //$NON-NLS-1$
        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.DECLARED,
            ExtensionOriginUtils.readDeclaredBaseProject(projectWithManifest(
                "Manifest-Version: 1.0\nRuntime-Version: 8.3.27\nBase-Project: Base\n"))); //$NON-NLS-1$
    }

    /** The name comes from the same guarded read, and a manifest that was not read names nothing - not "no base". */
    @Test
    public void declaredBaseIsReadWithItsNameAndAFailedReadIsNotNoBase() throws Exception
    {
        ExtensionOriginUtils.DeclaredBase declared = ExtensionOriginUtils.readDeclaredBase(projectWithManifest(
            "Manifest-Version: 1.0\nRuntime-Version: 8.3.27\nBase-Project:  Base \n")); //$NON-NLS-1$
        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.DECLARED, declared.state());
        assertEquals("Base", declared.name()); //$NON-NLS-1$

        ExtensionOriginUtils.DeclaredBase none = ExtensionOriginUtils.readDeclaredBase(projectWithManifest(
            "Manifest-Version: 1.0\nRuntime-Version: 8.3.27\n")); //$NON-NLS-1$
        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.NONE, none.state());
        assertNull(none.name());

        // truncated before the mandatory headers: unreadable, although it parses into "no Base-Project"
        ExtensionOriginUtils.DeclaredBase truncated = ExtensionOriginUtils.readDeclaredBase(projectWithManifest(
            "Manifest-Version: 1.0\n")); //$NON-NLS-1$
        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE, truncated.state());
        assertNull(truncated.name());
        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE,
            ExtensionOriginUtils.readDeclaredBase(null).state());
    }

    private static final String REFUSED = "<refused>"; //$NON-NLS-1$
    private static final String NO_BASE = "<none>"; //$NON-NLS-1$
    private static final String FULL = "Manifest-Version: 1.0\nRuntime-Version: 8.3.27\n"; //$NON-NLS-1$
    private static final String LIBRARY = "Library-Dependency: "; //$NON-NLS-1$
    private static final String ONE_LIBRARY = "Lib;Vendor;version=\"[1.0,2.0]\""; //$NON-NLS-1$

    /**
     * Manifests of an extension project and what EDT 2026.2 reads from each: the declared base, {@link #NO_BASE}
     * or {@link #REFUSED}. The expectation is written out, so the reader is asserted against it on its own
     * ({@link #theEdtRuleReaderReadsEveryManifestAsExpected}) and EDT's model is asserted against the same
     * values ({@link #edtsOwnManifestModelReadsEveryManifestAsExpected}): the two agree, and neither test can
     * pass by the other one not running.
     */
    private static final String[][] EDT_RULE_MANIFESTS = {
        {FULL + "Base-Project: Base\n", "Base"}, //$NON-NLS-1$ //$NON-NLS-2$
        {FULL, NO_BASE},
        {"Manifest-Version: 1.0\nBase-Project: Base\n", "Base"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"Runtime-Version: 8.3.27\nBase-Project: Base\n", "Base"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"Base-Project: Base\n", "Base"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"Manifest-Version: 1.0\n", NO_BASE}, //$NON-NLS-1$
        {"", NO_BASE}, //$NON-NLS-1$
        {FULL + "Base-Project: \n", NO_BASE}, //$NON-NLS-1$
        // version headers: absent is the default, present has to parse
        {"Manifest-Version: 1.0\nRuntime-Version: not a version\nBase-Project: Base\n", REFUSED}, //$NON-NLS-1$
        // an empty runtime version is one EDT parses
        {"Manifest-Version: 1.0\nRuntime-Version: \nBase-Project: Base\n", "Base"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"Manifest-Version: 1.0\nProduct-Version: x.y\nBase-Project: Base\n", REFUSED}, //$NON-NLS-1$
        {"Manifest-Version: 1.0\nStore-Version: x.y\nBase-Project: Base\n", REFUSED}, //$NON-NLS-1$
        {FULL + "Product-Version: 2026.2.0\nStore-Version: 1.0.0\nBase-Project: Base\n", "Base"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"Manifest-Version: 1.0\nthis line is no header\n", REFUSED}, //$NON-NLS-1$
        // library dependencies: blank is none, anything else has to pass EDT's parser
        {FULL + LIBRARY + ONE_LIBRARY + "\nBase-Project: Base\n", "Base"}, //$NON-NLS-1$ //$NON-NLS-2$
        {FULL + LIBRARY + ONE_LIBRARY + ";extension\nBase-Project: Base\n", "Base"}, //$NON-NLS-1$ //$NON-NLS-2$
        {FULL + LIBRARY + ONE_LIBRARY + ", Other;Vendor;version=\"[,]\";extension\n", NO_BASE}, //$NON-NLS-1$
        {FULL + LIBRARY + "\nBase-Project: Base\n", "Base"}, //$NON-NLS-1$ //$NON-NLS-2$
        {FULL + LIBRARY + "broken\n", REFUSED}, //$NON-NLS-1$
        {FULL + LIBRARY + "broken\nBase-Project: Base\n", REFUSED}, //$NON-NLS-1$
        {LIBRARY + "broken\n", REFUSED}, //$NON-NLS-1$
        {FULL + LIBRARY + "Lib;Vendor\nBase-Project: Base\n", REFUSED}, //$NON-NLS-1$
        {FULL + LIBRARY + "Lib;Vendor;version=\"[2.0,1.0]\"\nBase-Project: Base\n", REFUSED}, //$NON-NLS-1$
        {FULL + LIBRARY + "Lib;Vendor;version=\"[1.x,2.0]\"\nBase-Project: Base\n", REFUSED}, //$NON-NLS-1$
        {FULL + LIBRARY + ONE_LIBRARY + ", broken\nBase-Project: Base\n", REFUSED}, //$NON-NLS-1$
        {FULL + LIBRARY + ONE_LIBRARY + ";plugin\nBase-Project: Base\n", REFUSED}, //$NON-NLS-1$
        // the other kinds' header is not read by an extension's model
        {FULL + "Require-Configuration: not;a;requirement\nBase-Project: Base\n", "Base"}, //$NON-NLS-1$ //$NON-NLS-2$
    };

    /**
     * The tool that compares the declared base with the one EDT resolved reads the manifest by EDT's rules: no
     * header is mandatory (EDT fills a default model and overrides it from what is present), a version header
     * that is present has to parse. A manifest EDT loads is never "unreadable" to it.
     */
    @Test
    public void theEdtRuleReaderAcceptsWhatEdtAccepts() throws Exception
    {
        // the reported case: no Runtime-Version, a base declared
        ExtensionOriginUtils.DeclaredBase noRuntime = ExtensionOriginUtils.readDeclaredBaseAsEdt(
            projectWithManifest("Manifest-Version: 1.0\nBase-Project:  Base \n")); //$NON-NLS-1$
        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.DECLARED, noRuntime.state());
        assertEquals("Base", noRuntime.name()); //$NON-NLS-1$
        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.NONE,
            ExtensionOriginUtils.readDeclaredBaseAsEdt(projectWithManifest("Manifest-Version: 1.0\n")).state()); //$NON-NLS-1$
        // what EDT refuses is unavailable, not "no base"
        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE, ExtensionOriginUtils.readDeclaredBaseAsEdt(
            projectWithManifest("Runtime-Version: not a version\nBase-Project: Base\n")).state()); //$NON-NLS-1$
        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE,
            ExtensionOriginUtils.readDeclaredBaseAsEdt(null).state());
        // the read stays guarded: a manifest that moves under it proves nothing
        IProject moving = projectWithManifest("Manifest-Version: 1.0\nBase-Project: Base\n"); //$NON-NLS-1$
        IFile manifest = moving.getFile(ProjectManifest.DT_PROJECT_MANIFEST);
        when(manifest.getModificationStamp()).thenReturn(1L, 2L);
        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE,
            ExtensionOriginUtils.readDeclaredBaseAsEdt(moving).state());
        IProject missing = projectWithManifest(""); //$NON-NLS-1$
        IFile absent = missing.getFile(ProjectManifest.DT_PROJECT_MANIFEST);
        when(absent.exists()).thenReturn(false);
        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE,
            ExtensionOriginUtils.readDeclaredBaseAsEdt(missing).state());
        // the strict reader of the other callers is unchanged
        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE, ExtensionOriginUtils.readDeclaredBase(
            projectWithManifest("Manifest-Version: 1.0\nBase-Project: Base\n")).state()); //$NON-NLS-1$
    }

    /** The EDT-rule reader on every manifest of the table: plain assertions, nothing of EDT's internals. */
    @Test
    public void theEdtRuleReaderReadsEveryManifestAsExpected() throws Exception
    {
        for (String[] manifest : EDT_RULE_MANIFESTS)
        {
            ExtensionOriginUtils.DeclaredBase read =
                ExtensionOriginUtils.readDeclaredBaseAsEdt(projectWithManifest(manifest[0]));
            String actual = read.state() == ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE ? REFUSED
                : read.state() == ExtensionOriginUtils.DeclaredBaseProject.NONE ? NO_BASE : read.name();
            assertEquals(describe(manifest[0]), manifest[1], actual);
        }
        // the reported case: a dependency EDT refuses and no base is not "no base"
        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE, ExtensionOriginUtils.classifyManifestAsEdt(
            java.util.Map.of(ProjectManifest.LIBRARY_DEPENDENCY, "broken"))); //$NON-NLS-1$
        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.NONE, ExtensionOriginUtils.classifyManifestAsEdt(
            java.util.Map.of(ProjectManifest.LIBRARY_DEPENDENCY, " \t"))); //$NON-NLS-1$
    }

    /**
     * EDT's own manifest model of an extension project ({@code ExtensionProjectManifestModel.readAndParse}, the
     * body of {@code ProjectManifestFactory.loadManifest}) on the same table: it refuses exactly the manifests
     * the table says, and reads the same base otherwise. With the test above this is the proof that the reader
     * and EDT agree.
     *
     * <p>The model is internal to EDT's core bundle (its package is not exported), so it is loaded through that
     * bundle's own class loader - which serves every class of the bundle, exported or not - and called
     * reflectively; outside OSGi the class path serves it. A model that cannot be loaded fails the test: it is
     * never skipped.
     */
    @Test
    public void edtsOwnManifestModelReadsEveryManifestAsExpected() throws Exception
    {
        for (String[] manifest : EDT_RULE_MANIFESTS)
        {
            assertEquals(describe(manifest[0]), manifest[1], nativeDeclaredBase(manifest[0]));
        }
    }

    private static String describe(String manifest)
    {
        return "manifest: " + manifest.replace("\n", "\\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** What EDT's own model reads: the base, {@link #NO_BASE}, or {@link #REFUSED} when it refuses the manifest. */
    private static String nativeDeclaredBase(String text) throws Exception
    {
        String name = "com._1c.g5.v8.dt.internal.core.platform.manifest.ExtensionProjectManifestModel"; //$NON-NLS-1$
        org.osgi.framework.Bundle core = org.osgi.framework.FrameworkUtil.getBundle(ProjectManifest.class);
        Class<?> type = core != null ? core.loadClass(name) : Class.forName(name);
        java.lang.reflect.Constructor<?> constructor = type.getConstructor(
            com._1c.g5.v8.dt.platform.version.Version.class, org.osgi.framework.Version.class,
            org.osgi.framework.Version.class, String.class);
        // the defaults loadManifest starts from: some runtime, product and store version, no base
        Object model = constructor.newInstance(com._1c.g5.v8.dt.platform.version.Version.parseVersion("8.3.27"), //$NON-NLS-1$
            org.osgi.framework.Version.parseVersion("1.0.0"), org.osgi.framework.Version.parseVersion("1.0.0"), null); //$NON-NLS-1$ //$NON-NLS-2$
        try
        {
            type.getMethod("readAndParse", java.io.InputStream.class).invoke(model, //$NON-NLS-1$
                new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
        }
        catch (java.lang.reflect.InvocationTargetException e)
        {
            // A refusal is an exception of the parsing; an Error (a class that does not link, say) is a broken
            // test set-up and must not read as one.
            if (e.getCause() instanceof RuntimeException || e.getCause() instanceof java.io.IOException)
            {
                return REFUSED;
            }
            throw e;
        }
        Object base = type.getMethod("getBaseProject").invoke(model); //$NON-NLS-1$
        return base == null ? NO_BASE : base.toString().trim();
    }

    /**
     * A manifest rewritten during a save, refresh or git checkout can be read back truncated. A
     * truncation that lands past the mandatory headers but before Base-Project parses CLEANLY into a
     * map that merely looks unlinked - so the mandatory headers must be checked, and a blank
     * Base-Project value must not read as a declaration either.
     */
    @Test
    public void incompleteManifestIsUnreadableRatherThanUnlinked() throws Exception
    {
        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE,
            ExtensionOriginUtils.readDeclaredBaseProject(projectWithManifest(""))); //$NON-NLS-1$
        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE,
            ExtensionOriginUtils.readDeclaredBaseProject(
                projectWithManifest("Manifest-Version: 1.0\n"))); //$NON-NLS-1$
        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE,
            ExtensionOriginUtils.readDeclaredBaseProject(
                projectWithManifest("Runtime-Version: 8.3.27\n"))); //$NON-NLS-1$
    }

    /** A manifest that changes under the read proves nothing about the link. */
    @Test
    public void manifestWrittenDuringTheReadIsUnreadable() throws Exception
    {
        IProject project = projectWithManifest(
            "Manifest-Version: 1.0\nRuntime-Version: 8.3.27\n"); //$NON-NLS-1$
        IFile manifest = project.getFile(ProjectManifest.DT_PROJECT_MANIFEST);
        when(manifest.getModificationStamp()).thenReturn(1L, 2L);

        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE,
            ExtensionOriginUtils.readDeclaredBaseProject(project));
    }

    @Test
    public void aManifestDeletedOnDiskWhileStillInTheWorkspaceIsUnreadable() throws Exception
    {
        IProject project = projectWithManifest(FULL);
        IFile manifest = project.getFile(ProjectManifest.DT_PROJECT_MANIFEST);
        var status = new Status(IStatus.ERROR, ResourcesPlugin.PI_RESOURCES, IResourceStatus.RESOURCE_NOT_FOUND,
            "Missing PROJECT.PMF", null);
        when(manifest.getContents(true)).thenThrow(new CoreException(status));
        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE,
            ExtensionOriginUtils.readDeclaredBaseAsEdt(project).state());
    }

    /** A missing manifest is a malformed project, not an unlinked one. */
    @Test
    public void missingManifestIsUnreadable()
    {
        IProject project = mock(IProject.class);
        IFile manifest = mock(IFile.class);
        when(manifest.exists()).thenReturn(false);
        when(project.getFile(ProjectManifest.DT_PROJECT_MANIFEST)).thenReturn(manifest);

        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE,
            ExtensionOriginUtils.readDeclaredBaseProject(project));
        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE,
            ExtensionOriginUtils.readDeclaredBaseProject(null));
    }

    /**
     * While EDT restarts or has not loaded a project, the runtime project is missing. A project whose
     * manifest declares a base project is still dependent (#1056): reading it as a configuration
     * project would send the call down the configuration path and answer "no default application".
     */
    @Test
    public void projectWithADeclaredBaseIsDependentWhileEdtHasNotLoadedIt() throws Exception
    {
        IProject linked = projectWithManifest(
            "Manifest-Version: 1.0\nRuntime-Version: 8.3.27\nBase-Project: Base\n"); //$NON-NLS-1$
        when(linked.isAccessible()).thenReturn(true);
        IProject configuration = projectWithManifest("Manifest-Version: 1.0\nRuntime-Version: 8.3.27\n"); //$NON-NLS-1$
        when(configuration.isAccessible()).thenReturn(true);
        IProject closed = projectWithManifest(
            "Manifest-Version: 1.0\nRuntime-Version: 8.3.27\nBase-Project: Base\n"); //$NON-NLS-1$
        when(closed.isAccessible()).thenReturn(false);

        assertTrue(ExtensionOriginUtils.isDependentProject(linked));
        assertFalse(ExtensionOriginUtils.isDependentProject(configuration));
        assertFalse(ExtensionOriginUtils.isDependentProject(closed));
        assertFalse(ExtensionOriginUtils.isDependentProject(null));
    }

    @Test
    public void testBaseProjectNameFallsBackToTheDeclaredBaseWhenNoParentIsLinked() throws Exception
    {
        assertEquals("Trade", ExtensionOriginUtils.baseProjectName( //$NON-NLS-1$
            projectWithManifest("Manifest-Version: 1.0\nRuntime-Version: 8.5.1\nBase-Project: Trade\n"))); //$NON-NLS-1$
        assertNull("no linked parent and no declared base names nothing", ExtensionOriginUtils.baseProjectName( //$NON-NLS-1$
            projectWithManifest("Manifest-Version: 1.0\nRuntime-Version: 8.5.1\n"))); //$NON-NLS-1$
        assertNull(ExtensionOriginUtils.baseProjectName(null));
    }

    private static IProject projectWithManifest(String content) throws Exception
    {
        IProject project = MockLocations.stub(mock(IProject.class), "/Probe"); //$NON-NLS-1$
        IFile manifest = MockLocations.stub(mock(IFile.class), "/Probe/DT-INF/PROJECT.PMF"); //$NON-NLS-1$
        when(manifest.exists()).thenReturn(true);
        when(manifest.getModificationStamp()).thenReturn(42L);
        when(manifest.getContents(true)).thenAnswer(invocation -> new ByteArrayInputStream(
            content.getBytes(StandardCharsets.UTF_8)));
        when(project.getName()).thenReturn("Probe"); //$NON-NLS-1$
        when(project.getFile(ProjectManifest.DT_PROJECT_MANIFEST)).thenReturn(manifest);
        return project;
    }

    @Test
    public void aManifestOutsideTheProjectCannotSupplyABaseOrEvenADisplayName() throws Exception
    {
        IProject project = projectWithManifest(FULL + "Base-Project: Base\n"); //$NON-NLS-1$
        IFile manifest = project.getFile(ProjectManifest.DT_PROJECT_MANIFEST);
        MockLocations.stub(manifest, "/Other/DT-INF/PROJECT.PMF"); //$NON-NLS-1$
        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE,
            ExtensionOriginUtils.readDeclaredBaseAsEdt(project).state());
        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE,
            ExtensionOriginUtils.readDeclaredBaseProject(project));
        assertNull(ExtensionOriginUtils.declaredBaseProjectName(project));
        verify(manifest, never()).getContents(true);
    }

    @Test
    public void linkIntroducedBetweenReadsStopsBeforeTheSecondOpen() throws Exception
    {
        IProject project = projectWithManifest(FULL + "Base-Project: Base\n"); //$NON-NLS-1$
        IFile manifest = project.getFile(ProjectManifest.DT_PROJECT_MANIFEST);
        when(manifest.isLinked(IResource.CHECK_ANCESTORS)).thenReturn(false, true);
        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE,
            ExtensionOriginUtils.readDeclaredBaseAsEdt(project).state());
        verify(manifest).getContents(true);
    }

    @Test
    public void manifestFailureKeepsHeaderValuesOutOfTheLog() throws Exception
    {
        IProject project = projectWithManifest(FULL);
        IFile manifest = project.getFile(ProjectManifest.DT_PROJECT_MANIFEST);
        when(manifest.getContents(true)).thenThrow(new IllegalArgumentException("private-header-value")); //$NON-NLS-1$
        try (PluginLog log = PluginLog.of(status -> status.getMessage().contains("manifest for 'Probe'"))) //$NON-NLS-1$
        {
            assertEquals(ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE,
                ExtensionOriginUtils.readDeclaredBaseAsEdt(project).state());
            assertEquals(1, log.records().size());
            IStatus warning = log.records().get(0);
            assertEquals("Cannot read project manifest for 'Probe' (IllegalArgumentException).", warning.getMessage()); //$NON-NLS-1$
            assertNull(warning.getException());
        }
    }

    /**
     * The workspace modification stamp does not move for a rewrite performed outside Eclipse, so a
     * single read can land mid-write with the stamp unchanged. Two reads that disagree prove the
     * manifest is in flight.
     */
    @Test
    public void manifestThatDiffersBetweenReadsIsUnreadable() throws Exception
    {
        IProject project = projectWithManifest(FULL);
        IFile manifest = project.getFile(ProjectManifest.DT_PROJECT_MANIFEST);
        when(manifest.getContents(true)).thenReturn(
            new ByteArrayInputStream(
                "Manifest-Version: 1.0\nRuntime-Version: 8.3.27\n".getBytes(StandardCharsets.UTF_8)), //$NON-NLS-1$
            new ByteArrayInputStream(
                ("Manifest-Version: 1.0\nRuntime-Version: 8.3.27\n" //$NON-NLS-1$
                    + "Base-Project: Base\n").getBytes(StandardCharsets.UTF_8))); //$NON-NLS-1$

        assertEquals(ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE,
            ExtensionOriginUtils.readDeclaredBaseProject(project));
    }

    /** Codex P2 on #1074: a loaded configuration is trusted over a stale Base-Project, manifest unread. */
    @Test
    public void loadedConfigurationIsNotDependentWhateverTheManifestSays() throws Exception
    {
        IProject project = projectWithManifest(
            "Manifest-Version: 1.0\nRuntime-Version: 8.3.27\nBase-Project: Stale\n"); //$NON-NLS-1$
        when(project.isAccessible()).thenReturn(true);
        IV8Project configuration = mock(IV8Project.class);

        assertFalse(ExtensionOriginUtils.isDependentProject(project, configuration));
        verify(project, never()).getFile(ProjectManifest.DT_PROJECT_MANIFEST);
    }

    @Test
    public void loadedDependentProjectIsDependentWithoutReadingTheManifest() throws Exception
    {
        IProject project = mock(IProject.class);
        IV8Project extension = mock(IExtensionProject.class);

        assertTrue(ExtensionOriginUtils.isDependentProject(project, extension));
        verify(project, never()).getFile(ProjectManifest.DT_PROJECT_MANIFEST);
    }

    @Test
    public void manifestIsConsultedOnlyWithoutARuntimeProject() throws Exception
    {
        IProject linked = projectWithManifest(
            "Manifest-Version: 1.0\nRuntime-Version: 8.3.27\nBase-Project: Base\n"); //$NON-NLS-1$
        when(linked.isAccessible()).thenReturn(true);

        assertTrue(ExtensionOriginUtils.isDependentProject(linked, null));
    }

    /** Codex round 4 on #1074 (4): without a runtime project the extension nature makes a project dependent. */
    @Test
    public void extensionNatureIsDependentWithoutARuntimeProjectAndWithoutABaseInTheManifest() throws Exception
    {
        IProject extension = projectWithManifest("Manifest-Version: 1.0\nRuntime-Version: 8.3.27\n"); //$NON-NLS-1$
        when(extension.isAccessible()).thenReturn(true);
        when(extension.hasNature("com._1c.g5.v8.dt.core.V8ExtensionNature")).thenReturn(true); //$NON-NLS-1$

        assertTrue(ExtensionOriginUtils.isDependentProject(extension, null));
        assertFalse(ExtensionOriginUtils.isExternalObjectsProject(extension, (IV8Project)null));
    }

    @Test
    public void externalObjectsNatureIsDependentWithoutARuntimeProject() throws Exception
    {
        IProject external = projectWithManifest("Manifest-Version: 1.0\nRuntime-Version: 8.3.27\n"); //$NON-NLS-1$
        when(external.isAccessible()).thenReturn(true);
        when(external.hasNature("com._1c.g5.v8.dt.core.V8ExternalObjectsNature")).thenReturn(true); //$NON-NLS-1$

        assertTrue(ExtensionOriginUtils.isDependentProject(external, null));
        assertTrue(ExtensionOriginUtils.isExternalObjectsProject(external, (IV8Project)null));
    }

    @Test
    public void aProjectWithoutADependentNatureOrBaseIsAnOrdinaryConfiguration() throws Exception
    {
        IProject configuration = projectWithManifest("Manifest-Version: 1.0\nRuntime-Version: 8.3.27\n"); //$NON-NLS-1$
        when(configuration.isAccessible()).thenReturn(true);

        assertFalse(ExtensionOriginUtils.isDependentProject(configuration, null));
        assertFalse(ExtensionOriginUtils.isExternalObjectsProject(configuration, (IV8Project)null));
    }

    /** Codex P2 on #1074: the external-objects classification survives a missing runtime project. */
    @Test
    public void externalObjectsProjectIsRecognisedByItsNatureWithoutARuntimeProject() throws Exception
    {
        IProject external = mock(IProject.class);
        when(external.isAccessible()).thenReturn(true);
        when(external.hasNature("com._1c.g5.v8.dt.core.V8ExternalObjectsNature")).thenReturn(true); //$NON-NLS-1$
        IProject extension = mock(IProject.class);
        when(extension.isAccessible()).thenReturn(true);
        when(extension.hasNature("com._1c.g5.v8.dt.core.V8ExternalObjectsNature")).thenReturn(false); //$NON-NLS-1$

        assertTrue(ExtensionOriginUtils.isExternalObjectsProject(external, null));
        assertFalse(ExtensionOriginUtils.isExternalObjectsProject(extension, null));
        assertFalse(ExtensionOriginUtils.isExternalObjectsProject(null, null));
    }

    /** Codex round 2 on #1074: a throwing runtime lookup is "runtime unavailable" - classify by the nature. */
    @Test
    public void aThrowingRuntimeLookupFallsBackToTheNature() throws Exception
    {
        String nature = "com._1c.g5.v8.dt.core.V8ExternalObjectsNature"; //$NON-NLS-1$
        IProject external = mock(IProject.class);
        when(external.isAccessible()).thenReturn(true);
        when(external.hasNature(nature)).thenReturn(true);
        IProject extension = mock(IProject.class);
        when(extension.isAccessible()).thenReturn(true);
        when(extension.hasNature(nature)).thenReturn(false);

        assertTrue(ExtensionOriginUtils.classifyExternalObjects(external, ExtensionOriginUtilsTest::failingLookup));
        assertFalse(ExtensionOriginUtils.classifyExternalObjects(extension, ExtensionOriginUtilsTest::failingLookup));
    }

    /** Codex round 2 on #1074: neither runtime nor nature readable - fail closed (not an extension to redirect). */
    @Test
    public void anUnreadableKindFailsClosedAsExternalObjects() throws Exception
    {
        IProject project = mock(IProject.class);
        when(project.isAccessible()).thenReturn(true);
        when(project.getName()).thenReturn("Broken"); //$NON-NLS-1$
        when(project.hasNature("com._1c.g5.v8.dt.core.V8ExternalObjectsNature")) //$NON-NLS-1$
            .thenThrow(new org.eclipse.core.runtime.CoreException(org.eclipse.core.runtime.Status.CANCEL_STATUS));

        assertTrue(ExtensionOriginUtils.classifyExternalObjects(project, ExtensionOriginUtilsTest::failingLookup));
        assertTrue(ExtensionOriginUtils.isExternalObjectsProject(project, (IV8Project)null));
    }

    /** Codex round 5 on #1074: unreadable natures, no runtime project - unknown, and dependent (fail closed). */
    @Test
    public void unreadableNaturesWithoutARuntimeProjectFailClosedAsDependent() throws Exception
    {
        IProject project = projectWithManifest("Manifest-Version: 1.0\nRuntime-Version: 8.3.27\n"); //$NON-NLS-1$
        when(project.isAccessible()).thenReturn(true);
        when(project.getName()).thenReturn("Broken"); //$NON-NLS-1$
        when(project.hasNature(org.mockito.ArgumentMatchers.anyString()))
            .thenThrow(new org.eclipse.core.runtime.CoreException(org.eclipse.core.runtime.Status.CANCEL_STATUS));

        assertTrue(ExtensionOriginUtils.isDependentProject(project, null));
        assertTrue(ExtensionOriginUtils.isClassificationUnknown(project, null));
    }

    @Test
    public void aReadableProjectOrALoadedRuntimeProjectIsNeverUnclassifiable() throws Exception
    {
        IProject configuration = projectWithManifest("Manifest-Version: 1.0\nRuntime-Version: 8.3.27\n"); //$NON-NLS-1$
        when(configuration.isAccessible()).thenReturn(true);
        IProject broken = mock(IProject.class);
        when(broken.isAccessible()).thenReturn(true);
        when(broken.hasNature(org.mockito.ArgumentMatchers.anyString()))
            .thenThrow(new org.eclipse.core.runtime.CoreException(org.eclipse.core.runtime.Status.CANCEL_STATUS));

        assertFalse(ExtensionOriginUtils.isClassificationUnknown(configuration, null));
        assertFalse(ExtensionOriginUtils.isClassificationUnknown(broken, mock(IV8Project.class)));
        assertFalse(ExtensionOriginUtils.isClassificationUnknown(null, null));
    }

    private static IV8Project failingLookup()
    {
        throw new IllegalStateException("runtime restarting"); //$NON-NLS-1$
    }

    @Test
    public void loadedProjectIsClassifiedByItsRuntimeProjectNotItsNature() throws Exception
    {
        IProject project = mock(IProject.class);
        when(project.isAccessible()).thenReturn(true);
        when(project.hasNature("com._1c.g5.v8.dt.core.V8ExternalObjectsNature")).thenReturn(true); //$NON-NLS-1$

        assertFalse(ExtensionOriginUtils.isExternalObjectsProject(project, mock(IExtensionProject.class)));
        assertTrue(ExtensionOriginUtils.isExternalObjectsProject(project, mock(IExternalObjectProject.class)));
    }

    @Test
    public void extensionScopeIdentifiesTheOtherProject()
    {
        assertEquals("**Extension scope:** Local modules only. For adopted objects, also read the base project 'Base'.\n\n",
            ExtensionOriginUtils.extensionScope("Local modules", "Base"));
        assertEquals("**Extension scope:** Local modules only. For adopted objects, also read the base project.\n\n",
            ExtensionOriginUtils.extensionScope("Local modules", null));
    }
}
