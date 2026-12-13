/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsPlatformParameters.platformVersion;
import static com.ditrix.edt.mcp.server.utils.DcsPlatformParameters.outputParameters;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameter;
import com._1c.g5.v8.dt.dcs.parameters.DcsAvailableParameterCollection;
import com._1c.g5.v8.dt.dcs.path.DcsPathException;
import com._1c.g5.v8.dt.mcore.ColorValue;
import com._1c.g5.v8.dt.mcore.Value;
import com._1c.g5.v8.dt.platform.version.Version;
import com.google.gson.JsonElement;

/** Checks typed parameter values and resolves output parameter catalogues. */
final class DcsParameterChecks
{
    private DcsParameterChecks() {}

    /** A parameter-specific storage constraint, applied before any value is attached to the model. */
    static ValueResult outputParameterValue(JsonElement raw, DcsAvailableParameter declared,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        ValueResult built = DcsSettingsValueWriter.typedParameterValue(raw, declared.defValue(), languages, path);
        if (built.error == null && "ChartType.ScaleColor".equals(declared.key(0)) //$NON-NLS-1$
            && built.value instanceof ColorValue && ((ColorValue)built.value).getValue() == null)
        {
            return ValueResult.failure("Output parameter 'ChartType.ScaleColor' at '" + path //$NON-NLS-1$
                + "' cannot store {color:'auto'}: EDT cannot reload that value. Pass an explicit " //$NON-NLS-1$
                + "RGB color such as {color:{red:0,green:0,blue:0}}, or omit this parameter."); //$NON-NLS-1$
        }
        return built;
    }

    static boolean hasExpectedType(Value expected, Value supplied)
    {
        return expected == null || expected.getClass().isInstance(supplied)
            || expected.eClass().isSuperTypeOf(supplied.eClass());
    }

    static ValueResult typedValueMismatch(Value expected, Value supplied, String path)
    {
        return ValueResult.failure("Parameter at '" + path + "' expects " //$NON-NLS-1$ //$NON-NLS-2$
            + expected.eClass().getName() + ", but got " + supplied.eClass().getName() //$NON-NLS-1$
            + ". Pass the matching typed value."); //$NON-NLS-1$
    }

    static AvailableParametersResult availableOutputParameters(
        OutputParameterCatalogue catalogue, Version version,
        DcsPresentationParser.LanguageContext languages, String path)
    {
        if (catalogue == null) return AvailableParametersResult.success(null);
        Version platform = platformVersion(version);
        String language = languages == null ? "en" : languages.resolvedCode(); //$NON-NLS-1$
        try
        {
            return AvailableParametersResult.success(outputParameters(catalogue, platform, language));
        }
        catch (DcsPathException | RuntimeException e)
        {
            return AvailableParametersResult.failure("Could not load the typed output parameter " //$NON-NLS-1$
                + "model for platform " + platform + " at '" + path + "': " + e.getMessage() //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + ". Verify the project platform version and retry."); //$NON-NLS-1$
        }
    }

    static final class AvailableParametersResult
    {
        final DcsAvailableParameterCollection parameters; final String error;
        private AvailableParametersResult(DcsAvailableParameterCollection parameters, String error)
        { this.parameters = parameters; this.error = error; }
        static AvailableParametersResult success(DcsAvailableParameterCollection parameters)
        { return new AvailableParametersResult(parameters, null); }
        static AvailableParametersResult failure(String error)
        { return new AvailableParametersResult(null, error); }
    }
}
