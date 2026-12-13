/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.PublicationLockAssertions;

public class GitOutputLockTest extends PublicationLockAssertions
{
    @Test(timeout = 10000)
    public void gitDrainAndCaptureUseTheSameMonitorAndKeepTheCap() throws Exception
    {
        GitOutput.OutputBuffer output = new GitOutput.OutputBuffer();
        Object monitor = monitor(output);
        Process process = mock(Process.class);
        when(process.getInputStream()).thenReturn(new ByteArrayInputStream(
            "x".repeat(GitOutput.MAX_OUTPUT_CHARS + 4096).getBytes(StandardCharsets.UTF_8)));
        Method drain = method(GitOutput.class, "drainBounded", Process.class, GitOutput.OutputBuffer.class);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread drainer = thread(() -> drain.invoke(null, process, output), failure);
        Thread capturer = thread(() -> GitOutput.capture(output, true), failure);
        try
        {
            synchronized (monitor)
            {
                drainer.start();
                capturer.start();
                assertBlockedOn(drainer, monitor);
                assertBlockedOn(capturer, monitor);
                assertEquals(0, output.text.length());
                assertFalse(output.truncated);
            }
        }
        finally
        {
            drainer.join(2000);
            capturer.join(2000);
        }
        assertFalse(drainer.isAlive());
        assertFalse(capturer.isAlive());
        assertNull(failure.get());
        GitOutput.Capture captured = GitOutput.capture(output, true);
        assertEquals("x".repeat(GitOutput.MAX_OUTPUT_CHARS), captured.text);
        assertTrue(captured.truncated);
    }
}
