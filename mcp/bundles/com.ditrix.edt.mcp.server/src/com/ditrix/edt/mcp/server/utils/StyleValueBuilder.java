/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Locale;
import java.util.List;
import java.util.Objects;

import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.mcore.AutoColor;
import com._1c.g5.v8.dt.mcore.Color;
import com._1c.g5.v8.dt.mcore.ColorDef;
import com._1c.g5.v8.dt.mcore.ColorRef;
import com._1c.g5.v8.dt.mcore.ColorValue;
import com._1c.g5.v8.dt.mcore.Font;
import com._1c.g5.v8.dt.mcore.FontDef;
import com._1c.g5.v8.dt.mcore.FontRef;
import com._1c.g5.v8.dt.mcore.FontValue;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.MutableFont;
import com._1c.g5.v8.dt.mcore.StyleAppearanceItem;
import com._1c.g5.v8.dt.mcore.Value;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.StyleItem;
import com._1c.g5.v8.dt.metadata.mdclass.StyleElementType;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/**
 * Builds the mcore {@link Value} (a {@link ColorValue} or a {@link FontValue}) of a
 * {@link com._1c.g5.v8.dt.metadata.mdclass.StyleItem StyleItem} from the structured JSON a client
 * passes to {@code modify_metadata}'s {@code value} property or a typed DCS parameter, and the
 * matching {@link StyleElementType} (so a style item's {@code type} stays consistent with its value).
 *
 * <p>Accepted shapes (exactly one of {@code color} / {@code font}):</p>
 * <ul>
 * <li><b>Color</b> {@code {color:{red:0-255, green:0-255, blue:0-255}}} - an explicit RGB color;
 * {@code {color:"auto"}} - the platform automatic color; or
 * {@code {color:{style:"Name"}}} / {@code {color:{palette:"Name"}}} - a named project color, a
 * style or palette name falling back to the platform color of that source and name; or
 * {@code {color:{web:"Name"}}} / {@code {color:{windows:"Name"}}} - a platform web or Windows color.
 * Platform colors resolve only through a resolver that carries the platform color catalogue.</li>
 * <li><b>Font</b> {@code {font:{faceName?, height?, bold?, italic?, underline?, strikeout?}}} -
 * at least one of the listed members must be present.</li>
 * </ul>
 *
 * <p>The build never mutates the project model: it instantiates the value wrapper via
 * {@link McoreFactory}; for a named color it reads and references the resolved appearance item.
 * The caller attaches the resulting {@link Result#value} inside its own write transaction.</p>
 */
public final class StyleValueBuilder
{
    private static final String FACE_NAME = "faceName"; //$NON-NLS-1$
    private static final String HEIGHT = "height"; //$NON-NLS-1$
    private static final String ITALIC = "italic"; //$NON-NLS-1$
    private static final String UNDERLINE = "underline"; //$NON-NLS-1$
    private static final String STRIKEOUT = "strikeout"; //$NON-NLS-1$

    /** Minimum allowed RGB component value. */
    private static final int RGB_MIN = 0;
    /** Maximum allowed RGB component value. */
    private static final int RGB_MAX = 255;
    /** Error-message fragment between the expected range/value and the actual one. */
    private static final String GOT_SEPARATOR = ", got "; //$NON-NLS-1$

    private static final String COLOR_FORMS = "Use {color:{red:0-255, green:0-255, blue:0-255}}, " //$NON-NLS-1$
        + "{color:'auto'}, or a named color {color:{<source>:'<Name>'}} with source style " //$NON-NLS-1$
        + "(a configuration style item or a platform style color), palette, web or windows - " //$NON-NLS-1$
        + "e.g. {color:{web:'Red'}} or {color:{style:'FormBackColor'}}."; //$NON-NLS-1$

    /** Resolves a named color by the shared source, precedence and refusal rule. */
    @FunctionalInterface
    public interface NamedColorResolver
    {
        /** @return the shared lookup result, including an actionable refusal when unresolved */
        AppearanceValueBuilder.Result resolveColor(String source, String name);
    }

