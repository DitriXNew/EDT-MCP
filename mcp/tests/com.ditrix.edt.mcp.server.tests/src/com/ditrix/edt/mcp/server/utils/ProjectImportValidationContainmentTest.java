// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** {@link ProjectImportValidation}: the hints of a refused XML import do not look past the Allowed roots. */
public class ProjectImportValidationContainmentTest
{
    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    @After
    public void restoreEnvironment()
    {
        AllowedRoots.environment = System::getenv;
        AllowedRoots.anyPath = () -> com.ditrix.edt.mcp.server.host.HostKind.current()
            == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS;
    }

    @Test
    public void linksThatLeadOutOfTheRootsAreLeftOutOfTheHint() throws Exception
    {
        Path root = temporary.newFolder("root").toPath();
        Path outside = temporary.newFolder("outside").toPath();
        Path dump = Files.createDirectories(root.resolve("dump"));
        Files.createDirectories(dump.resolve("Sales"));
        Files.writeString(dump.resolve("Sales/Configuration.xml"), "<MetaDataObject/>", StandardCharsets.UTF_8);
        Files.createDirectories(outside.resolve("config"));
        Files.writeString(outside.resolve("config/Configuration.xml"), "<MetaDataObject/>", StandardCharsets.UTF_8);
        Files.createDirectories(outside.resolve("processors"));
        Files.writeString(outside.resolve("processors/Proc.xml"), "<MetaDataObject/>", StandardCharsets.UTF_8);
        Junctions.link(dump.resolve("Linked"), outside.resolve("config"));
        Junctions.link(dump.resolve("ExternalDataProcessors"), outside.resolve("processors"));
        AllowedRoots.anyPath = () -> false;

        AllowedRoots.environment = name -> AllowedRoots.ENV.equals(name) ? "r=" + root : null;
        String refusal = ProjectImportValidation.validateXmlDump(dump, null, null, new AtomicReference<>());
        assertTrue(refusal, refusal.contains("Subdirectories with a Configuration.xml: Sales."));
        assertFalse(refusal, refusal.contains("Linked"));
        assertFalse(refusal, refusal.contains("one level down"));

        // Control: with the link targets inside a root, the same links are named.
        AllowedRoots.environment = name -> AllowedRoots.ENV.equals(name) ? "r=" + temporary.getRoot().toPath() : null;
        String contained = ProjectImportValidation.validateXmlDump(dump, null, null, new AtomicReference<>());
        assertTrue(contained, contained.contains("Subdirectories with a Configuration.xml: Linked, Sales."));
        assertTrue(contained, contained.contains("pass importPath with /ExternalDataProcessors."));
    }
}
