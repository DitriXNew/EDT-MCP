// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static org.junit.Assert.*;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.*;

public class KeywordIndexTest
{
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static MethodDocument doc(String name, ModuleKind kind, boolean deprecated, boolean exported, String text)
    {
        return new MethodDocument("base", "CommonModules/Test/Module.bsl", name, 0, false, "Test." + name,
            IdentifierSplitter.words(name), "Procedure " + name + "() Export", text, "", "",
            kind, exported, deprecated, List.of("Public"), 1, 3, "hash", "English");
    }

    private static SearchRequest request(String query, Set<ModuleKind> kinds, boolean deprecated, int offset)
    {
        return new SearchRequest("base", query, kinds, Visibility.exported, deprecated, Set.of(Source.methods), 1, offset);
    }

    @Test public void checkpointsExactNamesFiltersAndPaging() throws Exception
    {
        var index = new KeywordIndex(temp.getRoot().toPath(), "base");
        try (var build = index.new Build()) {
            build.add(doc("Other", ModuleKind.common, false, true, "find product find product find product"));
            build.add(doc("FindProduct", ModuleKind.manager, true, true, "Find product"));
            build.add(doc("PrivateProduct", ModuleKind.common, false, false, "find product"));
            build.checkpoint(Map.of("generation","test"));
            assertEquals(3, index.manifest().count());
            var result = index.search(request("findproduct", Set.of(), true, 0));
            assertEquals("FindProduct", ((MethodHit)result.hits().get(0)).methodName());
            result = index.search(request("please find Test.FindProduct", Set.of(), true, 0));
            assertEquals(2, result.total());
            assertEquals("FindProduct", ((MethodHit)result.hits().get(0)).methodName());
            assertEquals("Other", ((MethodHit)index.search(request("please find Test.FindProduct", Set.of(), true, 1))
                .hits().get(0)).methodName());
            assertEquals(1, index.search(request("find product", Set.of(ModuleKind.common), true, 0)).total());
            assertEquals(1, index.search(request("find product", Set.of(), false, 0)).total());
            assertEquals(0, index.search(request("find product", Set.of(), true, 99)).hits().size());
            assertEquals(3, index.search(new SearchRequest("base", "product", Set.of(), Visibility.publicApi,
                true, Set.of(Source.methods), 10, 0)).total());
            assertEquals(0, index.search(new SearchRequest("base", "product", Set.of(), Visibility.internalApi,
                true, Set.of(Source.methods), 10, 0)).total());
            assertEquals(3, index.search(new SearchRequest("base", "product", Set.of(), Visibility.all,
                true, Set.of(Source.methods), 10, 0)).total());
            assertEquals(0, index.search(new SearchRequest("base", "product", Set.of(), Visibility.all, true,
                Set.of(Source.tests), 10, 0)).total());
            build.add(doc("Uncommitted", ModuleKind.common, false, true, "product"));
            assertEquals(3, index.manifest().count());
        }
        assertEquals(3, index.manifest().count());
        index.clear();
        assertNull(index.manifest());
    }
}

