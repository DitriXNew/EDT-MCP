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
    public void unclosedQuoteInFourMegabytesDoesNotOverflowTheStack()
    {
        SecretScrubber scrubber = new SecretScrubber(List.of("secret-value")); //$NON-NLS-1$
        String body = "ab\"\"cd".repeat(700_000); //$NON-NLS-1$
        String text = scrubber.scrub("/P \"" + body); //$NON-NLS-1$
        assertEquals("/P " + SecretScrubber.MARKER, text); //$NON-NLS-1$
        String plain = scrubber.scrub("/N \"" + "x".repeat(4_000_000)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("/N " + SecretScrubber.MARKER, plain); //$NON-NLS-1$
    }
}
