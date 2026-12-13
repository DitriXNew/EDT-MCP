package com.ditrix.edt.mcp.server.tags.ui;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com.ditrix.edt.mcp.server.tags.TagService;
import com.ditrix.edt.mcp.server.tags.model.Tag;

public class TagMenuSelectionTest {
    @Test
    public void sharedTagUsesFirstColorAndLowestShortcutAndCountsOnlyEligibleObjects() {
        TagService service = mock(TagService.class);
        IProject first = mock(IProject.class);
        IProject second = mock(IProject.class);
        IProject unrelated = mock(IProject.class);
        Tag shared = new Tag("Shared", "#123456");
        Tag other = new Tag("Other");
        when(service.getTags(first)).thenReturn(List.of(other, shared));
        when(service.getTags(second)).thenReturn(List.of(new Tag("Shared", "#abcdef")));
        when(service.getTags(unrelated)).thenReturn(List.of());
        when(service.getObjectTags(first, "Catalog.A")).thenReturn(Set.of(shared));
        when(service.getObjectTags(first, "Catalog.B")).thenReturn(Set.of());
        when(service.getObjectTags(second, "Catalog.C")).thenReturn(Set.of(shared));
        Map<IProject, List<String>> selection = new LinkedHashMap<>();
        selection.put(first, List.of("Catalog.A", "Catalog.B"));
        selection.put(second, List.of("Catalog.C"));
        selection.put(unrelated, List.of("Catalog.D"));

        TagMenuSelection.TagState state = TagMenuSelection.buildTagStates(service, selection).get("Shared");
        assertEquals(shared.getColor(), state.color);
        assertEquals(1, state.hotkeyIndex);
        assertEquals(3, state.totalCount);
        assertEquals(2, state.assignedCount);
    }
}
