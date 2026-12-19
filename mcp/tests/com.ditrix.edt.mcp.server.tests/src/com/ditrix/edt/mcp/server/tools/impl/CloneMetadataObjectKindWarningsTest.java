/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneProblems;
import com.ditrix.edt.mcp.server.tools.metadata.clone.ClonePreview;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneProjects;
import java.util.List;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.Path;
import org.junit.Test;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupport;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.Constant;
import com._1c.g5.v8.dt.metadata.mdclass.FunctionalOption;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.ScheduledJob;
import com.ditrix.edt.mcp.server.utils.MetadataCloneFilesFixture;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;

/** Issue #933: a kind-specific consequence reaches the preview/apply warning the caller reads. */
public class CloneMetadataObjectKindWarningsTest
{
    @Test
    public void enabledScheduledJobWarningReachesTheToolWarning() throws Exception
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        ScheduledJob job = MdClassFactory.eINSTANCE.createScheduledJob();
        job.setName("Nightly");
        job.setMethodName("CommonModule.Calc.Add");
        job.setUse(true);
        config.getScheduledJobs().add(job);
        IProjectFileSystemSupport fs = mock(IProjectFileSystemSupport.class);
        IFile file = MetadataCloneFilesFixture.file("Nightly/Nightly.mdo", true, "<ScheduledJob/>");
        IFolder folder = mock(IFolder.class);
        IFolder collection = mock(IFolder.class);
        when(fs.getFile(job)).thenReturn(file);
        when(file.getParent()).thenReturn(folder);
        when(folder.getProjectRelativePath()).thenReturn(new Path("src/Catalogs/Nightly"));
        when(folder.getParent()).thenReturn(collection);
        when(collection.getFolder(any(org.eclipse.core.runtime.IPath.class))).thenReturn(mock(IFolder.class));

        MetadataClonePlan plan = MetadataClonePlan.capture(new MetadataClonePlan.Origin(mock(IProject.class),
            mock(IBmModel.class), config, job, fs), "NightlyCopy", List.of(), false);
        assertEquals(MetadataClonePlan.kindWarningsFor(job), plan.kindWarnings);
        String warning = ClonePreview.withKindWarnings("Base warning.", plan);
        assertTrue(warning, warning.startsWith("Base warning. "));
        assertTrue(warning, warning.contains("both jobs will run the same method"));

