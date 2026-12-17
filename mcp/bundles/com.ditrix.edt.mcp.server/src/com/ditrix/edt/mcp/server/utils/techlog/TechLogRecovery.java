// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.utils.techlog;

import static com.ditrix.edt.mcp.server.utils.techlog.TechLogCapture.ID;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogCapture.MARKER;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogConfig.NS;
import static com.ditrix.edt.mcp.server.utils.techlog.TechLogConfig.decode;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

import javax.xml.parsers.ParserConfigurationException;

import org.xml.sax.SAXException;

import com.ditrix.edt.mcp.server.utils.SecureXml;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

record TechLogRecovery(Path target, Path state)
{
    /** The capture manifest is a second durable recovery receipt if the config-side record was lost. */
    JsonObject recoverOrphan() throws IOException, ParserConfigurationException, SAXException
    {
        String current = decode(Files.readAllBytes(target));
        var begin = Pattern.compile("<!-- " + MARKER + " BEGIN (" + ID + ") -->").matcher(current);
        if (!begin.find()) throw new IOException("Unrecognized orphan marker in " + target + "; inspect its capture id and byte-exact backup before manual recovery.");
        String id = begin.group(1);
        int end = current.indexOf("<!-- " + MARKER + " END " + id + " -->", begin.end());
        if (end < 0) throw new IOException("Incomplete orphan block in " + target + "; recover from logcfg.xml.edt-mcp-" + id + ".bak after reviewing foreign edits.");
        String block = current.substring(begin.end(), end);
        Path location = location(block);
        return readOrphan(location, id);
    }

    private Path location(String block) throws IOException, ParserConfigurationException, SAXException
    {
        var factory = SecureXml.documentBuilderFactory();
        var document = factory.newDocumentBuilder().parse(new ByteArrayInputStream(
            ("<config xmlns=\"" + NS + "\">" + block + "</config>").getBytes(StandardCharsets.UTF_8)));
        var logs = document.getElementsByTagNameNS(NS, "log");
        if (logs.getLength() != 1) throw new IOException("Cannot identify orphan capture log; inspect " + target);
        return Path.of(((org.w3c.dom.Element)logs.item(0)).getAttribute("location"));
    }

    private JsonObject readOrphan(Path location, String id) throws IOException
    {
        Path manifest = location.resolve("edt-mcp-capture.json");
        if (!location.isAbsolute() || !Files.isRegularFile(manifest) || Files.size(manifest) > 1024 * 1024)
            throw new IOException("Orphan recovery manifest missing/unreadable: " + manifest + "; review and restore logcfg.xml.edt-mcp-" + id + ".bak before manual cleanup.");
        JsonObject m = JsonParser.parseString(Files.readString(manifest)).getAsJsonObject();
        if (!id.equals(m.get("id").getAsString()) || !target.toString().equals(m.get("targetConfigPath").getAsString()))
            throw new IOException("Orphan recovery identity mismatch: " + manifest + "; review config and backup before retrying stop.");
        validateState(m);
        return m;
    }

    JsonObject readState() throws IOException
    {
        if (Files.size(state()) > 1024 * 1024) throw new IOException("Capture state too large: " + state());
        JsonObject m = JsonParser.parseString(Files.readString(state())).getAsJsonObject();
        validateState(m);
        return m;
    }

    private void validateState(JsonObject m) throws IOException
    {
        String id = m.get("id").getAsString();
        if (!id.matches(ID) || !target.toString().equals(m.get("targetConfigPath").getAsString())
            || !Path.of(m.get("location").getAsString()).isAbsolute())
            throw new IOException("Capture recovery target/identity mismatch; inspect " + state());
        String expectedBackup = m.get("originalExisted").getAsBoolean()
            ? target.resolveSibling("logcfg.xml.edt-mcp-" + id + ".bak").toString() : "";
        if (!expectedBackup.equals(m.get("backupPath").getAsString()))
            throw new IOException("Capture backup identity mismatch; inspect " + state());
    }
}
