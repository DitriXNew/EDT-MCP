/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.navigator;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Tests for the PURE, string/FQN-only helpers of {@link NavigatorObjects}.
 * <p>
 * Only the methods that take Strings/primitives and return deterministically WITHOUT touching an
 * {@code EObject}, {@code IProject}, an EDT model object or any platform service are covered here:
 * {@link NavigatorObjects#buildNewFqn(String, String)}, {@link NavigatorObjects#isFqnOfType(String, String)},
 * {@link NavigatorObjects#getTypeFromFqn(String)} and {@link NavigatorObjects#getTopNameFromFqn(String)}.
 * <p>
 * The EObject / IProject / service-based methods (extractFqn, getObjectName, getParentForFqn,
 * extractProject, extractProjectFromElement, unwrapToEObject, extractMdObject) need a live EDT
 * workspace / EMF model / OSGi platform and are exercised by the e2e suite, not here.
 */
public class NavigatorObjectsTest
{
    // ==================== buildNewFqn ====================

    @Test
    public void testBuildNewFqnReplacesLastNameInTwoSegmentFqn()
    {
        assertEquals("Document.NewName", //$NON-NLS-1$
            NavigatorFqn.buildNewFqn("Document.OldName", "NewName")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testBuildNewFqnReplacesLastNameInNestedFqn()
    {
        // Only the trailing name component is replaced; the type prefix is preserved.
        assertEquals("Catalog.Products.Attribute.NewName", //$NON-NLS-1$
            NavigatorFqn.buildNewFqn("Catalog.Products.Attribute.OldName", "NewName")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testBuildNewFqnWithNoDotReturnsNewNameOnly()
    {
        // No dot in the input -> there is no type prefix to keep, so just the new name is returned.
        assertEquals("NewName", NavigatorFqn.buildNewFqn("OldName", "NewName")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testBuildNewFqnWithLeadingDotReturnsNewNameOnly()
    {
        // lastDot is at index 0 (not > 0), so the prefix branch is not taken.
        assertEquals("NewName", NavigatorFqn.buildNewFqn(".OldName", "NewName")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testBuildNewFqnWithTrailingDotKeepsPrefix()
    {
        // The last dot is the trailing one; everything up to and including it is kept.
        assertEquals("Document.NewName", //$NON-NLS-1$
            NavigatorFqn.buildNewFqn("Document.", "NewName")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testBuildNewFqnWithEmptyNewName()
    {
        assertEquals("Document.", NavigatorFqn.buildNewFqn("Document.OldName", "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testBuildNewFqnWithNullOldFqnReturnsNull()
    {
        assertNull(NavigatorFqn.buildNewFqn(null, "NewName")); //$NON-NLS-1$
    }

    @Test
    public void testBuildNewFqnWithNullNewNameReturnsNull()
    {
        assertNull(NavigatorFqn.buildNewFqn("Document.OldName", null)); //$NON-NLS-1$
    }

    @Test
    public void testBuildNewFqnWithBothNullReturnsNull()
    {
        assertNull(NavigatorFqn.buildNewFqn(null, null));
    }

    // ==================== isFqnOfType ====================

    @Test
    public void testIsFqnOfTypeMatching()
    {
        assertTrue(NavigatorFqn.isFqnOfType("Document.SalesOrder", "Document")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testIsFqnOfTypeMatchingNestedFqn()
    {
        assertTrue(NavigatorFqn.isFqnOfType("Catalog.Products.Attribute.Name", "Catalog")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testIsFqnOfTypeNotMatchingDifferentType()
    {
        assertFalse(NavigatorFqn.isFqnOfType("Document.SalesOrder", "Catalog")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testIsFqnOfTypeRequiresTrailingDot()
    {
        // "Document" alone (no dot) must NOT match the type "Document": a separator is required.
        assertFalse(NavigatorFqn.isFqnOfType("Document", "Document")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testIsFqnOfTypePrefixWithoutDotIsNotAMatch()
    {
        // "DocumentSalesOrder" starts with "Document" but not "Document.", so it must not match.
        assertFalse(NavigatorFqn.isFqnOfType("DocumentSalesOrder", "Document")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testIsFqnOfTypeIsCaseSensitive()
    {
        // No normalization is performed; the comparison is a literal startsWith.
        assertFalse(NavigatorFqn.isFqnOfType("document.SalesOrder", "Document")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testIsFqnOfTypeWithNullFqnReturnsFalse()
    {
        assertFalse(NavigatorFqn.isFqnOfType(null, "Document")); //$NON-NLS-1$
    }

    @Test
    public void testIsFqnOfTypeWithNullTypeReturnsFalse()
    {
        assertFalse(NavigatorFqn.isFqnOfType("Document.SalesOrder", null)); //$NON-NLS-1$
    }

    @Test
    public void testIsFqnOfTypeWithBothNullReturnsFalse()
    {
        assertFalse(NavigatorFqn.isFqnOfType(null, null));
    }

    // ==================== getTypeFromFqn ====================

    @Test
    public void testGetTypeFromFqnTwoSegments()
    {
        assertEquals("Document", NavigatorFqn.getTypeFromFqn("Document.SalesOrder")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testGetTypeFromFqnNestedReturnsTopType()
    {
        // Only the segment before the FIRST dot is returned.
        assertEquals("Document", //$NON-NLS-1$
            NavigatorFqn.getTypeFromFqn("Document.SalesOrder.Attribute.Name")); //$NON-NLS-1$
    }

    @Test
    public void testGetTypeFromFqnNoDotReturnsNull()
    {
        assertNull(NavigatorFqn.getTypeFromFqn("Document")); //$NON-NLS-1$
    }

    @Test
    public void testGetTypeFromFqnLeadingDotReturnsNull()
    {
        // The first dot is at index 0 (not > 0), so no type is extracted.
        assertNull(NavigatorFqn.getTypeFromFqn(".SalesOrder")); //$NON-NLS-1$
    }

    @Test
    public void testGetTypeFromFqnNullReturnsNull()
    {
        assertNull(NavigatorFqn.getTypeFromFqn(null));
    }

    @Test
    public void testGetTypeFromFqnEmptyReturnsNull()
    {
        assertNull(NavigatorFqn.getTypeFromFqn("")); //$NON-NLS-1$
    }

    // ==================== getTopNameFromFqn ====================

    @Test
    public void testGetTopNameFromFqnTwoSegments()
    {
        assertEquals("SalesOrder", NavigatorFqn.getTopNameFromFqn("Document.SalesOrder")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testGetTopNameFromFqnNestedReturnsSecondSegment()
    {
        // The second segment (the top object's name) is returned, ignoring deeper parts.
        assertEquals("SalesOrder", //$NON-NLS-1$
            NavigatorFqn.getTopNameFromFqn("Document.SalesOrder.Attribute.Name")); //$NON-NLS-1$
    }

    @Test
    public void testGetTopNameFromFqnSingleSegmentReturnsNull()
    {
        // Only one segment -> there is no top object name.
        assertNull(NavigatorFqn.getTopNameFromFqn("Document")); //$NON-NLS-1$
    }

    @Test
    public void testGetTopNameFromFqnNullReturnsNull()
    {
        assertNull(NavigatorFqn.getTopNameFromFqn(null));
    }

    @Test
    public void testGetTopNameFromFqnEmptyReturnsNull()
    {
        assertNull(NavigatorFqn.getTopNameFromFqn("")); //$NON-NLS-1$
    }

    @Test
    public void testGetTopNameFromFqnTrailingDotYieldsTopName()
    {
        // String.split drops trailing empty strings, but the second segment is still present here.
        assertEquals("SalesOrder", NavigatorFqn.getTopNameFromFqn("Document.SalesOrder.")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void optionalAccessorsCanBeAbsent()
    {
        assertNull(NavigatorObjects.unwrapToEObject(new Object()));
        assertNull(NavigatorObjects.extractProjectFromElement(new Object()));
    }

    @Test
    public void invocationFailureIsLoggedOnceAndFallbackStillWorks()
    {
        java.util.concurrent.atomic.AtomicInteger logged = new java.util.concurrent.atomic.AtomicInteger();
        org.eclipse.core.runtime.ILogListener listener = (status, plugin) -> {
            if (status.getMessage().contains(FailingWrapper.class.getName() + ".getTarget")) {
                logged.incrementAndGet();
            }
        };
        org.eclipse.core.runtime.Platform.addLogListener(listener);
        try {
            FailingWrapper wrapper = new FailingWrapper();
            org.junit.Assert.assertSame(wrapper.data, NavigatorObjects.unwrapToEObject(wrapper));
            org.junit.Assert.assertSame(wrapper.data, NavigatorObjects.unwrapToEObject(wrapper));
            assertEquals(1, logged.get());
        } finally {
            org.eclipse.core.runtime.Platform.removeLogListener(listener);
        }
    }

    @Test
    public void reflectedErrorsEscapeUnwrappingAndProjectLookup()
    {
        ErrorWrapper wrapper = new ErrorWrapper();
        org.junit.Assert.assertSame(wrapper.failure, org.junit.Assert.assertThrows(AssertionError.class,
            () -> NavigatorObjects.unwrapToEObject(wrapper)));
        ProjectErrorWrapper projectWrapper = new ProjectErrorWrapper();
        org.junit.Assert.assertSame(projectWrapper.failure, org.junit.Assert.assertThrows(AssertionError.class,
            () -> NavigatorObjects.extractProjectFromElement(projectWrapper)));
    }

    public static class FailingWrapper
    {
        final org.eclipse.emf.ecore.EObject data = org.mockito.Mockito.mock(org.eclipse.emf.ecore.EObject.class);
        public Object getTarget() { throw new IllegalStateException("broken accessor"); }
        public Object getData() { return data; }
    }

    public static class ErrorWrapper
    {
        final AssertionError failure = new AssertionError("target failure");
        public Object getTarget() { throw failure; }
    }

    public static class ProjectErrorWrapper
    {
        final AssertionError failure = new AssertionError("project failure");
        public Object getProject() { throw failure; }
    }
}