        job.setUse(false);
        MetadataClonePlan quiet = MetadataClonePlan.capture(new MetadataClonePlan.Origin(mock(IProject.class),
            mock(IBmModel.class), config, job, fs), "NightlyCopy", List.of(), false);
        assertEquals("Base warning.", ClonePreview.withKindWarnings("Base warning.", quiet));
    }

    /** Issue #1057: a same-project clone of an option with storage and content carries the shared-storage warning. */
    @Test
    public void functionalOptionWarningReachesTheToolWarning() throws Exception
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        FunctionalOption option = MdClassFactory.eINSTANCE.createFunctionalOption();
        option.setName("Premium");
        config.getFunctionalOptions().add(option);
        Constant flag = MdClassFactory.eINSTANCE.createConstant();
        flag.setName("Flag");
        config.getConstants().add(flag);
        option.setLocation(flag);
        IProjectFileSystemSupport fs = mock(IProjectFileSystemSupport.class);
        IFile file = MetadataCloneFilesFixture.file("Premium/Premium.mdo", true, "<FunctionalOption/>");
        IFolder folder = mock(IFolder.class);
        IFolder collection = mock(IFolder.class);
        when(fs.getFile(option)).thenReturn(file);
        when(file.getParent()).thenReturn(folder);
        when(folder.getProjectRelativePath()).thenReturn(new Path("src/Catalogs/Premium"));
        when(folder.getParent()).thenReturn(collection);
        when(collection.getFolder(any(org.eclipse.core.runtime.IPath.class))).thenReturn(mock(IFolder.class));

        MetadataClonePlan plan = MetadataClonePlan.capture(new MetadataClonePlan.Origin(mock(IProject.class),
            mock(IBmModel.class), config, option, fs), "PremiumCopy", List.of(), false);
        assertEquals(1, plan.kindWarnings.size());
        String warning = ClonePreview.withKindWarnings("Base warning.", plan);
        assertTrue(warning, warning.startsWith("Base warning. "));
        assertTrue(warning, warning.contains("location Constant.Flag"));
        assertTrue(warning, warning.contains("both options read the same storage"));
    }

    /**
     * Codex review of #1090: a clone of a FunctionalOption in the same project is checked on the name EDT generates
     * when newName is omitted, and an extension's base configuration is looked at too, before anything is written.
     */
    @Test
    public void captureChecksTheGeneratedNameAndTheBaseOfAFunctionalOptionClone() throws Exception
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        FunctionalOption option = MdClassFactory.eINSTANCE.createFunctionalOption();
        option.setName("Premium");
        config.getFunctionalOptions().add(option);
        IProjectFileSystemSupport fs = mock(IProjectFileSystemSupport.class);
        IFile file = MetadataCloneFilesFixture.file("Premium/Premium.mdo", true, "<FunctionalOption/>");
        IFolder folder = mock(IFolder.class);
        IFolder collection = mock(IFolder.class);
        when(fs.getFile(option)).thenReturn(file);
        when(file.getParent()).thenReturn(folder);
        when(folder.getProjectRelativePath()).thenReturn(new Path("src/Catalogs/Premium"));
        when(folder.getParent()).thenReturn(collection);
        when(collection.getFolder(any(org.eclipse.core.runtime.IPath.class))).thenReturn(mock(IFolder.class));
        Configuration base = MdClassFactory.eINSTANCE.createConfiguration();
        com._1c.g5.v8.dt.metadata.mdclass.SessionParameter inherited = MdClassFactory.eINSTANCE.createSessionParameter();
        inherited.setName("Premium1");
        base.getSessionParameters().add(inherited);

        // EDT would name the clone Premium1, a session parameter that only the base configuration has.
        try
        {
            MetadataClonePlan.capture(new MetadataClonePlan.Origin(mock(IProject.class), mock(IBmModel.class), config,
                option, fs), null, List.of(), false, true, base, "Main");
            fail("The generated name repeats an inherited session parameter");
        }
        catch (MetadataClonePlan.Refusal expected)
        {
            assertTrue(expected.getMessage(), expected.getMessage().contains("SessionParameter.Premium1"));
            assertTrue(expected.getMessage(), expected.getMessage().contains("the base configuration"));
        }
        // The same parameter in the project itself is found without a base.
        config.getSessionParameters().add(inherited);
        try
        {
            MetadataClonePlan.capture(new MetadataClonePlan.Origin(mock(IProject.class), mock(IBmModel.class), config,
                option, fs), null, List.of(), false);
            fail("The generated name repeats a session parameter of the project");
        }
        catch (MetadataClonePlan.Refusal expected)
        {
            assertTrue(expected.getMessage(), expected.getMessage().contains("the name EDT would pick"));
        }
        // An explicit free newName passes with the base too.
        assertNotNull(MetadataClonePlan.capture(new MetadataClonePlan.Origin(mock(IProject.class), mock(IBmModel.class),
            config, option, fs), "Premium9", List.of(), false, true, base, "Main"));
    }

    /**
     * Codex review of #1090 (round 2): a clone of ANY kind inside an extension reads the base configuration, because
     * the clone's name is checked against what the extension inherits; a configuration project reads nothing.
     */
    @Test
    public void aCloneInsideAnExtensionReadsTheBaseConfigurationWhateverTheKind()
    {
        Configuration base = MdClassFactory.eINSTANCE.createConfiguration();
        com._1c.g5.v8.bm.core.IBmTransaction tx = mock(com._1c.g5.v8.bm.core.IBmTransaction.class);
        when(tx.getObjectByUri(com._1c.g5.v8.bm.core.BmUriUtil.createTopBmObjectUri("BaseNs", "Configuration")))
            .thenReturn((com._1c.g5.v8.bm.core.IBmObject)base);
        assertSame(base, CloneProjects.baseOf(tx, true, "BaseNs", "Main", "Ext"));

        com._1c.g5.v8.bm.core.IBmTransaction untouched = mock(com._1c.g5.v8.bm.core.IBmTransaction.class);
        assertNull("A configuration project has no base", CloneProjects.baseOf(untouched, false, "BaseNs",
            "Main", "Main"));
        try
        {
            CloneProjects.baseOf(untouched, true, null, "Main", "Ext");
            fail("Without the base the inherited names cannot be checked");
        }
        catch (MetadataClonePlan.Refusal expected)
        {
            String message = expected.getMessage();
            assertTrue(message, message.contains("Extension 'Ext' has no loaded base configuration project"));
            assertTrue(message, message.contains("list_projects"));
        }
        verifyZeroInteractions(untouched);
    }

    /** The base of a source extension matters only when it is the destination or the destination's base. */
    @Test
    public void theBaseOfASourceExtensionIsKnownWhenItIsAProjectOfTheClone()
    {
        IProject destination = mock(IProject.class);
        IProject destinationBase = mock(IProject.class);
        IProject other = mock(IProject.class);
        assertEquals("The source extends the destination configuration", "DstNs",
            CloneProjects.sourceBaseNamespace(destination, destination, "DstNs", null, null));
        assertEquals("The source and the destination extend one configuration", "BaseNs",
            CloneProjects.sourceBaseNamespace(destinationBase, destination, "DstNs", destinationBase,
                "BaseNs"));
        assertNull("The source extends some other configuration",
            CloneProjects.sourceBaseNamespace(other, destination, "DstNs", destinationBase, "BaseNs"));
        assertNull(CloneProjects.sourceBaseNamespace(other, destination, "DstNs", null, null));
        assertNull("The source is not an extension",
            CloneProjects.sourceBaseNamespace(null, destination, "DstNs", destinationBase, "BaseNs"));
    }

    /** Review #940: a partial apply may leave the clone in place, so its kind warning must survive. */
    @Test
    public void partialApplyAfterCommitKeepsTheApplyWarning()
    {
        String warning = "Texts are preserved. ScheduledJob.Nightly is enabled (use=true) ... both jobs will run "
            + "the same method.";
        com.google.gson.JsonObject applied = new com.google.gson.JsonObject();
        applied.addProperty("success", true);
        applied.addProperty("action", "cloned");
        applied.addProperty("fqn", "ScheduledJob.NightlyCopy");
        applied.addProperty("warning", warning);
        String partial = new CloneMetadataObjectTool().refreshAfterExportAwait(
            java.util.Map.of("projectName", "NoProject"), applied.toString(), false);
        com.google.gson.JsonObject response = com.google.gson.JsonParser.parseString(partial).getAsJsonObject();
        assertFalse(partial, response.get("success").getAsBoolean());
        assertTrue(partial, response.get("mutationOutcomeUnknown").getAsBoolean());
        assertEquals(partial, warning, response.get("warning").getAsString());

        String direct = CloneProblems.partial("ScheduledJob.NightlyCopy", "export refused.", warning);
        assertEquals(warning, com.google.gson.JsonParser.parseString(direct).getAsJsonObject()
            .get("warning").getAsString());
        assertFalse(CloneProblems.partial("Catalog.Copy", "export refused.").contains("\"warning\""));
    }

    @Test
    public void kindRefusalIsNotPresentedAsAStaleSource()
    {
        RuntimeException wrapped = new IllegalStateException("BM read failed",
            new MetadataClonePlan.Refusal("CommonModule.Globals is global (global=true): refused."));
        String refusal = ClonePreview.previewError("CommonModule.Globals", wrapped);
        assertTrue(refusal, refusal.contains("global=true"));
        assertFalse(refusal, refusal.contains("resync_to_disk"));
        assertFalse(refusal, refusal.contains("BM read failed"));

        String stale = ClonePreview.previewError("Catalog.Source",
            new IllegalStateException("Cannot read 'src/Catalogs/Source/Source.mdo'."));
        assertTrue(stale, stale.contains("resync_to_disk"));
        assertTrue(stale, stale.contains("Source.mdo"));
    }
}
