/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.dispatch;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;

import com.ditrix.edt.mcp.server.host.Log;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * The bundled workflow skills (Agent Skills format, SEP-2640 resource mapping): each is one {@code SKILL.md} served as
 * {@code skill://<name>/SKILL.md}. A URI resolves only by exact lookup in the fixed map built from {@link #NAMES};
 * nothing of a URI is ever joined into a path. Files are read once; digest and size are computed from the served bytes.
 */
final class SkillCatalogue
{
    /** URI scheme of a skill file. */
    static final String SCHEME = "skill://"; //$NON-NLS-1$

    /** The one file every bundled skill has. */
    static final String SKILL_FILE = "SKILL.md"; //$NON-NLS-1$

    /** Bundle folder that holds {@code <name>/SKILL.md}. */
    static final String BUNDLE_DIR = "skills/"; //$NON-NLS-1$

    /** The bundled skills, in listing order; a folder under {@link #BUNDLE_DIR} must be named here to be served. */
    static final List<String> NAMES = List.of(
        "edt-work-through-tools", //$NON-NLS-1$
        "edt-metadata-changes", //$NON-NLS-1$
        "edt-bsl-code", //$NON-NLS-1$
        "edt-long-operations", //$NON-NLS-1$
        "edt-run-and-debug"); //$NON-NLS-1$

    private static final String MIME_TEXT_MARKDOWN = "text/markdown"; //$NON-NLS-1$
    private static final String KEY_URI = "uri"; //$NON-NLS-1$
    private static final String KEY_NAME = "name"; //$NON-NLS-1$
    private static final String KEY_DESCRIPTION = "description"; //$NON-NLS-1$
    private static final String FENCE = "---"; //$NON-NLS-1$

    /** One served skill: its {@code SKILL.md} text and what the manifest says of those bytes. */
    record Skill(String name, String uri, String text, Map<String, String> frontmatter, String digest, int size)
    {
    }

    private final Map<String, Skill> byUri;

    /**
     * Builds a catalogue from a reader of bundle files.
     *
     * @param files reads a bundle-relative path, {@code null} when the file is absent
     */
    SkillCatalogue(Function<String, byte[]> files)
    {
        Map<String, Skill> skills = new LinkedHashMap<>();
        for (String name : NAMES)
        {
            byte[] raw = files.apply(BUNDLE_DIR + name + '/' + SKILL_FILE);
            if (raw == null)
            {
                Log.warning("Bundled skill missing: " + name); //$NON-NLS-1$
                continue;
            }
            try
            {
                Skill skill = load(name, raw);
                skills.put(skill.uri(), skill);
            }
            catch (IllegalArgumentException e)
            {
                Log.warning("Bundled skill not served: " + name + ": " + e.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        byUri = Collections.unmodifiableMap(skills);
    }

    /** @return the catalogue of the skills bundled in this plugin, read on first use */
    static SkillCatalogue bundled()
    {
        return Bundled.INSTANCE;
    }

    /** @return the {@code SKILL.md} URI of the named skill */
    static String uriOf(String name)
    {
        return SCHEME + name + '/' + SKILL_FILE;
    }

    /** @return whether {@code uri} is in the skill scheme (served or not) */
    static boolean isSkillUri(String uri)
    {
        return uri != null && uri.startsWith(SCHEME);
    }

    Collection<Skill> skills()
    {
        return byUri.values();
    }

    /** The {@code resources/list} entries of the skill files, per SEP-2640 "Resource Metadata". */
    JsonArray resourceEntries()
    {
        JsonArray resources = new JsonArray();
        for (Skill skill : byUri.values())
        {
            JsonObject resource = new JsonObject();
            resource.addProperty(KEY_URI, skill.uri());
            resource.addProperty(KEY_NAME, skill.name());
            resource.addProperty(KEY_DESCRIPTION, skill.frontmatter().get(KEY_DESCRIPTION));
            resource.addProperty("mimeType", MIME_TEXT_MARKDOWN); //$NON-NLS-1$
            resource.addProperty("size", skill.size()); //$NON-NLS-1$
            resources.add(resource);
        }
        return resources;
    }

    /**
     * The {@code resources/read} result for a served skill file.
     *
     * @param uri the requested URI
     * @return {@code {contents:[{uri, mimeType, text}]}}, or {@code null} when no served file has that exact URI
     */
    JsonObject read(String uri)
    {
        Skill skill = uri == null ? null : byUri.get(uri);
        if (skill == null)
        {
            return null;
        }
        JsonObject content = new JsonObject();
        content.addProperty(KEY_URI, skill.uri());
        content.addProperty("mimeType", MIME_TEXT_MARKDOWN); //$NON-NLS-1$
        content.addProperty("text", skill.text()); //$NON-NLS-1$
        JsonArray contents = new JsonArray();
        contents.add(content);
        JsonObject result = new JsonObject();
        result.add("contents", contents); //$NON-NLS-1$
        return result;
    }

    /** The core of a {@code skills/list} result: {@code {skills:[entry...]}}; the catalogue fits one page. */
    JsonObject listResult()
    {
        JsonArray entries = new JsonArray();
        for (Skill skill : byUri.values())
        {
            entries.add(entry(skill));
        }
        JsonObject result = new JsonObject();
        result.add("skills", entries); //$NON-NLS-1$
        return result;
    }

    /**
     * The core of a {@code skills/get} result.
     *
     * @param uri {@code params.uri}
     * @return {@code {skill: entry}}, or {@code null} when the URI names no served skill (the caller answers -32602)
     */
    JsonObject getResult(String uri)
    {
        Skill skill = uri == null ? null : byUri.get(uri);
        if (skill == null)
        {
            return null;
        }
        JsonObject result = new JsonObject();
        result.add("skill", entry(skill)); //$NON-NLS-1$
        return result;
    }

    private static JsonObject entry(Skill skill)
    {
        JsonObject frontmatter = new JsonObject();
        skill.frontmatter().forEach(frontmatter::addProperty);
        JsonObject file = new JsonObject();
        file.addProperty(KEY_URI, skill.uri());
        file.addProperty("digest", skill.digest()); //$NON-NLS-1$
        file.addProperty("size", skill.size()); //$NON-NLS-1$
        JsonArray resources = new JsonArray();
        resources.add(file);
        JsonObject entry = new JsonObject();
        entry.addProperty(KEY_URI, skill.uri());
        entry.add("frontmatter", frontmatter); //$NON-NLS-1$
        entry.add("resources", resources); //$NON-NLS-1$
        return entry;
    }

    /**
     * Reads one skill: the text is the file's UTF-8 with a BOM dropped and line ends made LF, and the digest and size
     * are of exactly that text's UTF-8 bytes, the bytes {@link #read} serves.
     */
    static Skill load(String name, byte[] raw)
    {
        String text = new String(raw, StandardCharsets.UTF_8);
        if (text.startsWith("\uFEFF")) //$NON-NLS-1$
        {
            text = text.substring(1);
        }
        text = text.replace("\r\n", "\n").replace('\r', '\n'); //$NON-NLS-1$ //$NON-NLS-2$
        Map<String, String> frontmatter = frontmatter(text);
        if (!name.equals(frontmatter.get(KEY_NAME)))
        {
            throw new IllegalArgumentException("frontmatter name '" + frontmatter.get(KEY_NAME) //$NON-NLS-1$
                + "' differs from its folder"); //$NON-NLS-1$
        }
        String description = frontmatter.get(KEY_DESCRIPTION);
        if (description == null || description.isBlank())
        {
            throw new IllegalArgumentException("frontmatter has no description"); //$NON-NLS-1$
        }
        byte[] served = text.getBytes(StandardCharsets.UTF_8);
        return new Skill(name, uriOf(name), text, frontmatter, "sha256:" + sha256(served), served.length); //$NON-NLS-1$
    }

    /**
     * Parses the frontmatter subset bundled skills use: one {@code key: value} per line, the value plain or wrapped in
     * double quotes without escapes. Anything else is refused, so the JSON rendering is always the verbatim YAML.
     */
    static Map<String, String> frontmatter(String text)
    {
        if (!text.startsWith(FENCE + '\n'))
        {
            throw new IllegalArgumentException("SKILL.md must begin with a --- frontmatter line"); //$NON-NLS-1$
        }
        int end = text.indexOf('\n' + FENCE + '\n', FENCE.length());
        if (end < 0)
        {
            throw new IllegalArgumentException("frontmatter has no closing --- line"); //$NON-NLS-1$
        }
        Map<String, String> fields = new LinkedHashMap<>();
        for (String line : text.substring(FENCE.length() + 1, end + 1).split("\n")) //$NON-NLS-1$
        {
            int colon = line.indexOf(": "); //$NON-NLS-1$
            if (colon <= 0 || !line.substring(0, colon).matches("[a-z][a-z0-9-]*")) //$NON-NLS-1$
            {
                throw new IllegalArgumentException("frontmatter line is not 'key: value': " + line); //$NON-NLS-1$
            }
            String value = scalar(line.substring(colon + 2).strip(), line);
            if (fields.put(line.substring(0, colon), value) != null)
            {
                throw new IllegalArgumentException("frontmatter key repeated: " + line); //$NON-NLS-1$
            }
        }
        return fields;
    }

    private static String scalar(String value, String line)
    {
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            String inner = value.substring(1, value.length() - 1);
            if (inner.indexOf('"') >= 0 || inner.indexOf('\\') >= 0)
            {
                throw new IllegalArgumentException("quoted frontmatter value with escapes: " + line); //$NON-NLS-1$
            }
            return inner;
        }
        // A plain YAML scalar: no indicator first, and no ": " or " #" that YAML would read differently.
        if (value.isEmpty() || "-?:,[]{}#&*!|>'\"%@`".indexOf(value.charAt(0)) >= 0 //$NON-NLS-1$
            || value.contains(": ") || value.contains(" #")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            throw new IllegalArgumentException("frontmatter value is not a plain scalar: " + line); //$NON-NLS-1$
        }
        return value;
    }

    private static String sha256(byte[] bytes)
    {
        try
        {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); //$NON-NLS-1$
        }
        catch (NoSuchAlgorithmException e)
        {
            throw new IllegalStateException(e);
        }
    }

    /** Reads a file of this bundle; the class loader when no OSGi bundle is present. */
    static byte[] bundleFile(String path)
    {
        Bundle bundle = FrameworkUtil.getBundle(SkillCatalogue.class);
        URL url = bundle != null ? bundle.getEntry(path) : null;
        if (url == null)
        {
            url = SkillCatalogue.class.getResource('/' + path);
        }
        if (url == null)
        {
            return null;
        }
        try (InputStream in = url.openStream())
        {
            return in.readAllBytes();
        }
        catch (IOException e)
        {
            Log.warning("Bundled skill unreadable: " + path, e); //$NON-NLS-1$
            return null;
        }
    }

    private static final class Bundled
    {
        static final SkillCatalogue INSTANCE = new SkillCatalogue(SkillCatalogue::bundleFile);
    }
}
