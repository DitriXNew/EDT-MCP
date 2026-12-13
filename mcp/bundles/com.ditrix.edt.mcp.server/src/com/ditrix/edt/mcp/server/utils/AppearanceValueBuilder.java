/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Map;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.mcore.Color;
import com._1c.g5.v8.dt.mcore.ColorRef;
import com._1c.g5.v8.dt.mcore.Font;
import com._1c.g5.v8.dt.mcore.FontDef;
import com._1c.g5.v8.dt.mcore.FontRef;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.StyleAppearanceItem;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.AppearanceLookup.Kind;
import com.google.gson.JsonElement;

/**
 * Builds and renders the value of a plain contained mcore {@link Color} or {@link Font} property - a
 * form item's {@code textColor}, {@code titleFont}, ... (issue #660) - in the EDT designer's grammar:
 *
 * <ul>
 * <li><b>Color</b> {@code {color:{red,green,blue}}} (a {@link com._1c.g5.v8.dt.mcore.ColorDef}); {@code {color:'auto'}}
 * (clears the property - the designer's Clear); a NAMED color {@code {color:'<Source>.<Name>'}} or
 * {@code {color:{<source>:'<Name>'}}} (a {@link ColorRef}), the source being {@code Style} (a
 * configuration style item, else a platform style color), {@code Palette} (a configuration palette
 * color, else a platform one), {@code Web} or {@code Windows}.</li>
 * <li><b>Font</b> an absolute {@code {font:{faceName?,height?,bold?,italic?,underline?,strikeout?,scale?}}}
 * (a {@link FontDef}); {@code {font:'auto'}} (clears); a REFERENCE {@code {font:'<Source>.<Name>'}} or
 * {@code {font:{<source>:'<Name>', <overrides>?}}} (a {@link FontRef}), the source being {@code Style}
 * (a configuration style item, else a platform style font) or {@code System}; only the overrides
 * given are set, the rest stays inherited.</li>
 * </ul>
 *
 * <p>Platform names come from {@link PlatformCatalogue} (English names only - the platform registers
 * no others). A configuration item is found through the shared {@link StyleValueBuilder} lookup; the
 * built reference then carries NO target: the caller {@link #bind binds} it to the item re-fetched
 * inside its write transaction, so nothing read elsewhere is attached to the model. The RGB and font
 * member shapes are parsed by {@link StyleValueBuilder}, whose StyleItem / DCS behaviour is
 * unchanged.</p>
 */
public final class AppearanceValueBuilder
{
    /** The wrapper member of a colour value. */
    public static final String COLOR = "color"; //$NON-NLS-1$

    /** The wrapper member of a font value. */
    public static final String FONT = "font"; //$NON-NLS-1$

    /**
     * The accepted colour shapes in one line, for the assignable listing. Each form is inline code: the
     * listing is a Markdown table, and a renderer would drop a bare {@code <Name>} as an HTML tag.
     */
    public static final String COLOR_SHAPES = "`{color:{red,green,blue}}` / `{color:'auto'}` / " //$NON-NLS-1$
        + "`{color:'Style.<Name>'}` (or `Palette.`, `Web.`, `Windows.`)"; //$NON-NLS-1$

    /** The accepted font shapes in one line, for the assignable listing; inline code as {@link #COLOR_SHAPES}. */
    public static final String FONT_SHAPES = "`{font:{faceName?,height?,bold?,italic?,underline?," //$NON-NLS-1$
        + "strikeout?,scale?}}` / `{font:'auto'}` / `{font:{style:'<Name>', <overrides>?}}` (or `system:`)"; //$NON-NLS-1$

    private static final String AUTO = "auto"; //$NON-NLS-1$

    static final String STYLE = "Style"; //$NON-NLS-1$

    static final String PALETTE = "Palette"; //$NON-NLS-1$