    /** A successfully built style value (the mcore {@link Value} + the matching element {@link StyleElementType}),
     * or an actionable {@link #error} message. Exactly one of {@code error} / {@code value} is set. */
    public static final class Result
    {
        /** The actionable error message when the input was invalid; {@code null} on success. */
        public final String error;
        /** The built mcore value (a {@link ColorValue} or {@link FontValue}); {@code null} on error. */
        public final Value value;
        /** The style element type matching the value ({@code COLOR} / {@code FONT}); {@code null} on error. */
        public final StyleElementType type;
        /** A short human-readable summary of the applied value (for the result echo); {@code null} on error. */
        public final String summary;

        private Result(String error, Value value, StyleElementType type, String summary)
        {
            this.error = error;
            this.value = value;
            this.type = type;
            this.summary = summary;
        }

        static Result error(String message)
        {
            return new Result(message, null, null, null);
        }

        static Result ok(Value value, StyleElementType type, String summary)
        {
            return new Result(null, value, type, summary);
        }
    }

    private StyleValueBuilder()
    {
        // utility class
    }

    /**
     * Builds the style value from the structured {@code value} JSON.
     *
     * @param raw the {@code value} JSON element ({@code {color:...}} or {@code {font:...}})
     * @return the built {@link Result} (its {@link Result#error} is non-null on invalid input)
     */
    public static Result build(JsonElement raw)
    {
        return build(raw, null);
    }

    /**
     * Builds a style value, resolving named colors against the caller's project model.
     *
     * @param raw structured style value JSON
     * @param namedColors project color resolver; required only for style/palette forms
     * @return built value or an actionable refusal
     */
    public static Result build(JsonElement raw, NamedColorResolver namedColors)
    {
        if (raw == null || !raw.isJsonObject())
        {
            return Result.error("A StyleItem 'value' must be a structured object: " //$NON-NLS-1$
                + "{color:{red,green,blue}} or {color:'auto'} for a color, or " //$NON-NLS-1$
                + "{font:{faceName?,height?,bold?,italic?,underline?,strikeout?}} for a font."); //$NON-NLS-1$
        }
        JsonObject obj = raw.getAsJsonObject();
        boolean hasColor = obj.has("color"); //$NON-NLS-1$
        boolean hasFont = obj.has("font"); //$NON-NLS-1$
        if (hasColor && hasFont)
        {
            return Result.error("A StyleItem 'value' must set EITHER 'color' OR 'font', not both."); //$NON-NLS-1$
        }
        if (hasColor)
        {
            return buildColor(obj.get("color"), namedColors); //$NON-NLS-1$
        }
        if (hasFont)
        {
            return buildFont(obj.get("font")); //$NON-NLS-1$
        }
        return Result.error("A StyleItem 'value' needs a 'color' or a 'font' member, e.g. " //$NON-NLS-1$
            + "{color:{red:255,green:0,blue:0}} or {font:{faceName:'Arial',height:12,bold:true}}."); //$NON-NLS-1$
    }

