/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.SecretScrubber;

/**
 * {@link DesignerOutputParser}, {@link SecretScrubber} and {@link ObjectListFile}: English messages only, anything
 * cut off or unknown is {@link DesignerOutcome.Status#UNKNOWN}, never success; credentials never survive.
 */
public class DesignerOutputParserTest
{
    private static final String CATALOG_RU = "Справочник"; //$NON-NLS-1$

    private static final SecretScrubber NONE = new SecretScrubber(List.of());

    private static DesignerOutcome parse(int exitCode, String log)
    {
        return DesignerOutputParser.parse(exitCode, false, log, false, "", NONE); //$NON-NLS-1$
    }

    @Test
    public void emptyLogWithExitZeroSucceeds()
    {
        DesignerOutcome outcome = parse(0, "﻿\r\n"); //$NON-NLS-1$
        assertEquals(DesignerOutcome.Status.SUCCEEDED, outcome.status());
        assertEquals(List.of(), outcome.unrecognizedLines());
    }

    @Test
    public void partialLockNamesEachRefusedObjectAndItsOwner()
    {
        // F3: the free objects are locked although the command fails; the refused ones are named per line.
        DesignerOutcome outcome = parse(1, "Object is locked for editing by another user: " + CATALOG_RU //$NON-NLS-1$
            + ".Справочник1 (admin)\r\n" //$NON-NLS-1$
            + "Object is locked for editing by another user: Document.Order (Ivan (dev))\n"); //$NON-NLS-1$
        assertEquals(DesignerOutcome.Status.FAILED, outcome.status());
        assertEquals(2, outcome.lockedByOthers().size());
        DesignerOutcome.LockedObject first = outcome.lockedByOthers().get(0);
        assertEquals(CATALOG_RU + ".Справочник1", first.name()); //$NON-NLS-1$
        assertEquals("Catalog.Справочник1", first.canonicalFqn()); //$NON-NLS-1$
        assertEquals("admin", first.owner()); //$NON-NLS-1$
        assertEquals("Document.Order", outcome.lockedByOthers().get(1).name()); //$NON-NLS-1$
        assertEquals("Ivan (dev)", outcome.lockedByOthers().get(1).owner()); //$NON-NLS-1$
    }

    @Test
    public void notChangedIsRecognized()
    {
        DesignerOutcome failed = parse(1, "Object is not changed"); //$NON-NLS-1$
        assertEquals(DesignerOutcome.Status.FAILED, failed.status());
        assertTrue(failed.objectNotChanged());
        DesignerOutcome succeeded = parse(0, "Object is not changed: Catalog.Products"); //$NON-NLS-1$
        assertEquals(DesignerOutcome.Status.SUCCEEDED, succeeded.status());
        assertTrue(succeeded.objectNotChanged());
    }

    @Test
    public void infobaseOpenInDesignerIsRecognized()
    {
        // F19: an open Designer blocks the batch launch.
        DesignerOutcome outcome = parse(1, "Error locking infobase for configuration"); //$NON-NLS-1$
        assertEquals(DesignerOutcome.Status.FAILED, outcome.status());
        assertTrue(outcome.infobaseBusy());
    }

    @Test
    public void unknownOrCutOutputIsNeverSuccess()
    {
        assertEquals(DesignerOutcome.Status.UNKNOWN, parse(0, "Something new happened").status()); //$NON-NLS-1$
        // A Russian message is not parsed: every launch runs with /L en.
        assertEquals(DesignerOutcome.Status.UNKNOWN,
            parse(1, "Объект захвачен").status()); //$NON-NLS-1$
        assertEquals(DesignerOutcome.Status.UNKNOWN, parse(1, "").status()); //$NON-NLS-1$
        assertEquals(DesignerOutcome.Status.UNKNOWN, parse(0, null).status());
        assertEquals(DesignerOutcome.Status.UNKNOWN,
            DesignerOutputParser.parse(0, false, "", true, "", NONE).status()); //$NON-NLS-1$ //$NON-NLS-2$
        DesignerOutcome timedOut = DesignerOutputParser.parse(-1, true, "", false, "", NONE); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(DesignerOutcome.Status.UNKNOWN, timedOut.status());
        // A known failure line beside exit code 0 contradicts it.
        assertEquals(DesignerOutcome.Status.UNKNOWN, parse(0, "Error locking infobase for configuration").status()); //$NON-NLS-1$
        // A known failure beside an unknown line: what else happened is not known.
        assertEquals(DesignerOutcome.Status.UNKNOWN,
            parse(1, "Error locking infobase for configuration\nUnexpected").status()); //$NON-NLS-1$
    }

