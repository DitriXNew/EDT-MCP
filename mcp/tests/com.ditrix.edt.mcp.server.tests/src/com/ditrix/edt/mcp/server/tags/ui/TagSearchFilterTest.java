package com.ditrix.edt.mcp.server.tags.ui;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.ILogListener;
import org.eclipse.core.runtime.Platform;
import org.eclipse.emf.ecore.EObject;
import org.junit.Test;

import com.ditrix.edt.mcp.server.navigator.FolderAwareFilter;
import com.ditrix.edt.mcp.server.navigator.NavigatorFolder;

public class TagSearchFilterTest {
    @Test
    public void virtualFoldersUseOnlyTheirProjectsMembersAndTaggedDescendants() throws Exception {
        IProject project = mock(IProject.class);
        IProject other = mock(IProject.class);
        NavigatorFolder folder = mock(NavigatorFolder.class);
        when(folder.getProject()).thenReturn(project);
        when(folder.getChildFqns()).thenReturn(List.of("Catalog.Products"));

        TagSearchFilter filter = new TagSearchFilter();
        assertTrue(filter instanceof FolderAwareFilter);
        // Supply the index directly to avoid scanning the live workspace and reading tag files.
        setField(filter, "dialogMode", true);
        setField(index(filter), "matchingFqnsByProject",
            Map.of(project, Set.of("Catalog.Products.CatalogAttribute.Width")));
        assertTrue(filter.select(null, null, folder));
        when(folder.getProject()).thenReturn(other);
        assertFalse(filter.select(null, null, folder));

        setField(index(filter), "showUntaggedOnly", true);
        assertTrue(filter.select(null, null, folder));
        when(folder.getChildFqns()).thenReturn(List.of());
        assertFalse(filter.select(null, null, folder));
        when(folder.getProject()).thenReturn(project);
        when(folder.getChildFqns()).thenReturn(List.of("Catalog.Products"));
        assertFalse(filter.select(null, null, folder));
        when(folder.getChildFqns()).thenReturn(List.of("Catalog.Products", "Catalog.Product"));
        assertTrue(filter.select(null, null, folder));
    }

    private static TagMatchIndex index(TagSearchFilter filter) throws Exception {
        Field field = TagSearchFilter.class.getDeclaredField("index");
        field.setAccessible(true);
        return (TagMatchIndex) field.get(filter);
    }

    private static void setField(Object filter, String name, Object value) throws Exception {
        Field field = filter.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(filter, value);
    }

    @Test
    public void failedSubsystemAccessorIsLoggedOnce() throws Exception {
        EObject subsystem = mock(EObject.class, withSettings().extraInterfaces(SubsystemAccessor.class));
        when(((SubsystemAccessor) subsystem).getSubsystems()).thenThrow(new IllegalStateException("broken accessor"));
        AtomicInteger logged = new AtomicInteger();
        ILogListener listener = (status, plugin) -> {
            if (status.getMessage().contains(subsystem.getClass().getName() + ".getSubsystems")) {
                logged.incrementAndGet();
            }
        };
        Platform.addLogListener(listener);
        try {
            TagSearchFilter filter = new TagSearchFilter();
            Method method = TagSearchFilter.class.getDeclaredMethod("hasMatchingChildSubsystemInProject",
                EObject.class, org.eclipse.core.resources.IProject.class);
            method.setAccessible(true);
            assertEquals(false, method.invoke(filter, subsystem, null));
            assertEquals(false, method.invoke(filter, subsystem, null));
            assertEquals(1, logged.get());
        } finally {
            Platform.removeLogListener(listener);
        }
    }

    @Test
    public void subsystemAccessorErrorsEscapeTheFilter() throws Exception {
        EObject subsystem = mock(EObject.class, withSettings().extraInterfaces(SubsystemAccessor.class));
        AssertionError failure = new AssertionError("subsystem failure");
        when(((SubsystemAccessor) subsystem).getSubsystems()).thenThrow(failure);
        Method method = TagSearchFilter.class.getDeclaredMethod("hasMatchingChildSubsystemInProject",
            EObject.class, org.eclipse.core.resources.IProject.class);
        method.setAccessible(true);
        InvocationTargetException escaped = assertThrows(InvocationTargetException.class,
            () -> method.invoke(new TagSearchFilter(), subsystem, null));
        assertSame(failure, escaped.getCause());
    }

    @Test
    public void nestedFolderAccessorErrorsEscapeTheFilter() throws Exception {
        ErrorFolder folder = new ErrorFolder();
        NestedTagFolders folders = new NestedTagFolders(new TagMatchIndex());
        assertSame(folder.failure, assertThrows(Error.class, () -> folders.checkNestedObjectFolder(folder)));
    }

    @Test
    public void absentOptionalFolderAccessorStillFallsThrough() throws Exception {
        assertNull(new NestedTagFolders(new TagMatchIndex()).checkNestedObjectFolder(new Object()));
    }

    public interface SubsystemAccessor {
        Object getSubsystems();
    }

    public static class ErrorFolder {
        final AssertionError failure = new AssertionError("folder failure");
        public Object getModel(boolean resolve) {
            throw failure;
        }
    }
}
