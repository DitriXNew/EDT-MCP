/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Test;

import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.DcsAddress;
import com.ditrix.edt.mcp.server.utils.DcsXmlChunkUpload;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** The chunked {@code replace type='schema'} routes through {@link DcsTool} (#662). */
public class DcsToolChunkedReplaceTest
{
    private static final String HASH = "0123456789abcdef0123"; //$NON-NLS-1$
    private static final String DOC = "<DataCompositionSchema>0123456789</DataCompositionSchema>"; //$NON-NLS-1$
    private static final Pattern ISSUED = Pattern.compile("\\*\\*Upload id:\\*\\* `([^`]+)`"); //$NON-NLS-1$

    /** Records instead of writing: the commit seam and the first-chunk hash read. */
    private static final class Recording extends DcsTool
    {
        final List<Map<String, String>> commits = new ArrayList<>();
        int probes;

        @Override
        String commitAssembled(Map<String, String> wholeDocumentParams)
        {
            commits.add(wholeDocumentParams);
            return "COMMITTED"; //$NON-NLS-1$
        }

        @Override
        DcsXmlChunkUpload.ProbeResult probeCurrentHash(String projectName, DcsAddress address, String language)
        {
            probes++;
            return DcsXmlChunkUpload.ProbeResult.hash(HASH);
        }
    }

    /** A chunk call; {@code id == null} omits uploadId, as a new first chunk does. */
    private static Map<String, String> chunkCall(String id, String text, int offset, int total)
    {
        JsonObject body = new JsonObject();
        body.addProperty("xmlChunk", text); //$NON-NLS-1$
        body.addProperty("offset", offset); //$NON-NLS-1$
        body.addProperty("totalChars", total); //$NON-NLS-1$
        if (id != null)
        {
            body.addProperty("uploadId", id); //$NON-NLS-1$
        }
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "AnyProject"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", "Report.Sales"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("action", "replace"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("type", "schema"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("expectedHash", HASH); //$NON-NLS-1$
        params.put("body", body.toString()); //$NON-NLS-1$
        return params;
    }

    private static String issued(String answer)
    {
        assertFalse(answer, ToolResult.isErrorPayload(answer));
        Matcher matcher = ISSUED.matcher(answer);
        assertTrue(answer, matcher.find());
        return matcher.group(1);
    }

    @Test
    public void testNothingIsCommittedBeforeTheLastChunkWhichCommitsTheWholeDocumentOnce()
    {
        Recording tool = new Recording();
        String first = tool.execute(chunkCall(null, DOC.substring(0, 20), 0, DOC.length()));
        String id = issued(first);
        String second = tool.execute(chunkCall(id, DOC.substring(20, 40), 20, DOC.length()));
        assertTrue(first, first.contains("chunk staged, not written")); //$NON-NLS-1$
        assertTrue(second, second.contains("**Received:** `40` of `" + DOC.length() + "`")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(id, issued(second));
        assertEquals("no write before the last chunk", 0, tool.commits.size()); //$NON-NLS-1$
        assertEquals("only the first chunk reads the current hash", 1, tool.probes); //$NON-NLS-1$

        Map<String, String> last = chunkCall(id, DOC.substring(40), 40, DOC.length());
        assertEquals("COMMITTED", tool.execute(last)); //$NON-NLS-1$
        assertEquals(1, tool.commits.size());
        Map<String, String> committed = new HashMap<>(tool.commits.get(0));
        JsonObject body = JsonParser.parseString(committed.remove("body")).getAsJsonObject(); //$NON-NLS-1$
        assertEquals("the commit is the whole-document body.xml call", 1, body.size()); //$NON-NLS-1$
        assertEquals(DOC, body.get("xml").getAsString()); //$NON-NLS-1$
        Map<String, String> expected = new HashMap<>(last);
        expected.remove("body"); //$NON-NLS-1$
        assertEquals(expected, committed);
    }

    @Test
    public void testTheCommitReentersTheWholeDocumentReplace()
    {
        // A whitespace-only document fails the whole-document body.xml validation before any EDT
        // access, so the real commit can be compared with a direct body.xml call byte for byte.
        String blank = "   "; //$NON-NLS-1$
        Map<String, String> direct = chunkCall(null, blank, 0, blank.length());
        JsonObject xmlBody = new JsonObject();
        xmlBody.addProperty("xml", blank); //$NON-NLS-1$
        direct.put("body", xmlBody.toString()); //$NON-NLS-1$
        String expected = new DcsTool().execute(direct);
        assertTrue(expected, expected.contains("body.xml must be a non-empty string")); //$NON-NLS-1$

        String chunked = new DcsTool().execute(chunkCall(null, blank, 0, blank.length()));
        assertEquals(expected, chunked);
    }

    @Test
    public void testAChunkRefusedWhileTheModelIsComputedLeavesTheUploadToBeRetried()
    {
        String building = "Project is building: please wait and retry."; //$NON-NLS-1$
        var previous = DcsDispatch.writeGate;
        try
        {
            Recording tool = new Recording();
            DcsDispatch.writeGate = project -> building;
            String refusedFirst = tool.execute(chunkCall(null, DOC.substring(0, 20), 0, DOC.length()));
            assertTrue(refusedFirst, ToolResult.isErrorPayload(refusedFirst) && refusedFirst.contains(building));
            assertEquals("a refused first chunk does not read the model", 0, tool.probes); //$NON-NLS-1$

            DcsDispatch.writeGate = project -> null;
            String id = issued(tool.execute(chunkCall(null, DOC.substring(0, 20), 0, DOC.length())));
            Map<String, String> last = chunkCall(id, DOC.substring(20), 20, DOC.length());
            DcsDispatch.writeGate = project -> building;
            String refusedLast = tool.execute(last);
            assertTrue(refusedLast, ToolResult.isErrorPayload(refusedLast) && refusedLast.contains(building));
            assertEquals(0, tool.commits.size());

            DcsDispatch.writeGate = project -> null;
            assertEquals("the same completing chunk commits after the refusal", "COMMITTED", tool.execute(last)); //$NON-NLS-1$
            assertEquals(1, tool.commits.size());
            assertEquals(DOC, JsonParser.parseString(tool.commits.get(0).get("body")).getAsJsonObject().get("xml").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        }
        finally
        {
            DcsDispatch.writeGate = previous;
        }
    }

    /** The workspace throws on such a name, so it is answered before the production gate resolves the project. */
    @Test
    public void testAFirstChunkWithAnIllegalProjectNameIsAnswered()
    {
        Recording tool = new Recording();
        Map<String, String> first = chunkCall(null, DOC.substring(0, 20), 0, DOC.length());
        first.put("projectName", "bad/name"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(ToolResult.error(ProjectContext.notFoundMessage("bad/name")).toJson(), //$NON-NLS-1$
            tool.execute(first));
        assertEquals("nothing is read or staged for it", 0, tool.probes); //$NON-NLS-1$
    }

    @Test
    public void testALaterChunkWithAnIllegalProjectNameIsAnsweredAndEndsItsUpload()
    {
        Recording tool = new Recording();
        String id = issued(tool.execute(chunkCall(null, DOC.substring(0, 20), 0, DOC.length())));
        assertEquals(20, DcsXmlChunkUpload.SHARED.receivedChars(id));
        Map<String, String> next = chunkCall(id, DOC.substring(20), 20, DOC.length());
        next.put("projectName", "bad/name"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(ToolResult.error(ProjectContext.notFoundMessage("bad/name")).toJson(), //$NON-NLS-1$
            tool.execute(next));
        assertEquals("the refused chunk ends its upload", -1, DcsXmlChunkUpload.SHARED.receivedChars(id)); //$NON-NLS-1$
        assertEquals(0, tool.commits.size());
    }

    /** The commit a completing chunk starts does not ask the write gate again: the same call has just passed it. */
    @Test
    public void testTheCommitOfACompletingChunkDoesNotAskTheGateASecondTime()
    {
        String building = "Project is building: please wait and retry."; //$NON-NLS-1$
        var previous = DcsDispatch.writeGate;
        String application = System.getProperty("eclipse.application"); //$NON-NLS-1$
        try
        {
            // The real commit path: only the hash probe is stubbed, and the headless host runs the work in place,
            // so no display is needed on a build machine.
            System.setProperty("eclipse.application", HostKind.APPLICATION_ID); //$NON-NLS-1$
            DcsTool tool = new DcsTool()
            {
                @Override
                DcsXmlChunkUpload.ProbeResult probeCurrentHash(String projectName, DcsAddress address, String language)
                {
                    return DcsXmlChunkUpload.ProbeResult.hash(HASH);
                }
            };
            DcsDispatch.writeGate = project -> null;
            String id = issued(tool.execute(chunkCall(null, DOC.substring(0, 20), 0, DOC.length())));
            int[] asked = {0};
            DcsDispatch.writeGate = project -> asked[0]++ == 0 ? null : building;
            String result = tool.execute(chunkCall(id, DOC.substring(20), 20, DOC.length()));
            assertEquals(result, 1, asked[0]);
            assertFalse(result, result.contains(building));
            assertNull(DcsDispatch.GATE_PASSED.get());
        }
        finally
        {
            DcsDispatch.writeGate = previous;
            if (application == null)
            {
                System.clearProperty("eclipse.application"); //$NON-NLS-1$
            }
            else
            {
                System.setProperty("eclipse.application", application); //$NON-NLS-1$
            }
        }
    }

    /** #662 P2: a later chunk refused before it reaches the staging still ends its upload. */
    @Test
    public void testAChunkRefusedBeforeStagingStillDiscardsItsUpload()
    {
        Map<String, Map<String, String>> early = new LinkedHashMap<>();
        early.put("Unknown action 'replac'", Map.of("action", "replac")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        early.put("Unknown type 'schem'", Map.of("type", "schem")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        early.put("Unknown format 'bogus'", Map.of("format", "bogus")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        early.put("limit 'x' is not an integer", Map.of("limit", "x")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        early.put("offset '-1' is negative", Map.of("offset", "-1")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        early.put("language ' ru' contains leading or trailing whitespace", Map.of("language", " ru")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        early.put("Report.Sales#bad", Map.of("fqn", "Report.Sales#bad")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Recording tool = new Recording();
        for (Map.Entry<String, Map<String, String>> refusal : early.entrySet())
        {
            String id = issued(tool.execute(chunkCall(null, DOC.substring(0, 20), 0, DOC.length())));
            assertEquals(20, DcsXmlChunkUpload.SHARED.receivedChars(id));
            Map<String, String> call = chunkCall(id, DOC.substring(20, 40), 20, DOC.length());
            call.putAll(refusal.getValue());
            String result = tool.execute(call);
            assertTrue(result, ToolResult.isErrorPayload(result));
            assertTrue(result, result.contains(refusal.getKey()));
            assertEquals(refusal.getKey(), -1, DcsXmlChunkUpload.SHARED.receivedChars(id));
        }
        assertEquals(0, tool.commits.size());
    }

    /** #989 P2-1: a refused call that names the upload ends it even when its body is no longer a chunk. */
    @Test
    public void testARefusedCallWithoutXmlChunkStillDiscardsTheUploadItNames()
    {
        Recording tool = new Recording();
        Map<String, Map<String, String>> refusals = new LinkedHashMap<>();
        refusals.put("expectedHash is required", Map.of("expectedHash", "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        refusals.put("body.xml is mutually exclusive", Map.of()); //$NON-NLS-1$
        for (Map.Entry<String, Map<String, String>> refusal : refusals.entrySet())
        {
            String id = issued(tool.execute(chunkCall(null, DOC.substring(0, 20), 0, DOC.length())));
            Map<String, String> call = chunkCall(id, DOC.substring(20, 40), 20, DOC.length());
            JsonObject body = new JsonObject();
            if (refusal.getValue().containsKey("expectedHash")) //$NON-NLS-1$
            {
                // xmlChunk misspelled and the hash dropped: the structured-body path refuses it.
                call.remove("expectedHash"); //$NON-NLS-1$
                body.addProperty("xmlchunk", DOC.substring(20, 40)); //$NON-NLS-1$
            }
            else
            {
                body.addProperty("xml", "   "); //$NON-NLS-1$ //$NON-NLS-2$
            }
            body.addProperty("uploadId", id); //$NON-NLS-1$
            call.put("body", body.toString()); //$NON-NLS-1$
            String result = tool.execute(call);
            assertTrue(result, ToolResult.isErrorPayload(result));
            assertTrue(result, result.contains(refusal.getKey()));
            assertEquals(refusal.getKey(), -1, DcsXmlChunkUpload.SHARED.receivedChars(id));
        }
        assertEquals(0, tool.commits.size());
    }

    /** #989 P2-A: a completing restart that switches the target never reaches the commit. */
    @Test
    public void testACompletingRestartToAnotherTargetIsRefusedWithoutCommitting()
    {
        Recording tool = new Recording();
        String id = issued(tool.execute(chunkCall(null, DOC.substring(0, 20), 0, DOC.length())));
        Map<String, String> restart = chunkCall(id, DOC, 0, DOC.length());
        restart.put("fqn", "Report.Other"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = tool.execute(restart);
        assertTrue(result, ToolResult.isErrorPayload(result));
        assertTrue(result, result.contains("fqn 'Report.Other' differs from 'Report.Sales'")); //$NON-NLS-1$
        assertEquals("nothing may be committed to the new target", 0, tool.commits.size()); //$NON-NLS-1$
        assertEquals(-1, DcsXmlChunkUpload.SHARED.receivedChars(id));
    }

    @Test
    public void testXmlAndXmlChunkTogetherAreRefusedWithoutWriting()
    {
        Recording tool = new Recording();
        Map<String, String> params = chunkCall(null, DOC, 0, DOC.length());
        JsonObject body = JsonParser.parseString(params.get("body")).getAsJsonObject(); //$NON-NLS-1$
        body.addProperty("xml", DOC); //$NON-NLS-1$
        params.put("body", body.toString()); //$NON-NLS-1$
        String result = tool.execute(params);
        assertTrue(result, ToolResult.isErrorPayload(result));
        assertTrue(result, result.contains("body.xmlChunk and body.xml are mutually exclusive")); //$NON-NLS-1$
        assertEquals(0, tool.commits.size());
        assertEquals(0, tool.probes);
    }

    @Test
    public void testATopLevelOffsetIsRefusedForAChunk()
    {
        Recording tool = new Recording();
        Map<String, String> params = chunkCall(null, DOC.substring(0, 5), 0, DOC.length());
        params.put("offset", "0"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = tool.execute(params);
        assertTrue(result, result.contains("goes in body.offset")); //$NON-NLS-1$
        assertEquals(0, tool.commits.size());
    }

    @Test
    public void testAChunkForAnotherActionIsRefused()
    {
        Recording tool = new Recording();
        Map<String, String> params = chunkCall(null, DOC.substring(0, 5), 0, DOC.length());
        params.put("action", "upsert"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = tool.execute(params);
        assertTrue(result, result.contains("body.xmlChunk is not allowed with action='upsert'")); //$NON-NLS-1$
        assertEquals(0, tool.commits.size());
        assertEquals(0, tool.probes);
    }
}
