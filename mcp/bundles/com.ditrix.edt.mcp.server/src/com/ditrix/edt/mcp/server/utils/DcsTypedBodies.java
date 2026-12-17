/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.withNamedColors;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.common.util.Enumerator;

import com._1c.g5.v8.dt.dcs.model.core.LocalString;
import com._1c.g5.v8.dt.mcore.AutoColor;
import com._1c.g5.v8.dt.mcore.Color;
import com._1c.g5.v8.dt.mcore.ColorDef;
import com._1c.g5.v8.dt.mcore.ColorRef;
import com._1c.g5.v8.dt.mcore.ColorValue;
import com._1c.g5.v8.dt.mcore.EnumValue;
import com._1c.g5.v8.dt.mcore.FontDef;
import com._1c.g5.v8.dt.mcore.FontValue;
import com._1c.g5.v8.dt.mcore.Value;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/** Represents stored typed values as inputs accepted by the parameter writer. */
final class DcsTypedBodies
{
    private DcsTypedBodies() {}

    /** {color:{<source member>:<Name>}} for a {@code <Source>.<Name>} reference, or null. */
    private static JsonObject colorReferenceBody(String name)
    {
        int dot = name == null ? -1 : name.indexOf('.');
        String member = dot <= 0 ? null : StyleValueBuilder.namedColorMember(name.substring(0, dot));
        if (member == null) return null;
        JsonObject named = new JsonObject();
        named.addProperty(member, name.substring(dot + 1));
        JsonObject body = new JsonObject();
        body.add(AppearanceValueBuilder.COLOR, named);
        return body;
    }

    /** Style values the shared typed projection omits: an exactly reproducible font or a named color. */
    static JsonElement styleBody(Value value)
    {
        if (value instanceof FontValue && ((FontValue)value).getValue() instanceof FontDef
            && StyleValueBuilder.fontRefusal(((FontValue)value).getValue()) == null)
        {
            JsonObject body = new JsonObject();
            body.add("font", StyleValueBuilder.fontBody((FontDef)((FontValue)value).getValue())); //$NON-NLS-1$
            return body;
        }
        if (value instanceof ColorValue && ((ColorValue)value).getValue() instanceof ColorRef)
            return colorReferenceBody(AppearanceValueBuilder.colorReferenceName((ColorRef)((ColorValue)value).getValue()));
        return null;
    }

    /**
     * A stored color reference is restated by its name: the reference to {@code Web.Red} is written
     * by {@code {color:{web:'Red'}}}, to a configuration or platform style color by
     * {@code {color:{style:'<Name>'}}}, to a palette color by {@code {color:{palette:'<Name>'}}}. The
     * body runs through the writer with the mutation's named-color resolver, and the rebuilt
     * reference must name the same target. Names are compared, not objects: EDT's Template.dcs
     * writer stores a color reference as its name, and the same platform color reaches the model as
     * a catalogue proxy, a proxy with a bare-name URI or a resolved object depending on how it was
     * loaded - one stored value under three object identities.
     */
    static String colorReferenceRefusal(ColorRef stored,
        StyleValueBuilder.NamedColorResolver namedColors,
        java.util.function.Function<JsonElement, ValueResult> writer)
    {
        String name = AppearanceValueBuilder.colorReferenceName(stored);
        if (name == null)
        {
            return "the color reference names no target; the color writer restates a reference only " //$NON-NLS-1$
                + "by its <Source>.<Name>"; //$NON-NLS-1$
        }
        JsonObject body = colorReferenceBody(name);
        if (body == null)
        {
            return "the color reference names '" + name + "', and no color body names a " //$NON-NLS-1$ //$NON-NLS-2$
                + name.substring(0, Math.max(0, name.indexOf('.'))) + " color"; //$NON-NLS-1$
        }
        ValueResult rebuilt = withNamedColors(namedColors, () -> writer.apply(body));
        if (rebuilt.error != null) return "the writer refuses its body: " + rebuilt.error; //$NON-NLS-1$
        Color color = rebuilt.value instanceof ColorValue ? ((ColorValue)rebuilt.value).getValue() : null;
        String restated = color instanceof ColorRef
            ? AppearanceValueBuilder.colorReferenceName((ColorRef)color) : null;
        if (name.equals(restated))
        {
            return null;
        }
        return "the writer would rebuild it as " //$NON-NLS-1$
            + (restated == null ? "another color" : restated) + ", not " + name; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The body forms typedParameterValue reads, projected from a stored value: a localized text as
     * its {languageCode:text} object (and, with one language, also as a plain string), an enum as its
     * literal, an automatic or RGB color as its color object, and anything else as its untyped
     * ValueSpec. An empty localized text projects to {}, and a color value with no color - EDT's
     * automatic color - to {color:'auto'}. Members are carried as they are, null included, so the
     * writer judges them.
     */
    static List<JsonElement> typedBodies(Value stored)
    {
        List<JsonElement> bodies = new ArrayList<>();
        if (stored instanceof LocalString)
        {
            JsonObject localized = new JsonObject();
            for (Map.Entry<String, String> entry : ((LocalString)stored).getContent())
            {
                localized.add(entry.getKey(), DcsSettingsProjection.nullableText(entry.getValue()));
            }
            bodies.add(localized);
            if (((LocalString)stored).getContent().size() == 1)
            {
                bodies.add(DcsSettingsProjection.nullableText(((LocalString)stored).getContent().get(0).getValue()));
            }
            return bodies;
        }
        if (stored instanceof EnumValue)
        {
            Enumerator literal = ((EnumValue)stored).getValue();
            bodies.add(literal == null ? JsonNull.INSTANCE : new JsonPrimitive(literal.getLiteral()));
            return bodies;
        }
        if (stored instanceof ColorValue)
        {
            addColorBody(bodies, ((ColorValue)stored).getValue());
            return bodies;
        }
        JsonElement untyped = DcsSettingsProjection.untypedProjection(stored).body();
        if (untyped != null) bodies.add(untyped);
        return bodies;
    }

    private static void addColorBody(List<JsonElement> bodies, Color color)
    {
        JsonObject style = new JsonObject();
        if (color == null || color instanceof AutoColor)
        {
            // The writer rebuilds 'auto' as a color value with no color, so a stored AutoColor
            // (which EDT saves as black) differs and refuses.
            style.addProperty(AppearanceValueBuilder.COLOR, "auto"); //$NON-NLS-1$
            bodies.add(style);
        }
        else if (color instanceof ColorDef)
        {
            JsonObject rgb = new JsonObject();
            rgb.addProperty("red", ((ColorDef)color).getRed()); //$NON-NLS-1$
            rgb.addProperty("green", ((ColorDef)color).getGreen()); //$NON-NLS-1$
            rgb.addProperty("blue", ((ColorDef)color).getBlue()); //$NON-NLS-1$
            style.add(AppearanceValueBuilder.COLOR, rgb);
            bodies.add(style);
        }
    }
}
