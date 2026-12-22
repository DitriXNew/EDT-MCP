// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.form;
import static org.junit.Assert.*;
import org.junit.Test;
import com.ditrix.edt.mcp.server.utils.NativeRenderModeProbe.NativeRenderMode;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EcoreFactory;
import com._1c.g5.v8.dt.mcore.McoreFactory;

public class FormLayoutSnapshotServiceTest
{
    public static class BrokenMember
    {
        public Object getBounds() { throw new IllegalStateException("native failure"); }
        public Object getModel(Object value) { throw new IllegalStateException("native failure"); }
    }
    @Test public void inaccessibleMembersRemainUnknownAndWarnOncePerMember() throws Exception
    {
        var service = new FormLayoutSnapshotService();
        var noArg = FormLayoutSnapshotService.class.getDeclaredMethod("invokeNoArg", Object.class, String.class);
        var oneArg = FormLayoutSnapshotService.class.getDeclaredMethod("invokeOneArg", Object.class, String.class, Object.class);
        noArg.setAccessible(true); oneArg.setAccessible(true);
        java.util.List<org.eclipse.core.runtime.IStatus> logs = new java.util.ArrayList<>();
        org.eclipse.core.runtime.ILogListener listener = (status, plugin) -> {
            if (status.getMessage().startsWith("Cannot read form layout member")) logs.add(status);
        };
        org.eclipse.core.runtime.Platform.addLogListener(listener);
        try
        {
            for (int i = 0; i < 2; i++)
            {
                assertNull(noArg.invoke(service, new BrokenMember(), "getBounds"));
                assertNull(oneArg.invoke(service, new BrokenMember(), "getModel", new Object()));
            }
            assertEquals(2, logs.size());
            assertTrue(logs.stream().allMatch(log -> log.getSeverity() == org.eclipse.core.runtime.IStatus.WARNING
                && log.getMessage().contains("unknown")));
        }
        finally { org.eclipse.core.runtime.Platform.removeLogListener(listener); }
    }

    /** As BM fails any read of an object whose transaction was rolled back, or the same failure from elsewhere. */
    public static class RolledBackItem
    {
        private final String frame;
        public RolledBackItem(String frame) { this.frame = frame; }
        public String getName() { throw failure(); }
        public String getModel(Object value) { throw failure(); }
        private IllegalStateException failure()
        {
            IllegalStateException e = new IllegalStateException(
                "The object may not be accessed as it was connected to a rolled back transaction");
            e.setStackTrace(new StackTraceElement[] { new StackTraceElement(frame, "createGarbageObjectAccessException",
                null, 173) });
            return e;
        }
    }
    @Test public void aRolledBackBmObjectIsUnreadableWithoutAWarning() throws Exception
    {
        var service = new FormLayoutSnapshotService();
        var optionalNoArg = FormLayoutSnapshotService.class.getDeclaredMethod("invokeNoArg", Object.class, String.class,
            boolean.class);
        var oneArg = FormLayoutSnapshotService.class.getDeclaredMethod("invokeOneArg", Object.class, String.class, Object.class);
        optionalNoArg.setAccessible(true); oneArg.setAccessible(true);
        var failures = FormLayoutSnapshotService.class.getDeclaredField("reflectiveFailures");
        failures.setAccessible(true);
        java.util.List<org.eclipse.core.runtime.IStatus> logs = new java.util.ArrayList<>();
        org.eclipse.core.runtime.ILogListener listener = (status, plugin) -> {
            if (status.getMessage().startsWith("Cannot read form layout member")) logs.add(status);
        };
        org.eclipse.core.runtime.Platform.addLogListener(listener);
        try
        {
            var rolledBack = new RolledBackItem("com._1c.g5.v8.bm.core.internal.transaction.GarbageObjectDelegate");
            assertNull(optionalNoArg.invoke(service, rolledBack, "getName", true));
            assertNull(oneArg.invoke(service, rolledBack, "getModel", new Object()));
            assertTrue(((java.util.Set<?>)failures.get(service)).isEmpty());
            assertEquals(0, logs.size());
            assertNull(optionalNoArg.invoke(service, new RolledBackItem("com.example.Other"), "getName", true));
            assertEquals(1, ((java.util.Set<?>)failures.get(service)).size());
            assertEquals(1, logs.size());
        }
        finally { org.eclipse.core.runtime.Platform.removeLogListener(listener); }
    }

