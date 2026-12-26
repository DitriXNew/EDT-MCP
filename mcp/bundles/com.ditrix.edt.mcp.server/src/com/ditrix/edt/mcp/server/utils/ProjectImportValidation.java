/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.platform.IRuntime;
import com._1c.g5.v8.dt.platform.IRuntimeRegistry;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.BinaryToXmlConverter.DumpKind;
import com.ditrix.edt.mcp.server.utils.BinaryToXmlConverter.SourceKind;

/** Shared argument validation for binary-file and XML project imports. */
public final class ProjectImportValidation
{
    public static final String NATURE_CONFIGURATION = "com._1c.g5.v8.dt.core.V8ConfigurationNature"; //$NON-NLS-1$
    public static final String NATURE_EXTENSION = "com._1c.g5.v8.dt.core.V8ExtensionNature"; //$NON-NLS-1$
    public static final String NATURE_EXTERNAL_OBJECTS = "com._1c.g5.v8.dt.core.V8ExternalObjectsNature"; //$NON-NLS-1$

    private ProjectImportValidation()
    {
    }

    /** @return the trimmed value, or {@code null} for an omitted or blank argument */
    public static String trimToNull(String value)
    {
        if (value == null)
        {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * Applies the base-project rules of a binary file.
     *
     * @param kind what the file holds
     * @param baseProjectName the requested base, or {@code null}
     * @param resolved receives the base project when one is valid
     * @return {@code null} when valid, otherwise an actionable refusal
     */
    public static String validateBaseProject(SourceKind kind, String baseProjectName,
        AtomicReference<IProject> resolved)
    {
        return validateBaseProject(kind == SourceKind.CONFIGURATION, kind == SourceKind.EXTENSION,
            kind.label(), "." + kind.extension() + " file", baseProjectName, resolved); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String validateBaseProject(boolean configuration, boolean extension, String label,
        String source, String baseProjectName, AtomicReference<IProject> resolved)
    {
        if (configuration && baseProjectName != null)
        {
            return "baseProjectName does not apply to a " + source + ": a configuration depends on no " //$NON-NLS-1$ //$NON-NLS-2$
                + "other project. Omit baseProjectName."; //$NON-NLS-1$
        }
        if (extension && baseProjectName == null)
        {
            return "baseProjectName is required for a " + source + ": an extension project is linked to " //$NON-NLS-1$ //$NON-NLS-2$
                + "the configuration project it extends. Use list_projects to find it."; //$NON-NLS-1$
        }
        if (baseProjectName == null)
        {
            return null;
        }
        return validateConfigurationBase(baseProjectName, label, resolved);
    }

    /** Validates an open configuration dependency; returns a refusal or populates {@code resolved}. */
    public static String validateConfigurationBase(String baseProjectName, String label,
        AtomicReference<IProject> resolved)
    {
        ProjectContext base = ProjectContext.of(baseProjectName);
        if (!base.exists())
        {
            return ProjectContext.notFoundMessage(baseProjectName);
        }
        if (!base.isOpen())
        {
            return "Base project '" + baseProjectName + "' is closed. Open it in EDT first."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        Set<String> natures = ProjectContext.naturesOf(base.project());
        if (natures == null || !natures.contains(NATURE_CONFIGURATION))
        {
            return "Base project '" + baseProjectName + "' is not a configuration project. Pass the " //$NON-NLS-1$ //$NON-NLS-2$
                + "configuration project the " + label //$NON-NLS-1$
                + " belongs to, not an extension or external-objects project."; //$NON-NLS-1$
        }
        resolved.set(base.project());
        return null;
    }

    /**
     * Checks the requested nature and base against the same dump kind EDT's CLI detects.
     *
     * @param importPath the source directory
     * @param projectNature an optional nature assertion, never an override
     * @param baseProjectName the requested base, or {@code null}
     * @param resolved receives the validated base project, if any
     * @return {@code null} when valid, otherwise an actionable refusal
     */
    public static String validateXmlDump(Path importPath, String projectNature, String baseProjectName,
        AtomicReference<IProject> resolved)
    {
        return validateXmlDump(importPath, projectNature, baseProjectName, resolved,
            BinaryToXmlConverter.dumpKind(importPath));
    }

    /** Validates an already inspected dump without parsing Configuration.xml again. */
    public static String validateXmlDump(Path importPath, String projectNature, String baseProjectName,
        AtomicReference<IProject> resolved, DumpKind kind)
    {
        if (projectNature != null && !Set.of(NATURE_CONFIGURATION, NATURE_EXTENSION, NATURE_EXTERNAL_OBJECTS)
            .contains(projectNature))
        {
            return "Unknown projectNature '" + projectNature + "'. Use one of: " //$NON-NLS-1$ //$NON-NLS-2$
                + String.join(", ", NATURE_CONFIGURATION, NATURE_EXTENSION, NATURE_EXTERNAL_OBJECTS) //$NON-NLS-1$
                + ". Omit projectNature to auto-detect."; //$NON-NLS-1$
        }
        if (kind == DumpKind.UNREADABLE)
        {
            if (projectNature == null && baseProjectName == null)
            {
                // EDT's quick scan may accept XML that our DOM reader cannot parse.
                return null;
            }
            return "Configuration.xml could not be read, so the dump kind cannot be verified: " //$NON-NLS-1$
                + importPath.resolve("Configuration.xml") //$NON-NLS-1$
                + ". Pass the root dump directory from export_configuration_to_xml, or omit " //$NON-NLS-1$
                + "projectNature and baseProjectName to let EDT detect it."; //$NON-NLS-1$
        }
        String detectedNature;
        String label;
        switch (kind)
        {
            case EXTENSION:
                detectedNature = NATURE_EXTENSION;
                label = "extension"; //$NON-NLS-1$
                break;
            case EXTERNAL:
                detectedNature = NATURE_EXTERNAL_OBJECTS;
                label = "external objects"; //$NON-NLS-1$
                break;
            default:
                detectedNature = NATURE_CONFIGURATION;
                label = "main configuration"; //$NON-NLS-1$
                break;
        }
        if (projectNature != null && !projectNature.equals(detectedNature))
        {
            return "projectNature '" + projectNature + "' does not match the " //$NON-NLS-1$ //$NON-NLS-2$
                + label + " dump in " + importPath + ". Omit projectNature to auto-detect, or pass '" //$NON-NLS-1$ //$NON-NLS-2$
                + detectedNature + "'."; //$NON-NLS-1$
        }
        String missingRoot = missingRootError(importPath, kind);
        if (missingRoot != null)
        {
            return missingRoot;
        }
        String sourceLabel;
        if (kind == DumpKind.CONFIGURATION)
        {
            sourceLabel = "configuration"; //$NON-NLS-1$
        }
        else if (kind == DumpKind.EXTENSION)
        {
            sourceLabel = "configuration extension"; //$NON-NLS-1$
        }
        else
        {
            sourceLabel = label;
        }
        return validateBaseProject(kind == DumpKind.CONFIGURATION, kind == DumpKind.EXTENSION,
            sourceLabel, sourceLabel + " XML dump", baseProjectName, resolved); //$NON-NLS-1$
    }

    /** EDT selects the highest runtime registered for the XML format before checking platform support. */
    public static String derivedRuntimeError(Path path, BinaryToXmlConverter.XmlDump dump,
        Function<String, List<Version>> versions)
    {
        String format = dump.kind() == DumpKind.EXTERNAL ? externalFormat(path) : dump.format();
        if (format == null || format.isBlank())
        {
            return null;
        }
        List<Version> runtimes;
        try
        {
            runtimes = versions.apply(format);
        }
        catch (RuntimeException e)
        {
            return "Cannot resolve the XML runtime in EDT. Retry after startup or pass a supported platformVersion."; //$NON-NLS-1$
        }
        if (runtimes.isEmpty())
        {
            return "EDT has no runtime mapping for the XML format in importPath. " //$NON-NLS-1$
                + "Use a supported export format or pass a supported platformVersion."; //$NON-NLS-1$
        }
        return validateRuntimeVersion(Collections.max(runtimes).toString(), "Runtime derived from importPath", //$NON-NLS-1$
            "Install support for this runtime in EDT or pass a supported platformVersion."); //$NON-NLS-1$
    }

    /** The CLI reads the first direct XML root for external objects. */
    private static String externalFormat(Path path)
    {
        try
        {
            List<Path> roots = BinaryToXmlConverter.externalObjectRoots(path);
            if (roots.isEmpty() || !AllowedRoots.contains(roots.get(0)))
            {
                return null;
            }
            try (var input = Files.newInputStream(roots.get(0)))
            {
                var reader = SecureXml.streamFactory().createXMLStreamReader(input);
                try
                {
                    if (reader.nextTag() == XMLStreamConstants.START_ELEMENT
                        && "MetaDataObject".equals(reader.getLocalName())) //$NON-NLS-1$
                    {
                        return reader.getAttributeValue("", "version"); //$NON-NLS-1$ //$NON-NLS-2$
                    }
                }
                finally
                {
                    reader.close();
                }
            }
        }
        catch (IOException | XMLStreamException | SecurityException e)
        {
            // Leave an unreadable root to EDT's own import check.
        }
        return null;
    }

    /** Recheck this before import because a queued dump can lose its last XML root. */
    public static String missingRootError(Path path, DumpKind kind)
    {
        return kind == DumpKind.EXTERNAL && !hasExternalRoot(path) ? noDumpRootMessage(path) : null;
    }

    /** The folders export_configuration_to_xml writes external-object roots into. */
    private static final List<String> EXTERNAL_ROOT_FOLDERS = List.of("ExternalDataProcessors", "ExternalReports"); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * Whether a directory without Configuration.xml holds an external-object root that EDT imports: a regular
     * {@code *.xml} file directly in it. EDT's XML import takes those files as external objects and does not look
     * into subdirectories. A directory that cannot be listed counts as having one, so EDT still decides.
     */
    static boolean hasExternalRoot(Path importPath)
    {
        try
        {
            return holdsXml(importPath);
        }
        catch (IOException | DirectoryIteratorException | SecurityException e)
        {
            return true;
        }
    }

    private static boolean holdsXml(Path dir) throws IOException
    {
        return Files.isDirectory(dir) && !BinaryToXmlConverter.externalObjectRoots(dir).isEmpty();
    }

    /**
     * The refusal for a directory that holds no root EDT imports. It names the export folders one level down that
     * hold external-object roots, and the subdirectories that hold a Configuration.xml.
     */
    private static String noDumpRootMessage(Path importPath)
    {
        List<String> external = new ArrayList<>();
        for (String folder : EXTERNAL_ROOT_FOLDERS)
        {
            Path child = importPath.resolve(folder);
            try
            {
                if (AllowedRoots.contains(child) && holdsXml(child))
                {
                    external.add('/' + folder);
                }
            }
            catch (IOException | DirectoryIteratorException | SecurityException e)
            {
                // The hint is optional; the refusal stands without it.
            }
        }
        List<String> nested = nestedConfigurations(importPath);
        StringBuilder message = new StringBuilder("importPath holds neither Configuration.xml nor an " //$NON-NLS-1$
            + "external-object XML file directly in it: ").append(importPath).append('.'); //$NON-NLS-1$
        if (!external.isEmpty())
        {
            message.append(" External-object roots are one level down: pass importPath with ") //$NON-NLS-1$
                .append(String.join(" or ", external)) //$NON-NLS-1$
                .append(external.size() > 1 ? ", one folder per import." : "."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        else
        {
            message.append(" Pass the folder that holds Configuration.xml, or the folder whose .xml files are " //$NON-NLS-1$
                + "the external objects."); //$NON-NLS-1$
        }
        if (!nested.isEmpty())
        {
            nested.sort(null);
            message.append(" Subdirectories with a Configuration.xml: ") //$NON-NLS-1$
                .append(String.join(", ", nested.subList(0, Math.min(nested.size(), 5)))).append('.'); //$NON-NLS-1$
        }
        return message.toString();
    }

    /** The names of the subdirectories that hold a Configuration.xml; those found so far when the listing fails. */
    private static List<String> nestedConfigurations(Path importPath)
    {
        List<String> nested = new ArrayList<>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(importPath))
        {
            for (Path entry : entries)
            {
                // A link that leads out of the Allowed roots is not probed, so the hint says nothing about its target.
                Path configuration = entry.resolve("Configuration.xml"); //$NON-NLS-1$
                if (AllowedRoots.contains(configuration) && Files.isRegularFile(configuration))
                {
                    nested.add(entry.getFileName().toString());
                }
            }
        }
        catch (IOException | DirectoryIteratorException | SecurityException e)
        {
            // The hint is optional; the refusal stands without it.
        }
        return nested;
    }

    /**
     * Validates an explicit XML-import runtime without allowing EDT to silently ignore it or
     * install platform support inside the import call. An unavailable registry skips only the
     * support check, never syntax validation.
     *
     * @param platformVersion the trimmed runtime, or {@code null} for auto-detection
     * @return an actionable refusal, or {@code null} when valid
     */
    public static String validateRuntimeVersion(String platformVersion)
    {
        return validateRuntimeVersion(platformVersion, "platformVersion", //$NON-NLS-1$
            "Omit platformVersion to derive it from the dump, or pass a supported version."); //$NON-NLS-1$
    }

    /**
     * The same check for a runtime that does not come from a {@code platformVersion} argument.
     *
     * @param platformVersion the trimmed three-part runtime, or {@code null} to skip the check
     * @param label what the value is called in the refusal
     * @param advice the closing sentence of the refusal for an unsupported runtime
     * @return an actionable refusal, or {@code null} when valid
     */
    public static String validateRuntimeVersion(String platformVersion, String label, String advice)
    {
        if (platformVersion == null)
        {
            return null;
        }
        Version version;
        try
        {
            // Version(String) also accepts incomplete versions; the CLI runtime needs all three parts.
            if (!platformVersion.matches("\\d+\\.\\d+\\.\\d+")) //$NON-NLS-1$
            {
                throw new IllegalArgumentException();
            }
            version = new Version(platformVersion);
        }
        catch (IllegalArgumentException e)
        {
            return "Invalid " + label + " '" + platformVersion //$NON-NLS-1$ //$NON-NLS-2$
                + "'. Use a three-part runtime version such as '8.3.27', without a build number."; //$NON-NLS-1$
        }
        EdtAccess.Applications services = EdtAccess.applications();
        IRuntimeRegistry registry = services == null ? null : services.getRuntimeRegistry();
        if (registry == null || registry.getRuntime(version) != null)
        {
            return null;
        }
        Set<String> supported = new TreeSet<>();
        for (IRuntime runtime : registry.getRuntimes())
        {
            supported.add(runtime.getVersion().toString());
        }
        return label + " '" + platformVersion + "' is not supported by this EDT; supported: " //$NON-NLS-1$ //$NON-NLS-2$
            + (supported.isEmpty() ? "(none)" : String.join(", ", supported)) //$NON-NLS-1$ //$NON-NLS-2$
            + ". " + advice; //$NON-NLS-1$
    }

    /**
     * @param baseProject the configuration project the import depends on
     * @return its runtime version, so the new project matches it; {@code null} lets EDT derive one
     *     from the XML
     */
    public static String runtimeVersionOf(IProject baseProject)
    {
        try
        {
            EdtAccess.Projects services = EdtAccess.projects();
            IV8ProjectManager manager = services == null ? null : services.getV8ProjectManager();
            IV8Project v8Project = manager == null ? null : manager.getProject(baseProject);
            return v8Project == null || v8Project.getVersion() == null ? null
                : v8Project.getVersion().toString();
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }
}