    /** Colour sources: the object-form member and the catalogue prefix it stands for. */
    static final Map<String, String> COLOR_SOURCES = Map.of("style", STYLE, "palette", PALETTE, //$NON-NLS-1$ //$NON-NLS-2$
        "web", "Web", "windows", "Windows"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    /** Font sources: the object-form member and the catalogue prefix it stands for. */
    static final Map<String, String> FONT_SOURCES = Map.of("style", STYLE, "system", "System"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    static final String COLOR_FORMS = "Use {color:{red:0-255, green:0-255, blue:0-255}}, " //$NON-NLS-1$
        + "{color:'auto'}, or a named color {color:'<Source>.<Name>'} / {color:{<source>:'<Name>'}} " //$NON-NLS-1$
        + "with source Style (a configuration style item or a platform style color), Palette, Web " //$NON-NLS-1$
        + "or Windows - e.g. {color:'Web.AliceBlue'} or {color:{style:'FormBackColor'}}."; //$NON-NLS-1$

    static final String FONT_FORMS = "Use an absolute font {font:{faceName?, height?, " //$NON-NLS-1$
        + "bold?, italic?, underline?, strikeout?, scale?}}, {font:'auto'}, or a font reference " //$NON-NLS-1$
        + "{font:'<Source>.<Name>'} / {font:{<source>:'<Name>', <overrides>?}} with source Style " //$NON-NLS-1$
        + "(a configuration style item or a platform style font) or System - e.g. " //$NON-NLS-1$
        + "{font:{style:'NormalTextFont', bold:true}} or {font:'System.DefaultGUIFont'}."; //$NON-NLS-1$

    /** A built value, a clear, or an actionable error. */
    public static final class Result
    {
        /** The actionable error, or {@code null} on success. */
        public final String error;

        /** {@code true} when the value is 'auto': the property is to be cleared. */
        public final boolean clear;

        /**
         * The detached Color / Font to set, or {@code null} for a clear or an error. When
         * {@link AppearanceLookup#configurationItem} is set it is a ColorRef / FontRef with NO target yet.
         */
        public final EObject value;

        /** The configuration StyleItem / PaletteColor {@link #value} is to be {@link #bind bound} to. */
        public final MdObject configurationItem;

        /** Platform lookup outcome for a named-value refusal; null for other results. */
        final PlatformCatalogue.Status lookupStatus;

        private Result(String error, boolean clear, EObject value, MdObject configurationItem)
        {
            this(error, clear, value, configurationItem, null);
        }

        Result(String error, boolean clear, EObject value, MdObject configurationItem,
            PlatformCatalogue.Status lookupStatus)
        {
            this.lookupStatus = lookupStatus;
            this.error = error;
            this.clear = clear;
            this.value = value;
            this.configurationItem = configurationItem;
        }

        static Result error(String error)
        {
            return new Result(error, false, null, null);
        }

        static Result cleared()
        {
            return new Result(null, true, null, null);
        }

        static Result ok(EObject value, MdObject configurationItem)
        {
            return new Result(null, false, value, configurationItem);
        }
    }

    private AppearanceValueBuilder()
    {
        // utility class
    }

    /**
     * The platform colour catalogue for a platform version.
     *
     * @param version the platform version, may be {@code null}
     * @return the catalogue, or {@code null} when the platform supplies none
     */
    public static IEObjectProvider colorCatalogue(Version version)
    {
        return PlatformCatalogue.providerFor(McorePackage.Literals.COLOR, version);
    }

    /**
     * The platform font catalogue for a platform version.
     *
     * @param version the platform version, may be {@code null}
     * @return the catalogue, or {@code null} when the platform supplies none
     */
    public static IEObjectProvider fontCatalogue(Version version)
    {
        return PlatformCatalogue.providerFor(McorePackage.Literals.FONT, version);
    }

    // ---- colour ---------------------------------------------------------------------------------

    /**
     * Builds a colour value.
     *
     * @param raw the property value as supplied ({@code {color: ...}})
     * @param configuration the configuration a style/palette name may reference, or {@code null} when
     *     the owner admits platform colors only
     * @param catalogue the platform colour catalogue, may be {@code null}
     * @return the built value, a clear, or an actionable error
     */
    public static Result buildColor(JsonElement raw, Configuration configuration,
        IEObjectProvider catalogue)
    {
        JsonElement color = AppearanceInput.unwrap(raw, COLOR);
        if (color == null)
        {
            return Result.error("A color value must be an object with the single member 'color', got " //$NON-NLS-1$
                + AppearanceInput.describe(raw) + ". " + COLOR_FORMS); //$NON-NLS-1$
        }
        if (AppearanceInput.isString(color))
        {
            String text = color.getAsString().trim();
            if (AUTO.equalsIgnoreCase(text))
            {
                return Result.cleared();
            }
            int dot = text.indexOf('.');
            String source = dot > 0 ? AppearanceInput.sourceOf(COLOR_SOURCES, text.substring(0, dot)) : null;
            if (source == null)
            {
                return Result.error("'" + text + "' is not a color. " + COLOR_FORMS); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return AppearanceLookup.named(Kind.COLOR_KIND, source, text.substring(dot + 1).trim(),
                McoreFactory.eINSTANCE.createColorRef(), configuration, catalogue, COLOR_FORMS);
        }
        if (!color.isJsonObject())
        {
            return Result.error("'color' must be a string or an object, got " + AppearanceInput.describe(color) + ". " //$NON-NLS-1$ //$NON-NLS-2$
                + COLOR_FORMS);
        }
        return AppearanceDefinitions.color(color.getAsJsonObject(), configuration, catalogue);
    }

    // ---- font -----------------------------------------------------------------------------------

    /**
     * Builds a font value.
     *
     * @param raw the property value as supplied ({@code {font: ...}})
     * @param configuration the configuration a style name may reference, or {@code null} when the
     *     owner admits platform fonts only
     * @param catalogue the platform font catalogue, may be {@code null}
     * @return the built value, a clear, or an actionable error
     */
    public static Result buildFont(JsonElement raw, Configuration configuration,
        IEObjectProvider catalogue)
    {
        JsonElement font = AppearanceInput.unwrap(raw, FONT);
        if (font == null)
        {
            return Result.error("A font value must be an object with the single member 'font', got " //$NON-NLS-1$
                + AppearanceInput.describe(raw) + ". " + FONT_FORMS); //$NON-NLS-1$
        }
        if (AppearanceInput.isString(font))
        {
            String text = font.getAsString().trim();
            if (AUTO.equalsIgnoreCase(text))
            {
                return Result.cleared();
            }
            int dot = text.indexOf('.');
            String source = dot > 0 ? AppearanceInput.sourceOf(FONT_SOURCES, text.substring(0, dot)) : null;
            if (source == null)
            {
                return Result.error("'" + text + "' is not a font. " + FONT_FORMS); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return AppearanceLookup.named(Kind.FONT_KIND, source, text.substring(dot + 1).trim(),
                McoreFactory.eINSTANCE.createFontRef(), configuration, catalogue, FONT_FORMS);
        }
        if (!font.isJsonObject())
        {
            return Result.error("'font' must be a string or an object, got " + AppearanceInput.describe(font) + ". " //$NON-NLS-1$ //$NON-NLS-2$
                + FONT_FORMS);
        }
        return AppearanceDefinitions.font(font.getAsJsonObject().deepCopy(), configuration, catalogue);
    }

    // ---- named values ---------------------------------------------------------------------------

    /** The shared named-color lookup; attachment and accepted forms are caller-specific. */
    static Result namedColor(String source, String name, Configuration configuration,
        IEObjectProvider catalogue, String forms)
    {
        return AppearanceLookup.named(Kind.COLOR_KIND, source, name, McoreFactory.eINSTANCE.createColorRef(),
            configuration, catalogue, forms);
    }

    /**
     * Points a built ColorRef / FontRef at the appearance item of {@code itemInTx} - the
     * configuration item re-fetched inside the write transaction.
     *
     * @param value the built ColorRef / FontRef
     * @param itemInTx the StyleItem / PaletteColor re-fetched inside the write transaction
     * @throws IllegalStateException a {@link Refusals#state refusal} when the item no longer holds a
     *     value of the reference's kind
     */
    public static void bind(EObject value, EObject itemInTx)
    {
        StyleAppearanceItem appearance = itemInTx instanceof MdObject
            ? StyleValueBuilder.appearanceOf((MdObject)itemInTx) : null;
        boolean fits = value instanceof ColorRef ? appearance instanceof Color
            : value instanceof FontRef && appearance instanceof Font;
        if (!fits)
        {
            String name = itemInTx instanceof MdObject ? ((MdObject)itemInTx).getName() : null;
            throw Refusals.state("The referenced item '" + name + "' no longer holds a " //$NON-NLS-1$ //$NON-NLS-2$
                + (value instanceof ColorRef ? COLOR : FONT)
                + ". Read its value with get_metadata_details and retry."); //$NON-NLS-1$
        }
        AppearanceLookup.setTarget(value, appearance);
    }

    // ---- rendering ------------------------------------------------------------------------------

    /**
     * Renders a contained colour in the form {@link #buildColor} accepts back: the referenced color's
     * {@code <Source>.<Name>} for a reference, otherwise the shared
     * {@link StyleValueBuilder#renderColor} ({@code RGB(r, g, b)}, {@code Auto}).
     *
     * @param value the feature value
     * @return the rendering, or {@code null} when nothing identifies the value
     */
    public static String renderColor(Object value)
    {
        if (value instanceof ColorRef)
        {
            return AppearanceReferenceNames.referenceName((EObject)value, McorePackage.Literals.COLOR_REF__COLOR);
        }
        return value instanceof Color ? StyleValueBuilder.renderColor((Color)value) : null;
    }

    /**
     * The {@code <Source>.<Name>} a color reference names - {@code Web.Red}, {@code Style.X},
     * {@code Palette.X} - read without resolving it, by the same rule as {@link #renderColor}.
     *
     * @param reference the color reference
     * @return the name, or {@code null} when the reference names no target in that form
     */
    public static String colorReferenceName(ColorRef reference)
    {
        String name = reference == null ? null
            : AppearanceReferenceNames.referenceName(reference, McorePackage.Literals.COLOR_REF__COLOR);
        int dot = name == null ? -1 : name.indexOf('.');
        return dot > 0 && dot < name.length() - 1 && name.indexOf(' ') < 0 ? name : null;
    }

    /**
     * Renders a contained font: an absolute font as its members ({@code face='Arial', height=12,
     * bold}), a font reference as {@code <Source>.<Name>} followed by its SET overrides in
     * parentheses, an automatic font as {@code Auto} with its overrides.
     *
     * @param value the feature value
     * @return the rendering, or {@code null} when nothing identifies the value
     */
    public static String renderFont(Object value)
    {
        if (value instanceof FontDef)
        {
            return AppearanceFontText.renderFontDefinition(value);
        }
        if (!(value instanceof Font))
        {
            return null;
        }
        EObject font = (EObject)value;
        String head = value instanceof FontRef
            ? AppearanceReferenceNames.referenceName(font, McorePackage.Literals.FONT_REF__FONT) : "Auto"; //$NON-NLS-1$
        if (head == null)
        {
            // A reference that names no target is not identified by its overrides.
            return null;
        }
        String overrides = AppearanceFontText.renderSetOverrides(font);
        return overrides.isEmpty() ? head : head + " (" + overrides + ")"; //$NON-NLS-1$ //$NON-NLS-2$
    }
}
