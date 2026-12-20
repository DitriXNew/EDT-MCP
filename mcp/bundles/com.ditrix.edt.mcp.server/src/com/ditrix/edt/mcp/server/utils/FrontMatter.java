/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;

/**
 * Builder for YAML frontmatter blocks prepended to Markdown tool responses.
 * <p>
 * Produces output in the format:
 * <pre>
 * ---
 * key1: value1
 * key2: value2
 * ---
 * </pre>
 * <p>
 * Fields are rendered in insertion order. String values are automatically escaped
 * for safe YAML scalar output.
 *
 * @see com.ditrix.edt.mcp.server.protocol.ToolResult
 */
public final class FrontMatter
{
    /** Pattern matching YAML special characters that require quoting. */
    private static final Pattern YAML_SPECIAL =
        Pattern.compile("[:\\#\\[\\]\\{\\},&*?|>@`!%'\"\\\\]"); //$NON-NLS-1$

    /** Pattern matching strings that look like numbers and should be quoted to stay as strings. */
    private static final Pattern NUMERIC_PATTERN =
        Pattern.compile("^[+-]?\\d+(\\.\\d+)?([eE][+-]?\\d+)?$"); //$NON-NLS-1$

    /** YAML reserved words that must be quoted to avoid misinterpretation. */
    private static final String[] YAML_RESERVED =
    {
        "true", "false", "null", "yes", "no", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        "True", "False", "Null", "Yes", "No", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        "TRUE", "FALSE", "NULL", "YES", "NO" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
    };

    private final Map<String, Object> fields = new LinkedHashMap<>();

    private FrontMatter()
    {
        // Use create() factory method
    }

    /**
     * Creates a new FrontMatter builder.
     *
     * @return new builder instance
     */
    public static FrontMatter create()
    {
        return new FrontMatter();
    }

    /**
     * Adds a string field.
     *
     * @param key field name
     * @param value field value (will be YAML-escaped if needed)
     * @return this builder for chaining
     */
    public FrontMatter put(String key, String value)
    {
        validateKey(key);
        fields.put(key, value);
        return this;
    }

    /**
     * Adds an integer field.
     *
     * @param key field name (must not be {@code null})
     * @param value field value
     * @return this builder for chaining
     */
    public FrontMatter put(String key, int value)
    {
        validateKey(key);
        fields.put(key, Integer.valueOf(value));
        return this;
    }

    /**
     * Adds a long field.
     *
     * @param key field name (must not be {@code null})
     * @param value field value
     * @return this builder for chaining
     */
    public FrontMatter put(String key, long value)
    {
        validateKey(key);
        fields.put(key, Long.valueOf(value));
        return this;
    }

    /**
     * Adds a boolean field.
     *
     * @param key field name (must not be {@code null})
     * @param value field value
     * @return this builder for chaining
     */
    public FrontMatter put(String key, boolean value)
    {
        validateKey(key);
        fields.put(key, Boolean.valueOf(value));
        return this;
    }

    /**
     * Adds a module's answer fields: {@code fqn} + {@code moduleType}, or {@code file} + {@code outsideMetadata}.
     *
     * @param module the module's answer
     * @return this builder for chaining
     */
    public FrontMatter putModule(ModuleAddressAnswer module)
    {
        module.toMap().forEach((key, value) -> {
            validateKey(key);
            fields.put(key, value);
        });
        return this;
    }

    /**
     * Adds a list of strings, rendered as a YAML flow sequence of double-quoted scalars
     * ({@code ["a", "b"]}). Every element is quoted, whatever it looks like: a plain scalar
     * inside a flow sequence can be read as another type ({@code ~}, {@code null}, {@code true},
     * {@code 1}) or end the sequence early ({@code ,}, {@code ]}), and an element here is
     * caller-supplied text such as a method name that was not found.
     *
     * @param key field name (must not be {@code null})
     * @param values the elements, in order (must not be {@code null})
     * @return this builder for chaining
     */
    public FrontMatter putList(String key, List<String> values)
    {
        validateKey(key);
        fields.put(key, new FlowSequence(values));
        return this;
    }

