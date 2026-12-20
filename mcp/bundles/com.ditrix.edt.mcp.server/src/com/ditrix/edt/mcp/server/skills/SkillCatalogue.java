/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.skills;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

import com.ditrix.edt.mcp.server.host.Log;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * The bundled workflow skills (Agent Skills format, SEP-2640 resource mapping): each is one {@code SKILL.md} served as
 * {@code skill://<name>/SKILL.md}. A URI resolves only by exact lookup in the fixed map built from {@link #NAMES};
 * nothing of a URI is ever joined into a path. Files are read once; digest and size are computed from the served bytes.
 * The tools a skill covers are the space-separated {@value #TOOLS_KEY} entry of its frontmatter {@code metadata} map;
 * this class is the one owner of the pointers from a tool's guide and errors to its skills.
 */
public final class SkillCatalogue
{
    /** URI scheme of a skill file. */
    public static final String SCHEME = "skill://"; //$NON-NLS-1$

    /** The one file every bundled skill has. */
    public static final String SKILL_FILE = "SKILL.md"; //$NON-NLS-1$

    /** Bundle folder that holds {@code <name>/SKILL.md}. */
    public static final String BUNDLE_DIR = "skills/"; //$NON-NLS-1$

    /** The Agent Skills frontmatter map for properties the format does not define. */
    public static final String METADATA_KEY = "metadata"; //$NON-NLS-1$

    /** The {@link #METADATA_KEY} entry listing the covered tools, space-separated. */
    public static final String TOOLS_KEY = "edt-mcp-tools"; //$NON-NLS-1$

    /** The bundled skills, in listing order; a folder under {@link #BUNDLE_DIR} must be named here to be served. */
    public static final List<String> NAMES = List.of(
        "edt-work-through-tools", //$NON-NLS-1$
        "edt-metadata-changes", //$NON-NLS-1$
        "edt-bsl-code", //$NON-NLS-1$
        "edt-module-address", //$NON-NLS-1$
        "edt-long-operations", //$NON-NLS-1$
        "edt-run-and-debug"); //$NON-NLS-1$

    private static final String MIME_TEXT_MARKDOWN = "text/markdown"; //$NON-NLS-1$
    private static final String KEY_URI = "uri"; //$NON-NLS-1$
    private static final String KEY_NAME = "name"; //$NON-NLS-1$
    private static final String KEY_DESCRIPTION = "description"; //$NON-NLS-1$
    private static final String FENCE = "---"; //$NON-NLS-1$

    /**
     * One served skill: its {@code SKILL.md} text and what the manifest says of those bytes.
     *
     * @param frontmatter the parsed frontmatter: each value a {@code String} or a {@code Map<String, String>}
     * @param tools the tools the frontmatter says the skill covers, in file order
     */
    public record Skill(String name, String uri, String text, Map<String, Object> frontmatter, String digest, int size,
        List<String> tools)
    {
        /** @return the frontmatter description */
        public String description()
        {
            return (String)frontmatter.get(KEY_DESCRIPTION);
        }

        /** @return the Markdown after the closing frontmatter fence */
        public String body()
        {
            return text.substring(text.indexOf('\n' + FENCE + '\n', FENCE.length()) + FENCE.length() + 2);
        }
    }

    private final Map<String, Skill> byUri;
    private final Map<String, List<Skill>> byTool;

    /**
     * Builds a catalogue from a reader of bundle files.
     *
     * @param files reads a bundle-relative path, {@code null} when the file is absent
     */
    public SkillCatalogue(Function<String, byte[]> files)
    {
        Map<String, Skill> skills = new LinkedHashMap<>();
        Map<String, List<Skill>> tools = new LinkedHashMap<>();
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
                for (String tool : skill.tools())
                {
                    tools.computeIfAbsent(tool, key -> new ArrayList<>()).add(skill);
                }
            }
            catch (IllegalArgumentException e)
            {
                Log.warning("Bundled skill not served: " + name + ": " + e.getMessage()); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        byUri = Collections.unmodifiableMap(skills);
        tools.replaceAll((tool, list) -> List.copyOf(list));
        byTool = Collections.unmodifiableMap(tools);
    }

    /** @return the catalogue of the skills bundled in this plugin, read on first use */
    public static SkillCatalogue bundled()
    {
        return Bundled.INSTANCE;
    }

    /** @return the {@code SKILL.md} URI of the named skill */
    public static String uriOf(String name)
    {
        return SCHEME + name + '/' + SKILL_FILE;
    }

    /** @return whether {@code uri} is in the skill scheme (served or not) */
    public static boolean isSkillUri(String uri)
    {
        return uri != null && uri.startsWith(SCHEME);
    }

    /** @return the served skills, in listing order */
    public Collection<Skill> skills()
    {
        return byUri.values();
    }

    /**
     * @param toolName a tool name, may be {@code null}
     * @return the skills that list the tool, in listing order; empty when none does
     */
    public List<Skill> skillsFor(String toolName)
    {
        return toolName == null ? List.of() : byTool.getOrDefault(toolName, List.of());
    }

    /**
     * The line a tool's guide carries under its description; it names every skill that lists the tool, in listing
     * order.
     *
     * @param toolName the tool
     * @return the line without a line end, or {@code null} when no skill lists the tool
     */
    public String guidePointer(String toolName)
    {
        List<Skill> skills = skillsFor(toolName);
        if (skills.isEmpty())
        {
            return null;
        }
        if (skills.size() == 1)
        {
            String name = skills.get(0).name();
            return "Skill: `" + name + "`: load it by name, or resources/read `" + uriOf(name) + "`."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        return "Skills: " + skills.stream().map(s -> '`' + s.name() + '`').collect(Collectors.joining(", ")) //$NON-NLS-1$ //$NON-NLS-2$
            + ": load one by name, or resources/read `" + SCHEME + "<name>/" + SKILL_FILE + "`."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * The sentence a tool's error text carries after the guide hint; it names every skill that lists the tool.
     *
     * @param toolName the failing tool
     * @return the sentence with a leading space, or {@code ""} when no skill lists the tool
     */
    public String errorPointer(String toolName)
    {
        List<Skill> skills = skillsFor(toolName);
        if (skills.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        return (skills.size() == 1 ? " Skill: " : " Skills: ") //$NON-NLS-1$ //$NON-NLS-2$
            + skills.stream().map(Skill::uri).collect(Collectors.joining(", ")) + '.'; //$NON-NLS-1$
    }

    /** The {@code resources/list} entries of the skill files, per SEP-2640 "Resource Metadata". */
    public JsonArray resourceEntries()
    {
        JsonArray resources = new JsonArray();
        for (Skill skill : byUri.values())
        {
            JsonObject resource = new JsonObject();
            resource.addProperty(KEY_URI, skill.uri());
            resource.addProperty(KEY_NAME, skill.name());
            resource.addProperty(KEY_DESCRIPTION, skill.description());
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
    public JsonObject read(String uri)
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
    public JsonObject listResult()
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
    public JsonObject getResult(String uri)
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
        JsonObject file = new JsonObject();
        file.addProperty(KEY_URI, skill.uri());
        file.addProperty("digest", skill.digest()); //$NON-NLS-1$
        file.addProperty("size", skill.size()); //$NON-NLS-1$
        JsonArray resources = new JsonArray();
        resources.add(file);
        JsonObject entry = new JsonObject();
        entry.addProperty(KEY_URI, skill.uri());
        entry.add("frontmatter", frontmatterJson(skill.frontmatter())); //$NON-NLS-1$
        entry.add("resources", resources); //$NON-NLS-1$
        return entry;
    }

    /** The frontmatter as the JSON a YAML parser reads from it: strings, and maps of strings. */
    static JsonObject frontmatterJson(Map<String, Object> frontmatter)
    {
        JsonObject json = new JsonObject();
        for (Map.Entry<String, Object> field : frontmatter.entrySet())
        {
            if (field.getValue() instanceof Map<?, ?> map)
            {
                JsonObject nested = new JsonObject();
                map.forEach((key, value) -> nested.addProperty((String)key, (String)value));
                json.add(field.getKey(), nested);
            }
            else
            {
                json.addProperty(field.getKey(), (String)field.getValue());
            }
        }
        return json;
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
        Map<String, Object> frontmatter = frontmatter(text);
        if (!name.equals(frontmatter.get(KEY_NAME)))
        {
            throw new IllegalArgumentException("frontmatter name '" + frontmatter.get(KEY_NAME) //$NON-NLS-1$
                + "' differs from its folder"); //$NON-NLS-1$
        }
        if (!(frontmatter.get(KEY_DESCRIPTION) instanceof String description) || description.isBlank())
        {
            throw new IllegalArgumentException("frontmatter has no description"); //$NON-NLS-1$
        }
        byte[] served = text.getBytes(StandardCharsets.UTF_8);
        return new Skill(name, uriOf(name), text, frontmatter, "sha256:" + sha256(served), served.length, //$NON-NLS-1$
            tools(frontmatter));
    }

    /** The covered tools: the {@link #TOOLS_KEY} entry of the {@link #METADATA_KEY} map, split on spaces. */
    static List<String> tools(Map<String, Object> frontmatter)
    {
        Object metadata = frontmatter.get(METADATA_KEY);
        if (metadata == null)
        {
            return List.of();
        }
        if (!(metadata instanceof Map<?, ?> map))
        {
            throw new IllegalArgumentException("frontmatter metadata must be a map"); //$NON-NLS-1$
        }
        Object listed = map.get(TOOLS_KEY);
        if (listed == null || ((String)listed).isBlank())
        {
            return List.of();
        }
        LinkedHashSet<String> tools = new LinkedHashSet<>();
        for (String tool : ((String)listed).strip().split("\\s+")) //$NON-NLS-1$
        {
            if (!tools.add(tool))
            {
                throw new IllegalArgumentException(TOOLS_KEY + " lists " + tool + " twice"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return List.copyOf(tools);
    }

    /**
     * Reads the frontmatter with the bundled YAML parser and accepts one shape: string keys, each value a string or a
     * map of strings. The JSON rendering is therefore that parser's own reading of the file; anything it reads as
     * another type, and anything it cannot read, is refused.
     */
    static Map<String, Object> frontmatter(String text)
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
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        Object loaded;
        try
        {
            loaded = new Yaml(new SafeConstructor(options)).load(text.substring(FENCE.length() + 1, end + 1));
        }
        catch (YAMLException e)
        {
            throw new IllegalArgumentException("frontmatter is not valid YAML: " + e.getMessage(), e); //$NON-NLS-1$
        }
        if (!(loaded instanceof Map<?, ?> map))
        {
            throw new IllegalArgumentException("frontmatter is not a YAML map"); //$NON-NLS-1$
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        map.forEach((key, value) -> fields.put(stringKey(key),
            value instanceof Map<?, ?> nested ? strings(nested, key) : stringValue(value, key)));
        return Collections.unmodifiableMap(fields);
    }

    private static Map<String, String> strings(Map<?, ?> nested, Object owner)
    {
        if (nested.isEmpty())
        {
            throw new IllegalArgumentException("frontmatter map is empty: " + owner); //$NON-NLS-1$
        }
        Map<String, String> strings = new LinkedHashMap<>();
        nested.forEach((key, value) -> strings.put(stringKey(key), stringValue(value, key)));
        return Collections.unmodifiableMap(strings);
    }

    private static String stringKey(Object key)
    {
        if (!(key instanceof String text))
        {
            throw new IllegalArgumentException("frontmatter key is not a string: " + key); //$NON-NLS-1$
        }
        return text;
    }

    private static String stringValue(Object value, Object key)
    {
        if (!(value instanceof String text))
        {
            throw new IllegalArgumentException("frontmatter value of '" + key + "' is not a string or a map of strings"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return text;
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
