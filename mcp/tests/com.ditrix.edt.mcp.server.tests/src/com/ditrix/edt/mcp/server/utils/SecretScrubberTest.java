/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

/** {@link SecretScrubber}: known values, credential switches, and no recursion on huge input. */
public class SecretScrubberTest
{
    @Test
    public void replacesKnownSecretsInEverySpelling()
    {
        SecretScrubber scrubber = new SecretScrubber(List.of("Pass \"w\" 1", "C:\\repo\\db")); //$NON-NLS-1$ //$NON-NLS-2$
        String text = scrubber.scrub("a PASS \"\"W\"\" 1 b c:/repo/db d"); //$NON-NLS-1$
        assertFalse(text, text.toLowerCase().contains("pass")); //$NON-NLS-1$
        assertFalse(text, text.toLowerCase().contains("repo")); //$NON-NLS-1$
        assertTrue(text, text.contains(SecretScrubber.MARKER));
    }

    @Test
    public void replacesTheValueAfterACredentialSwitch()
    {
        SecretScrubber scrubber = new SecretScrubber(List.of());
        assertEquals("/N " + SecretScrubber.MARKER + " /F x", scrubber.scrub("/N bob /F x")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("/P " + SecretScrubber.MARKER + " z", scrubber.scrub("/P \"a \"\"b c\" z")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("/ConfigurationRepositoryP " + SecretScrubber.MARKER, //$NON-NLS-1$
            scrubber.scrub("/ConfigurationRepositoryP secret")); //$NON-NLS-1$
        assertEquals("no switch here", scrubber.scrub("no switch here")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aFailureWithoutMessagesKeepsItsTypesAndStacksOnly()
    {
        Throwable failure = new IllegalStateException("secret one", new IllegalArgumentException("secret two")); //$NON-NLS-1$ //$NON-NLS-2$
        Throwable logged = SecretScrubber.withoutMessages(failure);
        assertEquals("java.lang.IllegalStateException", logged.getMessage()); //$NON-NLS-1$
        assertEquals("java.lang.IllegalArgumentException", logged.getCause().getMessage()); //$NON-NLS-1$
        assertEquals(failure.getStackTrace()[0], logged.getStackTrace()[0]);
    }

    @Test
    public void unclosedQuoteInFourMegabytesDoesNotOverflowTheStack()
    {
        SecretScrubber scrubber = new SecretScrubber(List.of("secret-value")); //$NON-NLS-1$
        String body = "ab\"\"cd".repeat(700_000); //$NON-NLS-1$
        String text = scrubber.scrub("/P \"" + body); //$NON-NLS-1$
        assertEquals("/P " + SecretScrubber.MARKER, text); //$NON-NLS-1$
        String plain = scrubber.scrub("/N \"" + "x".repeat(4_000_000)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("/N " + SecretScrubber.MARKER, plain); //$NON-NLS-1$
    }

    @Test
    public void cutTailRedactsALineFinalSecretPrefixOnly()
    {
        SecretScrubber scrubber = new SecretScrubber(List.of("DummyPassword-123456789")); //$NON-NLS-1$
        assertEquals("Password: " + SecretScrubber.MARKER, scrubber.scrubCutTail("Password: DummyPassword-12345678")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Password: " + SecretScrubber.MARKER, scrubber.scrubCutTail("Password: dummypas")); //$NON-NLS-1$ //$NON-NLS-2$
        // Too short a prefix, or a prefix that is not at the end of the line, is left alone.
        assertEquals("Password: Dummy", scrubber.scrubCutTail("Password: Dummy")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("DummyPass is not last x", scrubber.scrubCutTail("DummyPass is not last x")); //$NON-NLS-1$ //$NON-NLS-2$
        // A secret shorter than 8 characters has no proper prefix long enough to be redacted; a whole one is.
        SecretScrubber shortSecret = new SecretScrubber(List.of("abcdef")); //$NON-NLS-1$
        assertEquals("x abcde", shortSecret.scrubCutTail("x abcde")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("x " + SecretScrubber.MARKER, shortSecret.scrubCutTail("x abcdef")); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