    /** Adds an immutable YAML flow sequence of integers (for example resulting-module line numbers). */
    public FrontMatter putIntegerList(String key, List<Integer> values)
    {
        validateKey(key);
        fields.put(key, new IntegerSequence(List.copyOf(values)));
        return this;
    }

    private record IntegerSequence(List<Integer> values)
    {
        @Override
        public String toString()
        {
            return values.toString();
        }
    }

    /** Adds object rows as a JSON flow sequence, which is also valid YAML. */
    public FrontMatter putObjectList(String key, List<? extends Map<String, ?>> values)
    {
        validateKey(key);
        // JSON permits some raw characters YAML forbids (C1 controls, for example). Apply the same
        // printable-character rule as string lists without quoting the whole sequence as a scalar.
        String json = GsonProvider.toJson(values);
        StringBuilder safe = new StringBuilder(json.length());
        for (int i = 0; i < json.length(); i++)
        {
            if (mustEscape(json, i))
            {
                safe.append(String.format("\\u%04x", (int) json.charAt(i))); //$NON-NLS-1$
            }
            else
            {
                safe.append(json.charAt(i));
            }
        }
        fields.put(key, new ObjectSequence(safe.toString()));
        return this;
    }

    private record ObjectSequence(String json)
    {
        @Override
        public String toString()
        {
            return json;
        }
    }

    /** A list value; {@link #toString()} is its YAML flow-sequence form. */
    private static final class FlowSequence
    {
        private final List<String> values;

        FlowSequence(List<String> values)
        {
            this.values = List.copyOf(values);
        }

        @Override
        public String toString()
        {
            StringBuilder sb = new StringBuilder("["); //$NON-NLS-1$
            for (int i = 0; i < values.size(); i++)
            {
                if (i > 0)
                {
                    sb.append(", "); //$NON-NLS-1$
                }
                sb.append(doubleQuoted(values.get(i)));
            }
            return sb.append(']').toString();
        }
    }

    /**
     * The value as a YAML double-quoted scalar, which is also a valid JSON string literal:
     * {@code \} and {@code "} are escaped, and so is every character YAML does not allow
     * printed raw (C0 controls, DEL, C1 controls, unpaired surrogates, U+FFFE/U+FFFF) and the
     * line and paragraph separators - {@code \n}, {@code \r}, {@code \t} by name, the rest as a
     * four-hex-digit backslash-u escape.
     *
     * @param value the element (a {@code null} renders as an empty string)
     * @return the quoted scalar
     */
    static String doubleQuoted(String value)
    {
        String text = value == null ? "" : value; //$NON-NLS-1$
        StringBuilder sb = new StringBuilder(text.length() + 2).append('"');
        for (int i = 0; i < text.length(); i++)
        {
            char ch = text.charAt(i);
            switch (ch)
            {
                case '\\':
                    sb.append("\\\\"); //$NON-NLS-1$
                    break;
                case '"':
                    sb.append("\\\""); //$NON-NLS-1$
                    break;
                case '\n':
                    sb.append("\\n"); //$NON-NLS-1$
                    break;
                case '\r':
                    sb.append("\\r"); //$NON-NLS-1$
                    break;
                case '\t':
                    sb.append("\\t"); //$NON-NLS-1$
                    break;
                default:
                    if (mustEscape(text, i))
                    {
                        sb.append(String.format("\\u%04x", (int) ch)); //$NON-NLS-1$
                    }
                    else
                    {
                        sb.append(ch);
                    }
            }
        }
        return sb.append('"').toString();
    }