    @Test
    public void knownMessagesMatchWholeLinesOnly()
    {
        // A known message inside a longer line is an unknown line, never success.
        DesignerOutcome embedded = parse(0, "Error: commit of Catalog.A. Object is not changed because the update failed"); //$NON-NLS-1$
        assertEquals(DesignerOutcome.Status.UNKNOWN, embedded.status());
        assertFalse(embedded.objectNotChanged());
        assertEquals(DesignerOutcome.Status.UNKNOWN,
            parse(1, "Warning: Error locking infobase for configuration was ignored").status()); //$NON-NLS-1$
        assertEquals(DesignerOutcome.Status.UNKNOWN, parse(1,
            "Not reported: Object is locked for editing by another user: Catalog.A (admin)").status()); //$NON-NLS-1$
        // Trailing punctuation and whitespace are allowed.
        DesignerOutcome dotted = parse(0, "  Object is not changed.  "); //$NON-NLS-1$
        assertEquals(DesignerOutcome.Status.SUCCEEDED, dotted.status());
        assertTrue(dotted.objectNotChanged());
        assertTrue(parse(1, "Error locking infobase for configuration.").infobaseBusy()); //$NON-NLS-1$
        assertEquals(1, parse(1, "Object is locked for editing by another user: Catalog.A (admin).") //$NON-NLS-1$
            .lockedByOthers().size());
    }

    @Test
    public void processOutputIsParsedToo()
    {
        DesignerOutcome outcome = DesignerOutputParser.parse(0, false, "", false, "stray stdout\n", NONE); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(DesignerOutcome.Status.UNKNOWN, outcome.status());
        assertEquals(List.of("stray stdout"), outcome.unrecognizedLines()); //$NON-NLS-1$
    }

    @Test
    public void unknownLinesAreCapped()
    {
        String log = "x\n".repeat(DesignerOutputParser.MAX_LINES + 10); //$NON-NLS-1$
        DesignerOutcome outcome = parse(0, log);
        assertEquals(DesignerOutputParser.MAX_LINES, outcome.unrecognizedLines().size());
        assertTrue(outcome.reason(), outcome.reason().contains(String.valueOf(DesignerOutputParser.MAX_LINES + 10)));
    }

