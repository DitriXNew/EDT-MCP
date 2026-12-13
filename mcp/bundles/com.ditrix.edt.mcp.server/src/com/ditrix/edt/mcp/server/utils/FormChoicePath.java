/** Copyright (c) 2026 DitriX. Licensed under AGPL-3.0-or-later. */
package com.ditrix.edt.mcp.server.utils;

import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;

import com._1c.g5.v8.dt.form.model.AbstractDataPath;
import com._1c.g5.v8.dt.form.model.DataPath;
import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormFactory;
import com._1c.g5.v8.dt.form.model.PropertyInfo;
import com._1c.g5.v8.dt.form.service.datasourceinfo.IDataSourceInfoAssociationService;
import com._1c.g5.v8.dt.metadata.mdclass.ScriptVariant;

/** Platform resolution and diagnostics for input field choice parameter links. */
final class FormChoicePath
{
    private FormChoicePath() { }

    static DataPath dataPath(String text)
    {
        DataPath path = FormFactory.eINSTANCE.createDataPath();
        path.getSegments().addAll(Arrays.asList(text.split("\\.", -1)));
        return path;
    }

    /** The platform resolves both dialects; never interpret a form path as a metadata field FQN. */
    static String resolvePath(Form form, String requested)
    {
        IDataSourceInfoAssociationService service = FormDataServices.dataSourcesSource.get();
        if (service == null)
            throw new IllegalStateException("Cannot resolve choiceParameterLinks dataPath '" + requested
                + "': EDT's data tree service is unavailable. Retry after the form finishes loading.");
        DataPath path = dataPath(requested);
        PropertyInfo info = requested.isBlank() || path.getSegments().stream().anyMatch(String::isBlank)
            ? null : service.findPropertyInfo(form, path);
        if (info == null) throw unresolved(form, requested, service, path);
        return englishPath(info, path, requested);
    }

    private static String englishPath(PropertyInfo info, DataPath path, String requested)
    {
        AbstractDataPath canonical = info.getDataPath(ScriptVariant.ENGLISH);
        if (canonical != null && canonical.getSegments().size() == path.getSegments().size())
            return String.join(".", FormPlatformPath.withRequestedIndices(canonical.getSegments(), path.getSegments()));
        throw new IllegalStateException("EDT cannot provide an English dataPath for '" + requested
            + "'. Retry after the form finishes loading.");
    }

    private static IllegalArgumentException unresolved(Form form, String requested,
        IDataSourceInfoAssociationService service, DataPath path)
    {
        // Offer siblings under the deepest resolved prefix, or form roots for a bad first segment.
        List<PropertyInfo> valid = null;
        for (int count = path.getSegments().size() - 1; count > 0; count--)
        {
            DataPath prefix = dataPath(String.join(".", path.getSegments().subList(0, count)));
            PropertyInfo parent = service.findPropertyInfo(form, prefix);
            if (parent != null) { valid = parent.getPropertyInfos(); break; }
        }
        if (valid == null) valid = form.propertyInfos();
        TreeSet<String> allowed = new TreeSet<>();
        for (PropertyInfo child : valid)
        {
            AbstractDataPath offered = child.getDataPath(ScriptVariant.ENGLISH);
            if (offered != null && !offered.getSegments().isEmpty())
                allowed.add(String.join(".", offered.getSegments()));
        }
        return new IllegalArgumentException("choiceParameterLinks dataPath '" + requested
            + "' does not resolve. Use a valid form data path at this level: " + allowed
            + ". Use programmatic Names, not synonyms; retry after indexing if no paths are listed.");
    }
}