    /** Whether the char at {@code i} may not appear raw inside a YAML double-quoted scalar. */
    private static boolean mustEscape(String text, int i)
    {
        char ch = text.charAt(i);
        if (ch < 0x20 || (ch >= 0x7F && ch <= 0x9F) || ch == 0x2028 || ch == 0x2029 || ch >= 0xFFFE)
        {
            return true;
        }
        if (Character.isHighSurrogate(ch))
        {
            return i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(i + 1));
        }
        if (Character.isLowSurrogate(ch))
        {
            return i == 0 || !Character.isHighSurrogate(text.charAt(i - 1));
        }
        return false;
    }

    /**
     * Renders the YAML frontmatter block.
     *
     * @return formatted frontmatter string ending with {@code ---\n}
     */
    public String build()
    {
        StringBuilder sb = new StringBuilder();
        sb.append("---\n"); //$NON-NLS-1$
        for (Map.Entry<String, Object> entry : fields.entrySet())
        {
            sb.append(entry.getKey());
            sb.append(": "); //$NON-NLS-1$
            sb.append(formatValue(entry.getValue()));
            sb.append('\n');
        }
        sb.append("---\n"); //$NON-NLS-1$
        return sb.toString();
    }

    /**
     * Renders the YAML frontmatter block and prepends it to the given markdown body.
     *
     * @param markdownBody the markdown content to wrap
     * @return frontmatter + body
     */
    public String wrapContent(String markdownBody)
    {
        return build() + markdownBody;
    }

    /**
     * Validates that the key is not {@code null}.
     *
     * @param key the key to validate
     * @throws IllegalArgumentException if key is {@code null}
     */
    private static void validateKey(String key)
    {
        if (key == null)
        {
            throw new IllegalArgumentException("FrontMatter key must not be null"); //$NON-NLS-1$
        }
    }

    /**
     * Formats a value for YAML output.
     */
    private static String formatValue(Object value)
    {
        if (value == null)
        {
            return ""; //$NON-NLS-1$
        }
        if (value instanceof Boolean || value instanceof Integer || value instanceof Long
            || value instanceof FlowSequence || value instanceof IntegerSequence || value instanceof ObjectSequence)
        {
            return value.toString();
        }
        return escapeYamlValue(value.toString());
    }

    /**
     * Escapes a string value for safe YAML scalar output.
     * <p>
     * If the value contains YAML special characters, starts/ends with whitespace,
     * or is a YAML reserved word, it is wrapped in double quotes with internal
     * {@code "} and {@code \} characters escaped.
     *
     * @param value the string value to escape
     * @return YAML-safe scalar representation
     */
    public static String escapeYamlValue(String value)
    {
        if (value == null)
        {
            return ""; //$NON-NLS-1$
        }
        if (value.isEmpty())
        {
            return "\"\""; //$NON-NLS-1$
        }

        if (!needsYamlQuoting(value))
        {
            return value;
        }

        // Wrap in double quotes, escaping \ and "
        return "\"" //$NON-NLS-1$
            + value.replace("\\", "\\\\") //$NON-NLS-1$ //$NON-NLS-2$
                .replace("\"", "\\\"") //$NON-NLS-1$ //$NON-NLS-2$
                .replace("\n", "\\n") //$NON-NLS-1$ //$NON-NLS-2$
                .replace("\r", "\\r") //$NON-NLS-1$ //$NON-NLS-2$
            + "\""; //$NON-NLS-1$
    }

    /**
     * Determines whether a non-empty string value must be wrapped in double quotes
     * to be emitted as a safe YAML scalar.
     *
     * @param value the non-empty string value to inspect
     * @return true if the value contains YAML special characters, leading/trailing
     *     whitespace, newlines, is a YAML reserved word, or looks like a number
     */
    private static boolean needsYamlQuoting(String value)
    {
        // Check if quoting is needed
        boolean needsQuoting = false;

        // Starts or ends with whitespace
        if (Character.isWhitespace(value.charAt(0))
            || Character.isWhitespace(value.charAt(value.length() - 1)))
        {
            needsQuoting = true;
        }

        // Contains YAML special characters
        if (!needsQuoting && YAML_SPECIAL.matcher(value).find())
        {
            needsQuoting = true;
        }

        // Is a YAML reserved word
        if (!needsQuoting)
        {
            for (String reserved : YAML_RESERVED)
            {
                if (reserved.equals(value))
                {
                    needsQuoting = true;
                    break;
                }
            }
        }

        return needsContentQuoting(value, needsQuoting);
    }

    private static boolean needsContentQuoting(String value, boolean needsQuoting)
    {
        // Contains newlines
        if (!needsQuoting && (value.contains("\n") || value.contains("\r"))) //$NON-NLS-1$ //$NON-NLS-2$
        {
            needsQuoting = true;
        }

        // Looks like a number — quote to preserve string type
        if (!needsQuoting && NUMERIC_PATTERN.matcher(value).matches())
        {
            needsQuoting = true;
        }

        return needsQuoting;
    }
}
