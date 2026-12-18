// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.utils.techlog;

import static com.ditrix.edt.mcp.server.utils.techlog.TechLogCapture.MARKER;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import com.ditrix.edt.mcp.server.utils.SecureXml;
import com.ditrix.edt.mcp.server.utils.techlog.TechLogCapture.Options;

public final class TechLogConfig
{
    private TechLogConfig() { }

    static final String NS = "http://v8.1c.ru/v8/tech-log";
    /** Closes an empty element whose last attribute value was just appended. */
    private static final String EMPTY_ELEMENT_END = "\"/>\n";

    public static String xml(Options o, String id)
    {
        StringBuilder out = new StringBuilder("<!-- " + MARKER + " BEGIN " + id + " -->\n");
        out.append("<log xmlns=\"").append(NS).append("\" format=\"json\" placement=\"plain\" location=\"")
            .append(escape(o.location().toString())).append("\" history=\"").append(o.historyHours())
            .append("\" rotation=\"size\" rotationsize=\"").append(o.rotationMb()).append("\">\n");
        for (String event : o.events()) appendEvent(out, o, event);
        out.append("  <property name=\"all\"/>\n</log>\n");
        if (o.plans()) out.append("<plansql xmlns=\"").append(NS).append(EMPTY_ELEMENT_END);
        if (o.dbmsLocks()) out.append("<dbmslocks xmlns=\"").append(NS).append(EMPTY_ELEMENT_END);
        if (o.events().contains("MEM")) out.append("<mem xmlns=\"").append(NS).append(EMPTY_ELEMENT_END);
        if (o.events().contains("LEAKS")) out.append("<leaks xmlns=\"").append(NS).append("\" collect=\"1\"><point call=\"server\"/></leaks>\n");
        if (o.events().contains("SCRIPTCIRCREFS")) out.append("<scriptcircrefs xmlns=\"").append(NS).append(EMPTY_ELEMENT_END);
        out.append("<!-- ").append(MARKER).append(" END ").append(id).append(" -->\n");
        return out.toString();
    }

    private static void appendEvent(StringBuilder out, Options o, String event)
    {
        out.append("  <event><eq property=\"name\" value=\"").append(escape(event)).append("\"/>");
        if (!o.infobase().isBlank()) out.append("<eq property=\"p:processName\" value=\"")
            .append(escape(o.infobase())).append("\"/>");
        // Keep incident events and lock acquisitions/transaction boundaries without a duration filter.
        if (o.thresholdMs() > 0 && Set.of("CALL", "SCALL", "DBMSSQL", "DBPOSTGRS", "DBV8DBENG").contains(event))
            out.append("<ge property=\"durationus\" value=\"").append(o.thresholdMs() * 1000L).append("\"/>");
        out.append("</event>\n");
    }

    private static String escape(String text)
    { return text.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;"); }

    /** Preserve original bytes during insertion; stop restores the independently saved bytes. */
    public static byte[] insert(byte[] original, String block) throws Exception // NOSONAR passes on the XML parser's and I/O checked exceptions unchanged
    {
        if (original == null) return ("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<config xmlns=\"" + NS + "\">\n"
            + block + "</config>\n").getBytes(StandardCharsets.UTF_8);
        var factory = SecureXml.documentBuilderFactory();
        var doc = factory.newDocumentBuilder().parse(new ByteArrayInputStream(original));
        validateEncoding(original, doc.getXmlEncoding());
        if (!"config".equals(doc.getDocumentElement().getLocalName())
            || !NS.equals(doc.getDocumentElement().getNamespaceURI()))
            throw new IOException("Existing logcfg.xml must have config in the technological-log namespace; fix it and preview again.");
        String text = decode(original);
        if (text.contains(MARKER)) throw new IOException("Our capture marker already exists; call manage_tech_log mode=stop first.");
        validateElements(doc, block);
        byte[] result = encode(merge(text, block), original);
        factory.newDocumentBuilder().parse(new ByteArrayInputStream(result));
        return result;
    }

    private static void validateElements(org.w3c.dom.Document doc, String block) throws IOException
    {
        for (String element : List.of("plansql", "dbmslocks", "mem", "leaks", "scriptcircrefs"))
            if (block.contains("<" + element + " ") && doc.getElementsByTagNameNS(NS, element).getLength() > 0)
                throw new IOException("Foreign logcfg.xml already configures " + element + "; resolve shared generating-element ownership before start.");
    }

    private static void validateEncoding(byte[] original, String encoding) throws IOException
    {
        if (encoding == null || encoding.equalsIgnoreCase("UTF-8")) return;
        if (!encoding.toUpperCase(java.util.Locale.ROOT).startsWith("UTF-16") || charset(original).equals(StandardCharsets.UTF_8))
            throw new IOException("Existing logcfg.xml encoding '" + encoding + "' is unsupported for safe insertion; save as UTF-8 or BOM UTF-16 and preview again.");
    }

    private static String merge(String text, String block) throws IOException
    {
        var closing = Pattern.compile("</(?:[A-Za-z_][\\w.-]*:)?config\\s*>").matcher(text);
        int at = -1;
        while (closing.find()) at = closing.start();
        if (at < 0)
        {
            // A self-closing empty root is common. Preserve its prefix and all surrounding bytes.
            var empty = Pattern.compile("<((?:[A-Za-z_][\\w.-]*:)?config)\\b[^>]*?/>").matcher(text);
            if (!empty.find()) throw new IOException("Cannot locate config closing element; expand it and preview again.");
            text = text.substring(0, empty.end() - 2) + ">\n" + block + "</" + empty.group(1) + ">" + text.substring(empty.end());
        }
        else text = text.substring(0, at) + block + text.substring(at);
        return text;
    }

    private static Charset charset(byte[] bytes)
    {
        if (bytes.length >= 2 && bytes[0] == (byte)0xff && bytes[1] == (byte)0xfe) return StandardCharsets.UTF_16LE;
        if (bytes.length >= 2 && bytes[0] == (byte)0xfe && bytes[1] == (byte)0xff) return StandardCharsets.UTF_16BE;
        return StandardCharsets.UTF_8;
    }
    static String decode(byte[] bytes) { return new String(bytes, charset(bytes)); }
    private static byte[] encode(String text, byte[] original) { return text.getBytes(charset(original)); }
}
