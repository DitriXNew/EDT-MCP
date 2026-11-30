/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.ditrix.edt.mcp.server.utils.ExistingProjectFolder.Kind;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils.DeclaredBaseProject;

/** Reading a project folder from disk before it is registered in the workspace. */
public class ExistingProjectFolderTest
{
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void testExtensionWithBase() throws Exception
    {
        Path folder = write(ProjectImportValidation.NATURE_EXTENSION,
            "Runtime-Version: 8.5.1\nBase-Project: Trade\n");
        ExistingProjectFolder.Inspection inspection = ExistingProjectFolder.inspect(folder);
        assertNull(inspection.error());
        assertEquals("Fixture", inspection.folder().name());
        assertEquals(Kind.EXTENSION, inspection.folder().kind());
        assertEquals("Trade", inspection.folder().baseProject());
        assertEquals(folder, inspection.folder().path());
    }

    @Test
    public void testConfigurationDeclaresNoBase() throws Exception
    {
        ExistingProjectFolder found = ExistingProjectFolder.inspect(
            write(ProjectImportValidation.NATURE_CONFIGURATION, "Runtime-Version: 8.5.1\n")).folder();
        assertEquals(Kind.CONFIGURATION, found.kind());
        assertNull(found.baseProject());
        assertEquals("configuration", found.kind().label());
        assertEquals("8.5.1", found.runtimeVersion());
    }

    @Test
    public void testExternalObjectsKind() throws Exception
    {
        ExistingProjectFolder found = ExistingProjectFolder.inspect(
            write(ProjectImportValidation.NATURE_EXTERNAL_OBJECTS, "Runtime-Version: 8.5.1\n")).folder();
        assertEquals(Kind.EXTERNAL_OBJECTS, found.kind());
        assertEquals("external objects", found.kind().label());
    }

    @Test
    public void testDoctypeInDescriptorIsRefused() throws Exception
    {
        Path folder = write(ProjectImportValidation.NATURE_EXTENSION, "Runtime-Version: 8.5.1\n");
        Files.writeString(folder.resolve(".project"),
            "<!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><projectDescription><name>&e;</name>"
                + "</projectDescription>", StandardCharsets.UTF_8);
        String error = ExistingProjectFolder.inspect(folder).error();
        assertTrue(error, error.contains("cannot be read as XML"));
    }

    @Test
    public void testManifestHelpers() throws Exception
    {
        Path complete = temporary.newFile("complete.pmf").toPath();
        Files.writeString(complete, "Manifest-Version: 1.0\nRuntime-Version: 8.5.1\nBase-Project:  Trade \n",
            StandardCharsets.UTF_8);
        Map<String, String> headers = ExtensionOriginUtils.readManifestHeaders(complete);
        assertEquals(DeclaredBaseProject.DECLARED, ExtensionOriginUtils.classifyManifest(headers));
        assertEquals("Trade", ExtensionOriginUtils.declaredBaseProjectName(headers));

        Path unlinked = temporary.newFile("unlinked.pmf").toPath();
        Files.writeString(unlinked, "Manifest-Version: 1.0\nRuntime-Version: 8.5.1\n", StandardCharsets.UTF_8);
        Map<String, String> plain = ExtensionOriginUtils.readManifestHeaders(unlinked);
        assertEquals(DeclaredBaseProject.NONE, ExtensionOriginUtils.classifyManifest(plain));
        assertNull(ExtensionOriginUtils.declaredBaseProjectName(plain));

        assertEquals(DeclaredBaseProject.UNREADABLE, ExtensionOriginUtils.classifyManifest(null));
        assertNull("a missing file reads as no headers",
            ExtensionOriginUtils.readManifestHeaders(temporary.getRoot().toPath().resolve("absent.pmf")));
    }

    @Test
    public void testSameInputsDetectsChangedNaturesAndManifest() throws Exception
    {
        Path folder = write(ProjectImportValidation.NATURE_EXTENSION, "Runtime-Version: 8.5.1\nBase-Project: Trade\n");
        ExistingProjectFolder before = ExistingProjectFolder.inspect(folder).folder();
        assertTrue(before.sameInputs(ExistingProjectFolder.inspect(folder).folder()));

        Files.writeString(folder.resolve("DT-INF/PROJECT.PMF"),
            "Manifest-Version: 1.0\nRuntime-Version: 9.9.9\nBase-Project: Trade\n", StandardCharsets.UTF_8);
        assertFalse("runtime changed", before.sameInputs(ExistingProjectFolder.inspect(folder).folder()));

        Files.writeString(folder.resolve("DT-INF/PROJECT.PMF"),
            "Manifest-Version: 1.0\nRuntime-Version: 8.5.1\nBase-Project: Other\n", StandardCharsets.UTF_8);
        assertFalse("base changed", before.sameInputs(ExistingProjectFolder.inspect(folder).folder()));

        Files.writeString(folder.resolve("DT-INF/PROJECT.PMF"),
            "Manifest-Version: 1.0\nRuntime-Version: 8.5.1\nBase-Project: Trade\n", StandardCharsets.UTF_8);
        Files.writeString(folder.resolve(".project"),
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?><projectDescription><name>Fixture</name><natures>"
                + "<nature>" + ProjectImportValidation.NATURE_CONFIGURATION + "</nature>"
                + "</natures></projectDescription>", StandardCharsets.UTF_8);
        assertFalse("kind changed", before.sameInputs(ExistingProjectFolder.inspect(folder).folder()));
    }

    @Test
    public void testSameInputsDetectsAnAddedAncillaryNature() throws Exception
    {
        Path folder = write(ProjectImportValidation.NATURE_EXTENSION, "Runtime-Version: 8.5.1\nBase-Project: Trade\n");
        ExistingProjectFolder before = ExistingProjectFolder.inspect(folder).folder();

        Files.writeString(folder.resolve(".project"),
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?><projectDescription><name>Fixture</name><natures>"
                + "<nature>org.eclipse.xtext.ui.shared.xtextNature</nature><nature>"
                + ProjectImportValidation.NATURE_EXTENSION + "</nature><nature>org.example.ancillary</nature>"
                + "</natures></projectDescription>", StandardCharsets.UTF_8);
        ExistingProjectFolder after = ExistingProjectFolder.inspect(folder).folder();

        assertEquals("the recognized kind is unchanged", before.kind(), after.kind());
        assertFalse("but the nature set differs", before.sameInputs(after));
    }

    private Path write(String nature, String manifestBody) throws Exception
    {
        Path folder = temporary.newFolder().toPath();
        Files.createDirectories(folder.resolve("DT-INF"));
        Files.writeString(folder.resolve(".project"),
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?><projectDescription><name>Fixture</name><natures>"
                + "<nature>org.eclipse.xtext.ui.shared.xtextNature</nature><nature>" + nature + "</nature>"
                + "</natures></projectDescription>", StandardCharsets.UTF_8);
        Files.writeString(folder.resolve("DT-INF/PROJECT.PMF"), "Manifest-Version: 1.0\n" + manifestBody,
            StandardCharsets.UTF_8);
        return folder;
    }
}