    private static Result buildColor(JsonElement colorEl, NamedColorResolver namedColors)
    {
        // The automatic color is expressed as the string "auto" (or {auto:true}); anything else is an
        // explicit RGB object.
        if (isAuto(colorEl))
        {
            ColorValue colorValue = McoreFactory.eINSTANCE.createColorValue();
            colorValue.setValue(McoreFactory.eINSTANCE.createAutoColor());
            return Result.ok(colorValue, StyleElementType.COLOR, "Color=Auto"); //$NON-NLS-1$
        }
        if (colorEl == null || !colorEl.isJsonObject())
        {
            return Result.error("A 'color' value must be {red:0-255, green:0-255, blue:0-255} or " //$NON-NLS-1$
                + "the string 'auto'."); //$NON-NLS-1$
        }
        JsonObject color = colorEl.getAsJsonObject();
        String source = null;
        int sources = 0;
        for (String member : AppearanceValueBuilder.COLOR_SOURCES.keySet())
        {
            if (color.has(member))
            {
                source = member;
                sources++;
            }
        }
        if (source != null)
        {
            return buildNamedColor(color, source, sources, namedColors);
        }
        Integer red = intMember(color, "red"); //$NON-NLS-1$
        Integer green = intMember(color, "green"); //$NON-NLS-1$
        Integer blue = intMember(color, "blue"); //$NON-NLS-1$
        if (red == null || green == null || blue == null)
        {
            return Result.error("An explicit 'color' needs integer red, green and blue (0-255). " //$NON-NLS-1$
                + "Use {color:'auto'} for the automatic color."); //$NON-NLS-1$
        }
        String rangeError = validateRgb(red, green, blue);
        if (rangeError != null)
        {
            return Result.error(rangeError);
        }
        ColorDef colorDef = McoreFactory.eINSTANCE.createColorDef();
        colorDef.setRed(red);
        colorDef.setGreen(green);
        colorDef.setBlue(blue);
        ColorValue colorValue = McoreFactory.eINSTANCE.createColorValue();
        colorValue.setValue(colorDef);
        return Result.ok(colorValue, StyleElementType.COLOR,
            "Color RGB(" + red + ", " + green + ", " + blue + ")"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    /** A color named by {@code source}, the only one of the {@code sources} named members of {@code color}. */
    private static Result buildNamedColor(JsonObject color, String source, int sources,
        NamedColorResolver namedColors)
    {
        if (sources > 1 || color.size() != 1)
        {
            return Result.error("A named 'color' must be exactly one of {style:'<name>'}, " //$NON-NLS-1$
                + "{palette:'<name>'}, {web:'<name>'} or {windows:'<name>'}, with no RGB or other " //$NON-NLS-1$
                + "members."); //$NON-NLS-1$
        }
        String name = strictStringMember(color, source);
        if (name == null || name.trim().isEmpty())
        {
            return Result.error("A named 'color' needs a non-empty string name: " //$NON-NLS-1$
                + "{color:{" + source + ":'<name>'}}."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return namedColor(source, name.trim(), namedColors);
    }

    /**
     * The body member that names a color of a catalogue prefix ({@code Web} to {@code web}), the
     * inverse of the named-color forms; {@code null} for a prefix no body names.
     */
    static String namedColorMember(String prefix)
    {
        for (java.util.Map.Entry<String, String> entry : AppearanceValueBuilder.COLOR_SOURCES.entrySet())
        {
            if (entry.getValue().equals(prefix)) return entry.getKey();
        }
        return null;
    }

    /** Constructs the DCS/StyleItem wrapper around the shared named-color lookup result. */
    private static Result namedColor(String source, String name, NamedColorResolver namedColors)
    {
        String prefix = AppearanceValueBuilder.COLOR_SOURCES.get(source);
        AppearanceValueBuilder.Result resolved = namedColors == null
            ? AppearanceValueBuilder.namedColor(prefix, name, null, null, COLOR_FORMS)
            : namedColors.resolveColor(prefix, name);
        if (resolved.error != null) return Result.error(resolved.error);
        if (resolved.configurationItem != null)
        {
            AppearanceValueBuilder.bind(resolved.value, resolved.configurationItem);
        }
        ColorValue colorValue = McoreFactory.eINSTANCE.createColorValue();
        colorValue.setValue((Color)resolved.value);
        return Result.ok(colorValue, StyleElementType.COLOR, "Color=" + prefix + "." + name); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The font writer's body for a stored FontDef; valid only where fontRefusal returns null. */
    static JsonObject fontBody(FontDef definition)
    {
        JsonObject body = new JsonObject();
        if (definition.getFaceName() != null) body.addProperty(FACE_NAME, definition.getFaceName());
        // Zero means an omitted height to this writer; fontRefusal compares the stored float.
        float height = definition.getHeight();
        if (height > 0) body.addProperty(HEIGHT, (int)height);
        body.addProperty("bold", definition.isBold()); //$NON-NLS-1$
        body.addProperty(ITALIC, definition.isItalic());
        body.addProperty(UNDERLINE, definition.isUnderline());
        body.addProperty(STRIKEOUT, definition.isStrikeout());
        return body;
    }

    /** Dry-runs the real font writer; only an exactly reproducible stored font can be replaced. */
    static String fontRefusal(Font font)
    {
        if (!(font instanceof FontDef))
        {
            return "font form " + (font == null ? "null" : font.eClass().getName()) //$NON-NLS-1$ //$NON-NLS-2$
                + " cannot be written; the font writer emits FontDef"; //$NON-NLS-1$
        }
        FontDef definition = (FontDef)font;
        float height = definition.getHeight();
        if (!Float.isFinite(height) || height < 0 || height > (float)Integer.MAX_VALUE
            || height != Math.rint(height))
        {
            return fontRebuildRefusal("font height " + Float.toString(height) //$NON-NLS-1$
                + " is not a whole number in the supported range; the font writer takes an integer height"); //$NON-NLS-1$
        }
        return validateFontScale(definition);
    }

    private static String validateFontScale(FontDef definition)
    {
        if (definition.getScale() != 100)
        {
            return fontRebuildRefusal("font scale " + definition.getScale() //$NON-NLS-1$
                + " cannot be written; the font writer uses scale 100"); //$NON-NLS-1$
        }

        // Explicit false flags keep even the writer's all-default output representable. Scale
        // and every other feature the writer leaves alone must retain its factory default.
        Result result = buildFont(fontBody(definition));
        if (result.error != null)
        {
            return fontRebuildRefusal("font writer dry run refused the stored font: " + result.error); //$NON-NLS-1$
        }
        Font rebuilt = ((FontValue)result.value).getValue();
        if (EcoreUtil.equals(definition, rebuilt)) return null;

        for (EStructuralFeature feature : definition.eClass().getEAllStructuralFeatures())
        {
            Object storedValue = definition.eGet(feature);
            Object rebuiltValue = rebuilt.eGet(feature);
            boolean storedSet = definition.eIsSet(feature);
            boolean rebuiltSet = rebuilt.eIsSet(feature);
            if (storedSet != rebuiltSet || !Objects.equals(storedValue, rebuiltValue))
            {
                return fontRebuildRefusal("font " + feature.getName() + " " + fontFeatureValue(storedValue) //$NON-NLS-1$ //$NON-NLS-2$
                    + " (set=" + storedSet + "), rebuilt " + fontFeatureValue(rebuiltValue) //$NON-NLS-1$ //$NON-NLS-2$
                    + " (set=" + rebuiltSet + "); the font writer cannot reproduce the stored font exactly"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return fontRebuildRefusal("the font writer cannot reproduce the stored font's model class exactly"); //$NON-NLS-1$
    }

    private static String fontFeatureValue(Object value)
    {
        if (value instanceof Float) return Float.toString((Float)value);
        if (value instanceof String) return new JsonPrimitive((String)value).toString();
        return String.valueOf(value);
    }

    private static String fontRebuildRefusal(String reason)
    {
        return reason + ". Correct the font in the DCS designer or use action='update' to keep it."; //$NON-NLS-1$
    }

    private static Result buildFont(JsonElement fontEl)
    {
        if (fontEl == null || !fontEl.isJsonObject())
        {
            return Result.error("A 'font' value must be an object with at least one of faceName, " //$NON-NLS-1$
                + "height, bold, italic, underline, strikeout."); //$NON-NLS-1$
        }
        FontMembers members = parseFontMembers(fontEl.getAsJsonObject(), false);
        if (members.isEmpty())
        {
            return Result.error("A 'font' value needs at least one of faceName, height, bold, " //$NON-NLS-1$
                + "italic, underline, strikeout."); //$NON-NLS-1$
        }
        Integer height = members.height;
        if (height != null && height <= 0)
        {
            return Result.error("Font height must be a positive integer, got " + height + "."); //$NON-NLS-1$ //$NON-NLS-2$
        }

        FontDef fontDef = McoreFactory.eINSTANCE.createFontDef();
        applyFontMembers(fontDef, members);
        FontValue fontValue = McoreFactory.eINSTANCE.createFontValue();
        fontValue.setValue(fontDef);
        return Result.ok(fontValue, StyleElementType.FONT,
            summarizeFont(members.faceName, height, Boolean.TRUE.equals(members.bold),
                Boolean.TRUE.equals(members.italic), Boolean.TRUE.equals(members.underline),
                Boolean.TRUE.equals(members.strikeout)));
    }

    // ---- font members (shared by a StyleItem value and a form item's font) ----------------------

    /** The font members a caller supplied; a {@code null} member was not supplied. */
    public static final class FontMembers
    {
        /** The actionable refusal, or {@code null} when every member parsed. */
        public final String error;
        /** The face name, never empty. */
        public final String faceName;
        /** The height (validated positive by the strict policy only). */
        public final Integer height;
        /** The bold flag. */
        public final Boolean bold;
        /** The italic flag. */
        public final Boolean italic;
        /** The underline flag. */
        public final Boolean underline;
        /** The strikeout flag. */
        public final Boolean strikeout;
        /** The scale percent - a member of the strict vocabulary only. */
        public final Integer scale;

        private FontMembers(String error, String faceName, Integer height, Boolean[] flags,
            Integer scale)
        {
            this.error = error;
            this.faceName = faceName;
            this.height = height;
            this.bold = flags[0];
            this.italic = flags[1];
            this.underline = flags[2];
            this.strikeout = flags[3];
            this.scale = scale;
        }

        static FontMembers error(String message)
        {
            return new FontMembers(message, null, null, new Boolean[FONT_FLAGS.size()], null);
        }

        /** @return whether no member was supplied */
        public boolean isEmpty()
        {
            return faceName == null && height == null && bold == null && italic == null
                && underline == null && strikeout == null && scale == null;
        }
    }

    /** The font flags, in the order the model declares them. */
    private static final List<String> FONT_FLAGS =
        List.of("bold", ITALIC, UNDERLINE, STRIKEOUT); //$NON-NLS-1$

    /** Every font member, in the order the model declares them. */
    public static final List<String> FONT_MEMBERS = List.of(FACE_NAME, HEIGHT, "bold", ITALIC, //$NON-NLS-1$
        UNDERLINE, STRIKEOUT, "scale"); //$NON-NLS-1$

    /**
     * Parses the font members of a value object under one of two policies. LENIENT is the StyleItem
     * / DCS contract: values are coerced ({@code "yes"} is true, a non-integer height is dropped), an
     * empty face name counts as absent, unknown members and {@code scale} are ignored. STRICT is the
     * form-item contract: an unknown member is refused, every member must hold its own JSON type,
     * and height and scale must be positive integers.
     *
     * @param font the font object
     * @param strict which policy
     * @return the parsed members, or one carrying the refusal in {@link FontMembers#error}
     */
    public static FontMembers parseFontMembers(JsonObject font, boolean strict)
    {
        if (strict)
        {
            String refusal = strictFontRefusal(font);
            if (refusal != null)
            {
                return FontMembers.error(refusal);
            }
        }
        String faceName = stringMember(font, FACE_NAME);
        Boolean[] flags = new Boolean[FONT_FLAGS.size()];
        for (int i = 0; i < flags.length; i++)
        {
            flags[i] = boolMember(font, FONT_FLAGS.get(i));
        }
        return new FontMembers(null, faceName == null || faceName.isEmpty() ? null : faceName,
            intMember(font, HEIGHT), flags, strict ? intMember(font, "scale") : null); //$NON-NLS-1$
    }

    /** The strict policy's refusal for the first member that does not hold its own type, or null. */
    private static String strictFontRefusal(JsonObject font)
    {
        for (java.util.Map.Entry<String, JsonElement> member : font.entrySet())
        {
            String key = member.getKey();
            JsonElement value = member.getValue();
            if (!FONT_MEMBERS.contains(key))
            {
                return "Unknown font member '" + key + "'."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            String refusal = strictFontValueRefusal(font, key, value);
            if (refusal != null)
            {
                return refusal;
            }
        }
        return null;
    }

    /** The strict policy's refusal for the known member {@code key} when its value is not of its type, or null. */
    private static String strictFontValueRefusal(JsonObject font, String key, JsonElement value)
    {
        if (FACE_NAME.equals(key))
        {
            String face = strictStringMember(font, key);
            if (face == null || face.trim().isEmpty())
            {
                return "Font 'faceName' must be a non-empty string, got " + value + "."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            return null;
        }
        if (FONT_FLAGS.contains(key))
        {
            if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean())
            {
                return "Font '" + key + "' must be true or false, got " + value + "."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }
            return null;
        }
        Integer number = value != null && value.isJsonPrimitive()
            && value.getAsJsonPrimitive().isNumber() ? intMember(font, key) : null;
        if (number == null || number <= 0)
        {
            return "Font '" + key + "' must be a positive integer, got " + value + "."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        return null;
    }

    /**
     * Sets exactly the supplied members on a font. On a reference ({@code FontRef}) an omitted member
     * therefore stays UNSET - inherited from the referenced font.
     *
     * @param font a {@code FontDef}, a {@code FontRef} or another mutable font
     * @param members the parsed members
     */
    public static void applyFontMembers(Font font, FontMembers members)
    {
        if (!(font instanceof MutableFont))
        {
            return;
        }
        MutableFont target = (MutableFont)font;
        if (members.faceName != null)
        {
            target.setFaceName(members.faceName);
        }
        if (members.height != null)
        {
            target.setHeight((float)members.height.intValue());
        }
        if (members.bold != null)
        {
            target.setBold(members.bold);
        }
        if (members.italic != null)
        {
            target.setItalic(members.italic);
        }
        if (members.underline != null)
        {
            target.setUnderline(members.underline);
        }
        if (members.strikeout != null)
        {
            target.setStrikeout(members.strikeout);
        }
        if (members.scale != null && font instanceof FontDef)
        {
            ((FontDef)font).setScale(members.scale);
        }
        else if (members.scale != null && font instanceof FontRef)
        {
            ((FontRef)font).setScale(members.scale);
        }
    }

    // ---- rendering (shared by the get_metadata_details formatter) -------------------------------

    /**
     * Renders a {@link Color} (an {@link AutoColor} or an explicit {@link ColorDef}) to a readable
     * string. {@code AutoColor} extends {@code ColorDef}, so the {@code AutoColor} check MUST come
     * first (otherwise an automatic color would render as {@code RGB(0,0,0)}).
     *
     * @param color the color (may be {@code null})
     * @return {@code "Auto"}, {@code "RGB(r, g, b)"}, the class name for an unknown color, or {@code null}
     */
    public static String renderColor(Color color)
    {
        if (color == null)
        {
            return null;
        }
        if (color instanceof AutoColor)
        {
            return "Auto"; //$NON-NLS-1$
        }
        if (color instanceof ColorDef)
        {
            ColorDef def = (ColorDef)color;
            return "RGB(" + def.getRed() + ", " + def.getGreen() + ", " + def.getBlue() + ")"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        }
        if (color instanceof ColorRef)
        {
            String name = AppearanceValueBuilder.colorReferenceName((ColorRef)color);
            if (name != null)
            {
                return name;
            }
        }
        return color.eClass().getName();
    }

    /**
     * Creates the resolver used by both DCS typed values and {@code modify_metadata}. The platform
     * stores the serializable named color on the metadata item's {@code appearanceItem}; a style
     * item is usable here only when that object is an mcore {@link StyleColor}, and a palette item
     * only when it is an mcore {@link PaletteColor}.
     */
    public static NamedColorResolver forConfiguration(Configuration configuration)
    {
        return forConfiguration(configuration, null);
    }

    /**
     * {@link #forConfiguration(Configuration)} that also resolves platform colors from the given
     * platform color catalogue ({@link AppearanceValueBuilder#colorCatalogue}).
     *
     * @param configuration the project configuration, may be {@code null}
     * @param colorCatalogue the platform color catalogue of the project's version, may be {@code null}
     * @return the resolver
     */
    public static NamedColorResolver forConfiguration(Configuration configuration,
        IEObjectProvider colorCatalogue)
    {
        return (source, name) -> AppearanceValueBuilder.namedColor(source, name, configuration,
            colorCatalogue, COLOR_FORMS);
    }

    /**
     * A configuration style item by its programmatic Name (case-insensitive), whatever it holds.
     *
     * @param configuration the configuration, may be {@code null}
     * @param name the item name, may be {@code null}
     * @return the StyleItem, or {@code null}
     */
    public static StyleItem findStyleItem(Configuration configuration, String name)
    {
        MdObject item = MetadataTypeUtils.findObject(configuration,
            MdClassPackage.Literals.STYLE_ITEM.getName(), name);
        return item instanceof StyleItem ? (StyleItem)item : null;
    }

    /**
     * A configuration palette color by its programmatic Name (case-insensitive), whatever it holds.
     *
     * @param configuration the configuration, may be {@code null}
     * @param name the item name, may be {@code null}
     * @return the PaletteColor, or {@code null}
     */
    public static com._1c.g5.v8.dt.metadata.mdclass.PaletteColor findPaletteColor(
        Configuration configuration, String name)
    {
        MdObject item = MetadataTypeUtils.findObject(configuration,
            MdClassPackage.Literals.PALETTE_COLOR.getName(), name);
        return item instanceof com._1c.g5.v8.dt.metadata.mdclass.PaletteColor
            ? (com._1c.g5.v8.dt.metadata.mdclass.PaletteColor)item : null;
    }

    /**
     * The inferred appearance item a style item / palette color publishes - what a ColorRef or a
     * FontRef points at.
     *
     * @param item a StyleItem or an mdclass PaletteColor, may be {@code null}
     * @return its appearance item, or {@code null}
     */
    public static StyleAppearanceItem appearanceOf(MdObject item)
    {
        if (item instanceof StyleItem)
        {
            return ((StyleItem)item).getAppearanceItem();
        }
        if (item instanceof com._1c.g5.v8.dt.metadata.mdclass.PaletteColor)
        {
            return ((com._1c.g5.v8.dt.metadata.mdclass.PaletteColor)item).getAppearanceItem();
        }
        return null;
    }

    /**
     * Renders a {@link Font} (an explicit {@link FontDef}) to a readable string showing the face
     * name, height and the bold/italic/underline/strikeout flags.
     *
     * @param font the font (may be {@code null})
     * @return the readable description, the class name for an unknown font, or {@code null}
     */
    public static String renderFont(Font font)
    {
        if (font == null)
        {
            return null;
        }
        if (!(font instanceof FontDef))
        {
            return font.eClass().getName();
        }
        FontDef def = (FontDef)font;
        StringBuilder sb = new StringBuilder();
        String faceName = def.getFaceName();
        if (faceName != null && !faceName.isEmpty())
        {
            sb.append("face='").append(faceName).append('\''); //$NON-NLS-1$
        }
        if (def.getHeight() > 0)
        {
            appendSeparator(sb);
            sb.append("height=").append(formatHeight(def.getHeight())); //$NON-NLS-1$
        }
        appendFlag(sb, "bold", def.isBold()); //$NON-NLS-1$
        appendFlag(sb, ITALIC, def.isItalic());
        appendFlag(sb, UNDERLINE, def.isUnderline());
        appendFlag(sb, STRIKEOUT, def.isStrikeout());
        return sb.length() > 0 ? sb.toString() : null;
    }

    // ---- internals ------------------------------------------------------------------------------

    private static boolean isAuto(JsonElement colorEl)
    {
        if (colorEl != null && colorEl.isJsonPrimitive())
        {
            JsonPrimitive p = colorEl.getAsJsonPrimitive();
            return p.isString() && "auto".equalsIgnoreCase(p.getAsString().trim()); //$NON-NLS-1$
        }
        if (colorEl != null && colorEl.isJsonObject())
        {
            Boolean auto = boolMember(colorEl.getAsJsonObject(), "auto"); //$NON-NLS-1$
            return Boolean.TRUE.equals(auto);
        }
        return false;
    }

    private static String validateRgb(int red, int green, int blue)
    {
        if (outOfRange(red))
        {
            return "red must be in range " + RGB_MIN + "-" + RGB_MAX + GOT_SEPARATOR + red + "."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        if (outOfRange(green))
        {
            return "green must be in range " + RGB_MIN + "-" + RGB_MAX + GOT_SEPARATOR + green + "."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        if (outOfRange(blue))
        {
            return "blue must be in range " + RGB_MIN + "-" + RGB_MAX + GOT_SEPARATOR + blue + "."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        return null;
    }

    private static boolean outOfRange(int component)
    {
        return component < RGB_MIN || component > RGB_MAX;
    }

    private static Integer intMember(JsonObject obj, String name)
    {
        if (obj == null || !obj.has(name))
        {
            return null;
        }
        JsonElement el = obj.get(name);
        if (el == null || !el.isJsonPrimitive())
        {
            return null;
        }
        try
        {
            double d = el.getAsDouble();
            if (d != Math.floor(d) || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE)
            {
                return null;
            }
            return Integer.valueOf((int)d);
        }
        catch (NumberFormatException e)
        {
            return null;
        }
    }

    private static String stringMember(JsonObject obj, String name)
    {
        if (obj == null || !obj.has(name))
        {
            return null;
        }
        JsonElement el = obj.get(name);
        return (el != null && el.isJsonPrimitive()) ? el.getAsString() : null;
    }

    private static String strictStringMember(JsonObject obj, String name)
    {
        if (obj == null || !obj.has(name))
        {
            return null;
        }
        JsonElement el = obj.get(name);
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()
            ? el.getAsString() : null;
    }

    private static Boolean boolMember(JsonObject obj, String name)
    {
        if (obj == null || !obj.has(name))
        {
            return null; // NOSONAR intentional tri-state Boolean; null is distinct from false for callers
        }
        JsonElement el = obj.get(name);
        if (el == null || !el.isJsonPrimitive())
        {
            return null; // NOSONAR intentional tri-state Boolean; null is distinct from false for callers
        }
        JsonPrimitive p = el.getAsJsonPrimitive();
        if (p.isBoolean())
        {
            return p.getAsBoolean();
        }
        String s = p.getAsString().trim().toLowerCase(Locale.ROOT);
        if ("true".equals(s) || "1".equals(s) || "yes".equals(s)) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            return Boolean.TRUE;
        }
        if ("false".equals(s) || "0".equals(s) || "no".equals(s)) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            return Boolean.FALSE;
        }
        return null; // NOSONAR intentional tri-state Boolean; null is distinct from false for callers
    }

    private static String summarizeFont(String faceName, Integer height, boolean bold, boolean italic,
        boolean underline, boolean strikeout)
    {
        StringBuilder sb = new StringBuilder("Font"); //$NON-NLS-1$
        if (faceName != null)
        {
            sb.append(" face='").append(faceName).append('\''); //$NON-NLS-1$
        }
        if (height != null)
        {
            sb.append(" height=").append(height); //$NON-NLS-1$
        }
        if (bold)
        {
            sb.append(" bold"); //$NON-NLS-1$
        }
        if (italic)
        {
            sb.append(" italic"); //$NON-NLS-1$
        }
        if (underline)
        {
            sb.append(" underline"); //$NON-NLS-1$
        }
        if (strikeout)
        {
            sb.append(" strikeout"); //$NON-NLS-1$
        }
        return sb.toString();
    }

    /**
     * A font height for display: a whole number without its fraction.
     *
     * @param height the height
     * @return the display text
     */
    public static String formatHeight(float height)
    {
        if (height == Math.rint(height))
        {
            return String.valueOf((int)height);
        }
        return String.valueOf(height);
    }

    private static void appendSeparator(StringBuilder sb)
    {
        if (sb.length() > 0)
        {
            sb.append(", "); //$NON-NLS-1$
        }
    }

    private static void appendFlag(StringBuilder sb, String name, boolean set)
    {
        if (!set)
        {
            return;
        }
        appendSeparator(sb);
        sb.append(name);
    }
}
