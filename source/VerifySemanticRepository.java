// SPDX-License-Identifier: AGPL-3.0-or-later
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipFile;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;

/** Validate the actual Tycho p2 metadata, after the repository has been assembled. */
class VerifySemanticRepository {
    private static final String CORE = "com.ditrix.edt.mcp.server.feature.feature.group";
    private static final String SEARCH = "com.ditrix.edt.mcp.server.semantic";
    private static final String FEATURE = SEARCH + ".feature.feature.group";

    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !java.util.Set.of("core", "full").contains(args[1])) {
            throw new IllegalArgumentException("Usage: VerifySemanticRepository.java repository-directory core|full");
        }
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        Map<String, Element> units = new HashMap<>();
        try (var zip = new ZipFile(Path.of(args[0], "content.jar").toFile());
            var input = zip.getInputStream(zip.getEntry("content.xml"))) {
            var doc = factory.newDocumentBuilder().parse(input);
            var references = doc.getElementsByTagName("repository");
            for (int i = 0; i < references.getLength(); i++) {
                var ref = (Element) references.item(i);
                for (String attribute : java.util.List.of("uri", "url")) {
                    String location = ref.getAttribute(attribute).replaceAll("/+$", "");
                    require(!java.util.Set.of("native", "./native", "https://ditrixnew.github.io/EDT-MCP/native").contains(location),
                        "Retired native p2 repository reference");
                }
            }
            require(!Files.exists(Path.of(args[0], "native")), "Native payload in repository");
            var elements = doc.getElementsByTagName("unit");
            for (int i = 0; i < elements.getLength(); i++) {
                var unit = (Element) elements.item(i);
                units.put(unit.getAttribute("id"), unit);
            }
        }
        require(units.containsKey(CORE), "Core feature missing");
        require(units.containsKey(SEARCH + ".api"), "Semantic API missing");
        require(units.keySet().stream().noneMatch(s -> s.startsWith(SEARCH + ".native")),
            "Native semantic feature in ordinary repository");
        if ("core".equals(args[1])) {
            require(units.keySet().stream().noneMatch(s -> s.startsWith("org.apache.lucene")), "Lucene IU in core-only repository");
            require(units.keySet().stream().noneMatch(s -> s.equals(SEARCH) || s.startsWith(SEARCH + ".feature")),
                "Optional semantic search in core-only repository");
        } else {
            require(units.containsKey(SEARCH) && units.containsKey(FEATURE), "Optional semantic feature missing");
            String version = units.get(CORE).getAttribute("version");
            require(hasRequirement(units.get(FEATURE), CORE, "[" + version + "," + version + "]"),
                "Optional feature does not require the exact built core feature");
            require(hasRequirement(units.get(SEARCH), "org.apache.lucene.core", "[10.3.0,10.4.0)"),
                "Semantic search does not require Lucene 10.3");
            require(units.entrySet().stream().anyMatch(e -> isCategory(e.getKey(), "edt-mcp") &&
                hasRequirement(e.getValue(), FEATURE, null)), "Optional semantic feature is not in the server category");
        }
        System.out.println("Validated " + args[1] + " p2 repository: " + units.size() + " IUs");
    }
    /** p2 prefixes a category id with the build qualifier; a release version has none, so the id is bare. */
    private static boolean isCategory(String id, String name) {
        return id.equals(name) || id.endsWith("." + name);
    }
    private static boolean hasRequirement(Element unit, String name, String range) {
        var children = unit.getElementsByTagName("required");
        for (int i = 0; i < children.getLength(); i++) {
            var requirement = (Element) children.item(i);
            if (name.equals(requirement.getAttribute("name")) &&
                (range == null || range.equals(requirement.getAttribute("range")))) { return true; }
        }
        return false;
    }
    private static void require(boolean condition, String reason) {
        if (!condition) { throw new IllegalStateException(reason); }
    }
}