    @Test
    public void scrubberRemovesSecretsInEverySpelling()
    {
        SecretScrubber scrubber = new SecretScrubber(List.of("\\\\srv\\Repo", "RepoUser", "p\"w d")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String text = scrubber.scrub("at //srv/repo as repouser with p\"\"w d and p\"w d"); //$NON-NLS-1$
        assertFalse(text, text.toLowerCase(java.util.Locale.ROOT).contains("srv")); //$NON-NLS-1$
        assertFalse(text, text.toLowerCase(java.util.Locale.ROOT).contains("repouser")); //$NON-NLS-1$
        assertFalse(text, text.contains("w d")); //$NON-NLS-1$
        // An echoed credential switch loses its value whatever it is.
        assertEquals("/ConfigurationRepositoryP " + SecretScrubber.MARKER + " /N " + SecretScrubber.MARKER, //$NON-NLS-1$ //$NON-NLS-2$
            new SecretScrubber(List.of()).scrub("/ConfigurationRepositoryP \"other one\" /N someone")); //$NON-NLS-1$
        // A one-character secret withholds the whole text.
        assertEquals(SecretScrubber.WITHHELD, new SecretScrubber(List.of("7")).scrub("version 7")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("version 8", new SecretScrubber(List.of("7", "")).scrub("version 8")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(null, scrubber.scrub(null));
    }

    @Test
    public void lockedOwnerIsScrubbed()
    {
        SecretScrubber scrubber = new SecretScrubber(List.of("ourUser")); //$NON-NLS-1$
        DesignerOutcome outcome = DesignerOutputParser.parse(1, false,
            "Object is locked for editing by another user: Catalog.A (ourUser)", false, "", scrubber); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(SecretScrubber.MARKER, outcome.lockedByOthers().get(0).owner());
    }

    @Test
    public void paddedSecretAtALineBoundaryIsScrubbedBeforeTheLineIsStripped()
    {
        SecretScrubber scrubber = new SecretScrubber(List.of("padded-password ")); //$NON-NLS-1$
        DesignerOutcome outcome = DesignerOutputParser.parse(0, false, "Credentials: padded-password \n", false, //$NON-NLS-1$
            "\t padded-password\r\n", scrubber); //$NON-NLS-1$
        assertEquals(2, outcome.unrecognizedLines().size());
        for (String line : outcome.unrecognizedLines())
        {
            assertFalse(line, line.contains("padded-password")); //$NON-NLS-1$
        }
        assertEquals("Credentials: " + SecretScrubber.MARKER, outcome.unrecognizedLines().get(0)); //$NON-NLS-1$
    }

    @Test
    public void objectListIsCanonicalEnglishWithRootWithoutChildren()
    {
        List<String> canonical = ObjectListFile.canonical(List.of(CATALOG_RU + ".Товары", //$NON-NLS-1$
            "Catalogs.Products", "Catalog.Products", //$NON-NLS-1$ //$NON-NLS-2$
            "Конфигурация")); //$NON-NLS-1$
        assertEquals(List.of("Catalog.Товары", "Catalog.Products", "Configuration"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            canonical);
        byte[] bytes = ObjectListFile.content(canonical, true);
        assertEquals((byte)0xEF, bytes[0]);
        assertEquals((byte)0xBB, bytes[1]);
        assertEquals((byte)0xBF, bytes[2]);
        String xml = new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
        assertTrue(xml, xml.contains("<Object fullName=\"Catalog.Products\" includeChildObjects=\"true\"/>")); //$NON-NLS-1$
        assertTrue(xml, xml.contains("<Configuration includeChildObjects=\"false\"/>")); //$NON-NLS-1$
    }

    @Test
    public void badObjectAddressesAreRefused()
    {
        assertThrows(IllegalArgumentException.class, () -> ObjectListFile.canonical(List.of()));
        assertThrows(IllegalArgumentException.class, () -> ObjectListFile.canonical(null));
        assertThrows(IllegalArgumentException.class, () -> ObjectListFile.canonical(List.of("Products"))); //$NON-NLS-1$
        assertThrows(IllegalArgumentException.class, () -> ObjectListFile.canonical(List.of("NoSuchType.X"))); //$NON-NLS-1$
        assertThrows(IllegalArgumentException.class,
            () -> ObjectListFile.canonical(List.of("Catalog.Products.Attribute.Code"))); //$NON-NLS-1$
        assertThrows(IllegalArgumentException.class, () -> DesignerCommand.of(RepositoryOperation.REPORT)
            .objects(List.of("Catalog.Products"))); //$NON-NLS-1$
    }

    @Test
    public void objectAddressWithCharacterIllegalInXmlIsRefused()
    {
        for (String bad : List.of("Catalog.A\u0001B", "Catalog.A\uFFFEB", "Catalog.A\uD800B", "Catalog.A\tB")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            assertThrows(bad, IllegalArgumentException.class, () -> ObjectListFile.canonical(List.of(bad)));
        }
        assertEquals(List.of("Catalog.\uD83D\uDE00"), ObjectListFile.canonical(List.of("Catalog.\uD83D\uDE00"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void credentialsNeverShowInToString()
    {
        RepositoryCredentials credentials = new RepositoryCredentials("tcp://h/r", "u1", "pw1"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse(credentials.toString().contains("pw1")); //$NON-NLS-1$
        assertFalse(credentials.toString().contains("tcp://h/r")); //$NON-NLS-1$
        String infobase = DesignerInfobase.server("srv", "ib").withLogin("ibUser", "ibPw").toString(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertFalse(infobase, infobase.contains("ibPw")); //$NON-NLS-1$
        assertFalse(infobase, infobase.contains("ibUser")); //$NON-NLS-1$
        assertThrows(IllegalArgumentException.class, () -> new RepositoryCredentials("", "u", "p")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }
}
