/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import com._1c.g5.v8.dt.core.platform.ProjectManifest;

/**
 * What a folder holding an EDT project says about itself, read from disk before the project is
 * registered in the workspace: the name and natures in {@code .project} and the declared base in
 * {@code DT-INF/PROJECT.PMF}.
 */
public final class ExistingProjectFolder
{
    /** The 1C project kinds EDT recognises by nature. */
    public enum Kind
    {
        /** A main configuration. */
        CONFIGURATION("configuration", ProjectImportValidation.NATURE_CONFIGURATION), //$NON-NLS-1$
        /** A configuration extension. */
        EXTENSION("extension", ProjectImportValidation.NATURE_EXTENSION), //$NON-NLS-1$
        /** External data processors and reports. */
        EXTERNAL_OBJECTS("external objects", ProjectImportValidation.NATURE_EXTERNAL_OBJECTS); //$NON-NLS-1$

        private final String label;
        private final String nature;

        Kind(String label, String nature)
        {
            this.label = label;
            this.nature = nature;
        }

        /** @return the human label, also the {@code kind} value of the tool answer */
        public String label()
        {
            return label;
        }
    }

    /** The result of {@link #inspect}: the folder, or the reason it cannot be imported. */
    public static final class Inspection
    {
        private final ExistingProjectFolder folder;
        private final String error;

        Inspection(ExistingProjectFolder folder, String error)
        {
            this.folder = folder;
            this.error = error;
        }

        /** @return the folder description, or {@code null} when {@link #error()} is set */
        public ExistingProjectFolder folder()
        {
            return folder;
        }

        /** @return an actionable refusal, or {@code null} when the folder is importable */
        public String error()
        {
            return error;
        }
    }

    private final Path path;
    private final String name;
    private final Kind kind;
    private final Set<String> natures;
    private final String baseProject;
    private final String runtimeVersion;

    private ExistingProjectFolder(Path path, String name, Kind kind, Set<String> natures, String baseProject,
        String runtimeVersion)
    {
        this.runtimeVersion = runtimeVersion;
        this.natures = natures;
        this.path = path;
        this.name = name;
        this.kind = kind;
        this.baseProject = baseProject;
    }

    /** @return the normalized absolute folder */
    public Path path()
    {
        return path;
    }

    /** @return the project name declared in {@code .project} */
    public String name()
    {
        return name;
    }

    /** @return the 1C project kind */
    public Kind kind()
    {
        return kind;
    }

    /** @return the {@code Runtime-Version} of PROJECT.PMF, as written there (never {@code null}) */
    public String runtimeVersion()
    {
        return runtimeVersion;
    }

    /** @return the {@code Base-Project} of PROJECT.PMF, or {@code null} when none is declared */
    public String baseProject()
    {
        return baseProject;
    }

    /**
     * @param other another inspection of a folder
     * @return whether it has the same path and the same inspected inputs: name, the complete nature
     *         set (so an added or removed ancillary nature counts), kind, base project, runtime
     */
    public boolean sameInputs(ExistingProjectFolder other)
    {
        return other != null && path.equals(other.path) && name.equals(other.name) && kind == other.kind
            && natures.equals(other.natures)
            && java.util.Objects.equals(baseProject, other.baseProject)
            && java.util.Objects.equals(runtimeVersion, other.runtimeVersion);
    }

    /**
     * Checks a folder without touching the workspace: it exists, is a directory, holds a readable
     * {@code .project} with a name and a 1C nature, and a complete {@code DT-INF/PROJECT.PMF}.
     *
     * @param folder the normalized absolute folder
     * @return the folder description, or an actionable refusal
     */
    public static Inspection inspect(Path folder)
    {
        if (!Files.exists(folder))
        {
            return refuse("path does not exist: " + folder); //$NON-NLS-1$
        }
        if (!Files.isDirectory(folder))
        {
            return refuse("path is not a directory: " + folder //$NON-NLS-1$
                + ". Pass the project folder that contains .project."); //$NON-NLS-1$
        }
        Path descriptor = folder.resolve(".project"); //$NON-NLS-1$
        if (!Files.isRegularFile(descriptor))
        {
            return refuse("No .project in " + folder + ": it is not an EDT project folder. Pass the folder " //$NON-NLS-1$ //$NON-NLS-2$
                + "that directly contains .project, DT-INF and src (not its parent)."); //$NON-NLS-1$
        }
        Path manifest = folder.resolve(ProjectManifest.DT_PROJECT_MANIFEST);
        if (!Files.isRegularFile(manifest))
        {
            return refuse("No " + ProjectManifest.DT_PROJECT_MANIFEST + " in " + folder //$NON-NLS-1$ //$NON-NLS-2$
                + ": it is not an EDT project (an Eclipse project of another kind cannot be imported here)."); //$NON-NLS-1$
        }
        String name;
        Set<String> natures = new LinkedHashSet<>();
        try
        {
            Document document = SecureXml.documentBuilderFactory().newDocumentBuilder().parse(descriptor.toFile());
            Element root = document.getDocumentElement();
            name = textOf(child(root, "name")); //$NON-NLS-1$
            Element natureList = child(root, "natures"); //$NON-NLS-1$
            if (natureList != null)
            {
                NodeList items = natureList.getElementsByTagName("nature"); //$NON-NLS-1$
                for (int i = 0; i < items.getLength(); i++)
                {
                    natures.add(textOf(items.item(i)));
                }
            }
        }
        catch (Exception e) // NOSONAR any parse failure is the same refusal
        {
            return refuse(".project in " + folder + " cannot be read as XML: " + e.getMessage() //$NON-NLS-1$ //$NON-NLS-2$
                + ". Fix or restore it, then retry."); //$NON-NLS-1$
        }
        if (name.isEmpty())
        {
            return refuse(".project in " + folder + " has no <name>. Fix it, then retry."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        Kind kind = kindOf(natures);
        if (kind == null)
        {
            return refuse("Folder " + folder + " is not an EDT 1C project: .project declares none of the " //$NON-NLS-1$ //$NON-NLS-2$
                + "configuration, extension or external-objects natures (found: " //$NON-NLS-1$
                + (natures.isEmpty() ? "none" : String.join(", ", natures)) + ")."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        Map<String, String> headers = ExtensionOriginUtils.readManifestHeaders(manifest);
        if (ExtensionOriginUtils.classifyManifest(headers) == ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE)
        {
            return refuse(ProjectManifest.DT_PROJECT_MANIFEST + " in " + folder //$NON-NLS-1$
                + " is unreadable or incomplete (Manifest-Version and Runtime-Version are required). " //$NON-NLS-1$
                + "Fix or restore it, then retry."); //$NON-NLS-1$
        }
        return new Inspection(new ExistingProjectFolder(folder, name, kind, Set.copyOf(natures),
            ExtensionOriginUtils.declaredBaseProjectName(headers),
            headers.get(ProjectManifest.RUNTIME_VERSION).trim()), null);
    }

    private static Inspection refuse(String message)
    {
        return new Inspection(null, message);
    }

    private static Kind kindOf(Set<String> natures)
    {
        for (Kind kind : Kind.values())
        {
            if (natures.contains(kind.nature))
            {
                return kind;
            }
        }
        return null;
    }

    private static Element child(Element parent, String tag)
    {
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling())
        {
            if (node instanceof Element && tag.equals(((Element)node).getTagName()))
            {
                return (Element)node;
            }
        }
        return null;
    }

    private static String textOf(Node node)
    {
        return node == null || node.getTextContent() == null ? "" : node.getTextContent().trim(); //$NON-NLS-1$
    }
}
