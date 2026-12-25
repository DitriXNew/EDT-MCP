// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.CONFIG;
import static com.ditrix.edt.mcp.server.semantic.KeywordSearchService.SETTINGS;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import com.ditrix.edt.mcp.server.semantic.api.SemanticHost;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Source;

/**
 * What a {@link KeywordSearchService} indexes and where: a project's index under the service root, the configured
 * documentation and test folders resolved against the workspace projects, and the fingerprints a published generation
 * records for them.
 */
final class IndexConfiguration
{
    private final KeywordSearchService service;
    private final SemanticHost host;
    private final FolderCorpus.Walker folderWalker;
    private final Path root;

    IndexConfiguration(KeywordSearchService service) {
        this.service = service;
        host = service.host;
        folderWalker = service.folderWalker;
        root = service.root;
    }

    boolean configuredFolderFile(String extension, Path file, String project) {
        if (extension == null || file == null) { return false; }
        Source source = switch (extension.toLowerCase(java.util.Locale.ROOT)) {
            case "md", "markdown" -> Source.documentation;
            case "feature" -> Source.tests;
            default -> null;
        };
        if (source == null) { return false; }
        // A wildcard line's base folder is a superset: a false trigger only costs a refresh walk.
        for (var include : FolderRules.parse(configuredFolders(source)).includes) {
            try {
                Path path = Path.of(include.base());
                if (!path.isAbsolute()) { path = host.projectRoot(project).resolve(path); }
                if (file.toAbsolutePath().normalize().startsWith(path.toAbsolutePath().normalize())) { return true; }
            } catch (RuntimeException e) { /* A missing/invalid root is reported by the reconciliation walk. */ }
        }
        return false;
    }

    List<String> configuredFolders() {
        var folders = new ArrayList<String>();
        for (var source : List.of(Source.documentation, Source.tests)) {
            for (var include : FolderRules.parse(configuredFolders(source)).includes) {
                try {
                    var base = java.nio.file.Path.of(include.base());
                    if (base.isAbsolute()) { folders.add(base.normalize().toString()); }
                } catch (java.nio.file.InvalidPathException invalid) { /* Never indexed: nothing to name. */ }
            }
        }
        return folders;
    }

    List<String> configuredFolders(Source source) {
        return source == Source.documentation ? service.effectiveSettings().documentationFolders() : service.effectiveSettings().testFolders();
    }

    String folderConfig(Source source, List<String> projectNames) {
        return folderConfig(source, projectNames, FolderChunker.VERSION);
    }

    String folderConfig(Source source, List<String> projectNames, String version) {
        var resolved = new ArrayList<String>();
        for (var include : FolderRules.parse(configuredFolders(source)).includes) {
            String folder = include.base();
            try {
                Path path = Path.of(folder);
                if (path.isAbsolute()) { resolved.add(path.normalize().toString()); }
                else {
                    for (String project : projectNames) { resolved.add(projectFolder(project, path, folder)); }
                }
            } catch (RuntimeException e) { resolved.add("unavailable:" + folder); }
        }
        return SemanticHash.text(new com.google.gson.Gson().toJson(List.of(version, configuredFolders(source), resolved)));
    }

    /** A relative folder resolved against one project's root, or an unavailable marker for that project. */
    private String projectFolder(String project, Path path, String folder) {
        try {
            Path location = host.projectRoot(project);
            return project + ":" + (location == null ? "unavailable:" + folder
                : location.resolve(path).toAbsolutePath().normalize());
        } catch (RuntimeException e) { return project + ":unavailable:" + folder; }
    }

    String indexingSettings() {
        return service.effectiveSettings().scope().name() + "|" + folderSettings(Source.documentation) + "|" + folderSettings(Source.tests);
    }

    String folderSettings(Source source) {
        return SemanticHash.text(new com.google.gson.Gson().toJson(configuredFolders(source)));
    }

    String expectedFolderConfig(Source source, List<String> projects, Map<String, String> data) {
        if (projects != null) { return folderConfig(source, projects); }
        return folderSettings(source).equals(data.get(source + SETTINGS)) ? data.get(source + CONFIG) : null;
    }

    static long sourceCount(Map<String, String> data, Source source, String suffix) {
        return Long.parseLong(data.getOrDefault(source + ":" + suffix, "0"));
    }

    KeywordIndex index(String project) { return new KeywordIndex(root, project); }

    /** What a folder list selects now, before it is saved; nothing is indexed. */
    FolderCorpus.Scan checkFolders(Source source, List<String> lines) throws java.io.IOException {
        return FolderCorpus.scan(host, host.workspaceProjects(), source, lines, () -> false, folderWalker);
    }
}