    public static class TypedMember
    {
        public String getOriginalFormEntity(Integer element) { return "entity " + element; }
    }
    public static class LayoutSession
    {
        public EObject getOriginalFormEntity(EObject element) { return element; }
    }

    @Test public void undefinedIsAbsentBeforeFormEntityLookupButRealMismatchesStillWarn() throws Exception
    {
        var service = new FormLayoutSnapshotService();
        var lookup = FormLayoutSnapshotService.class.getDeclaredMethod("getOriginalFormEntity", Object.class, EObject.class);
        lookup.setAccessible(true);
        var failures = FormLayoutSnapshotService.class.getDeclaredField("reflectiveFailures");
        failures.setAccessible(true);
        var undefined = McoreFactory.eINSTANCE.createUndefinedValue();
        var element = EcoreFactory.eINSTANCE.createEClass();
        var session = new LayoutSession();

        // A broad overload would echo the sentinel. A narrow one would record a failed lookup.
        assertNull(lookup.invoke(service, session, undefined));
        assertNull(lookup.invoke(service, new TypedMember(), undefined));
        assertTrue(((java.util.Set<?>)failures.get(service)).isEmpty());
        assertSame(element, lookup.invoke(service, session, element));
        assertNull(lookup.invoke(service, new TypedMember(), element));
        assertEquals(java.util.Set.of(TypedMember.class.getName() + ".getOriginalFormEntity"), failures.get(service));
    }

    @Test public void layoutHelpersHaveNoFormEntityButLayoutElementsAreLookedUp() throws Exception
    {
        var service = new FormLayoutSnapshotService();
        var lookup = FormLayoutSnapshotService.class.getDeclaredMethod("getOriginalFormEntity", Object.class, EObject.class);
        lookup.setAccessible(true);
        var layout = EcoreFactory.eINSTANCE.createEPackage();
        var base = EcoreFactory.eINSTANCE.createEClass();
        base.setName("HippoLayElementBase");
        var element = EcoreFactory.eINSTANCE.createEClass();
        element.setName("HippoLayGroup");
        element.getESuperTypes().add(base);
        var helper = EcoreFactory.eINSTANCE.createEClass();
        helper.setName("VirtualGridElementDescription");
        layout.getEClassifiers().addAll(java.util.List.of(base, element, helper));
        var session = new LayoutSession();

        assertNull(lookup.invoke(service, session, layout.getEFactoryInstance().create(helper)));
        var group = layout.getEFactoryInstance().create(element);
        assertSame(group, lookup.invoke(service, session, group));
    }

    @Test public void oneArgumentMemberIsFoundByItsDeclaredParameterType() throws Exception
    {
        var service = new FormLayoutSnapshotService();
        var oneArg = FormLayoutSnapshotService.class.getDeclaredMethod("invokeOneArg", Object.class, String.class, Object.class);
        oneArg.setAccessible(true);
        var failures = FormLayoutSnapshotService.class.getDeclaredField("reflectiveFailures");
        failures.setAccessible(true);
        assertEquals("entity 7", oneArg.invoke(service, new TypedMember(), "getOriginalFormEntity", 7));
        assertTrue(((java.util.Set<?>)failures.get(service)).isEmpty());
        assertNull(oneArg.invoke(service, new TypedMember(), "getOriginalFormEntity", "not an Integer"));
        assertEquals(1, ((java.util.Set<?>)failures.get(service)).size());
    }

