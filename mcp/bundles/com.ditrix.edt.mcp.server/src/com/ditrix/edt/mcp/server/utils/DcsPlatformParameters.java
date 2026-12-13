/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import com._1c.g5.v8.dt.dcs.model.core.ParameterValues;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionChartGroupOutputParameterValues;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionChartOutputParameterValues;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionGroupOutputParameterValues;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionOutputParameterValues;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionTableGroupOutputParameterValues;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionTableOutputParameterValues;
import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameter;
import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameterCollection;
import com._1c.g5.v8.dt.dcs.parameters.DcsParameterValuesBase;
import com._1c.g5.v8.dt.dcs.parameters.appearance.DcsAppearanceParameters;
import com._1c.g5.v8.dt.dcs.parameters.appearance.DynamicListAppearanceParameters;
import com._1c.g5.v8.dt.dcs.parameters.appearance.FormAppearanceParameters;
import com._1c.g5.v8.dt.dcs.parameters.output.DcsChartGroupOutputParameters;
import com._1c.g5.v8.dt.dcs.parameters.output.DcsChartOutputParameters;
import com._1c.g5.v8.dt.dcs.parameters.output.DcsGroupOutputParameters;
import com._1c.g5.v8.dt.dcs.parameters.output.DcsOutputParameters;
import com._1c.g5.v8.dt.dcs.parameters.output.DcsTableGroupOutputParameters;
import com._1c.g5.v8.dt.dcs.parameters.output.DcsTableOutputParameters;
import com._1c.g5.v8.dt.dcs.path.DcsPathException;
import com._1c.g5.v8.dt.platform.version.Version;

/** Selects EDT parameter definitions for the requested appearance or output holder. */
public final class DcsPlatformParameters
{
    private DcsPlatformParameters() {}

    static DcsAvailableParameterCollection appearanceParameters(AppearanceCatalogue catalogue,
        Version version, String language) throws DcsPathException
    {
        DcsAppearanceParameters parameters;
        switch (catalogue)
        {
            case FORM:
                parameters = new FormAppearanceParameters(platformVersion(version), language);
                break;
            case DYNAMIC_LIST:
                parameters = new DynamicListAppearanceParameters(platformVersion(version), language);
                break;
            default:
                parameters = new DcsAppearanceParameters(platformVersion(version), language);
                break;
        }
        return parameters.getAvailableParameters().getParameters();
    }

    static OutputParameterCatalogue forHolder(ParameterValues holder)
    {
        if (holder instanceof DataCompositionOutputParameterValues) return OutputParameterCatalogue.SETTINGS;
        if (holder instanceof DataCompositionGroupOutputParameterValues) return OutputParameterCatalogue.GROUP;
        if (holder instanceof DataCompositionTableOutputParameterValues) return OutputParameterCatalogue.TABLE;
        if (holder instanceof DataCompositionTableGroupOutputParameterValues) return OutputParameterCatalogue.TABLE_GROUP;
        if (holder instanceof DataCompositionChartOutputParameterValues) return OutputParameterCatalogue.CHART;
        if (holder instanceof DataCompositionChartGroupOutputParameterValues) return OutputParameterCatalogue.CHART_GROUP;
        return null;
    }

    static DcsParameterValuesBase create(OutputParameterCatalogue catalogue, Version version,
        String language) throws DcsPathException
    {
        switch (catalogue)
        {
            case SETTINGS: return new DcsOutputParameters(version, language);
            case GROUP: return new DcsGroupOutputParameters(version, language);
            case TABLE: return new DcsTableOutputParameters(version, language);
            case TABLE_GROUP: return new DcsTableGroupOutputParameters(version, language);
            case CHART: return new DcsChartOutputParameters(version, language);
            default: return new DcsChartGroupOutputParameters(version, language);
        }
    }

    static Version platformVersion(Version version)
    {
        return version == null ? Version.LATEST : version;
    }

    /**
     * EDT's DCS catalogues publish English at alias 0 and specifically Russian at alias 1. The
     * serialized name follows the configuration language, not a per-call presentation language.
     */
    static String parameterName(DcsAvailableParameter parameter,
        DcsPresentationParser.LanguageContext languages)
    {
        String code = languages == null ? "en" : languages.configurationCode(); //$NON-NLS-1$
        String localized = parameter.key("ru".equalsIgnoreCase(code) ? 1 : 0); //$NON-NLS-1$
        return localized == null || localized.isEmpty() ? parameter.key(0) : localized;
    }

    static DcsAvailableParameterCollection outputParameters(OutputParameterCatalogue catalogue,
        Version version, String language) throws DcsPathException
    {
        return create(catalogue, platformVersion(version), language)
            .getAvailableParameters().getParameters();
    }

    /** Captures the same project version, language and sources as the typed writers. */
    public static DcsWriterCatalogues catalogues(Version version,
        DcsPresentationParser.LanguageContext languages, AppearanceCatalogue appearance)
    {
        return catalogues(version, languages, appearance, null);
    }

    /** {@link #catalogues(Version, DcsPresentationParser.LanguageContext, AppearanceCatalogue)} with the writers' named colors. */
    public static DcsWriterCatalogues catalogues(Version version,
        DcsPresentationParser.LanguageContext languages, AppearanceCatalogue appearance,
        StyleValueBuilder.NamedColorResolver namedColors)
    {
        return new DcsWriterCatalogues(platformVersion(version), appearance,
            languages == null ? "en" : languages.resolvedCode(), languages, namedColors, //$NON-NLS-1$
            (kind, platform, language) -> kind instanceof OutputParameterCatalogue
                ? outputParameters((OutputParameterCatalogue)kind, platform, language)
                : appearanceParameters((AppearanceCatalogue)kind, platform, language));
    }
}