    public static class Overloads
    {
        public String get(Number value) { return "number"; }
        public String get(Comparable<?> value) { return "comparable"; }
        public String get(Integer value) { return "integer"; }
        public String pick(Comparable<?> value) { return "comparable"; }
        public String pick(java.io.Serializable value) { return "serializable"; }
    }
    public interface Projection
    {
        default String getModel(Object value) { return "object"; }
    }
    public static class NarrowProjection implements Projection
    {
        public String getModel(Integer value) { return "integer"; }
    }
    @Test public void objectOverloadWinsThenTheMostSpecificAndAmbiguityStaysUnknown() throws Exception
    {
        var service = new FormLayoutSnapshotService();
        var oneArg = FormLayoutSnapshotService.class.getDeclaredMethod("invokeOneArg", Object.class, String.class, Object.class);
        oneArg.setAccessible(true);
        var failures = FormLayoutSnapshotService.class.getDeclaredField("reflectiveFailures");
        failures.setAccessible(true);
        assertEquals("object", oneArg.invoke(service, new NarrowProjection(), "getModel", 7));
        assertEquals("integer", oneArg.invoke(service, new Overloads(), "get", 7));
        assertTrue(((java.util.Set<?>)failures.get(service)).isEmpty());
        assertNull(oneArg.invoke(service, new Overloads(), "pick", "both"));
        assertEquals(1, ((java.util.Set<?>)failures.get(service)).size());
    }

    @Test public void absentOptionalMembersStayAbsentAndRequiredMembersWarn() throws Exception
    {
        var service = new FormLayoutSnapshotService();
        var describe = FormLayoutSnapshotService.class.getDeclaredMethod("describeInspectableValue", Object.class);
        describe.setAccessible(true);
        assertNotNull(describe.invoke(service, new Object()));
        var failures = FormLayoutSnapshotService.class.getDeclaredField("reflectiveFailures");
        failures.setAccessible(true);
        assertTrue(((java.util.Set<?>)failures.get(service)).isEmpty());
        var required = FormLayoutSnapshotService.class.getDeclaredMethod("invokeNoArg", Object.class, String.class);
        required.setAccessible(true);
        assertNull(required.invoke(service, new Object(), "getBounds"));
        assertEquals(1, ((java.util.Set<?>)failures.get(service)).size());
    }

    public static class RectangleModel
    {
        public int getLeft() { return 3; }
        public int getTop() { return 5; }
        public int getWidth() { return 7; }
        public int getHeight() { return 11; }
    }

    public record Mapping(Object source, Object target)
    {
        public Object getModel(Object element) { return element == source ? target : null; }
    }

    public static class JavaView
    {
        final Object presentation = new Object();
        final Mapping modelProjection;
        final Mapping layoutProjection = new Mapping(presentation, new RectangleModel());
        final Mapping viewProjection = new Mapping(presentation, null);

        JavaView(Object element)
        {
            modelProjection = new Mapping(element, presentation);
        }
    }

    public static class Editor
    {
        Object view;
        public boolean isNativeWindow() { return !(view instanceof JavaView); }
    }

    @Test
    public void projectionsFollowTheCurrentViewAndProduceNamedBounds() throws Exception
    {
        var editor = new Editor();
        var service = new FormLayoutSnapshotService();
        var element = EcoreFactory.eINSTANCE.createEClass();
        element.setName("ExtraPageLabel");
        editor.view = new JavaView(new Object());
        var old = FormLayoutSnapshotService.projections(editor, true, NativeRenderMode.OFF);
        var view = new JavaView(element);
        editor.view = view;
        assertEquals(NativeRenderMode.OFF, FormLayoutSnapshotService.renderMode(editor, true));
        var current = FormLayoutSnapshotService.projections(editor, true, NativeRenderMode.OFF);
        assertNotSame(old.model(), current.model());
        assertSame(view.viewProjection, current.view());
        assertEquals(current, FormLayoutSnapshotService.projections(view, false, NativeRenderMode.OFF));
        var items = service.collectElements(element, null, current, false, java.util.List.of());
        assertEquals(1, items.size());
        assertEquals("ExtraPageLabel", items.get(0).get("name"));
        assertEquals(java.util.Map.of("left", 3, "top", 5, "width", 7, "height", 11, "right", 10, "bottom", 16),
            items.get(0).get("bounds"));
        editor.view = new Object();
        assertEquals(NativeRenderMode.ON, FormLayoutSnapshotService.renderMode(editor, true));
        var nativeView = FormLayoutSnapshotService.projections(editor, true, NativeRenderMode.ON);
        assertEquals(new FormLayoutSnapshotService.Projections(null, null, null), nativeView);
    }
}
