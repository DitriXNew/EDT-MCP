/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.util.Map;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Path;
import org.eclipse.emf.ecore.EObject;
import org.junit.Test;

import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupport;
import com._1c.g5.v8.dt.metadata.mdclass.CommonPicture;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;

/** The files that hold a common picture's content are part of the clone inventory. */
public class MetadataClonePicturePlanTest
{
    private static IFile file(IFolder folder, String name, boolean exists)
    {
        IFile file = mock(IFile.class);
        when(file.exists()).thenReturn(exists);
        when(file.getProjectRelativePath()).thenReturn(new Path("src/CommonPictures/Pic/" + name));
        when(folder.getFile(new Path(name))).thenReturn(file);
        return file;
    }

    private static Map<String, EObject> graph(CommonPicture picture)
    {
        return Map.of("", picture);
    }

    @Test
    public void sourceInventoryHoldsOnlyExistingContentFiles()
    {
        CommonPicture picture = MdClassFactory.eINSTANCE.createCommonPicture();
        picture.setName("Pic");
        IFolder folder = mock(IFolder.class);
        IFile root = mock(IFile.class);
        when(root.getParent()).thenReturn(folder);
        when(root.getProjectRelativePath()).thenReturn(new Path("src/CommonPictures/Pic/Pic.mdo"));
        for (String name : MetadataClonePlan.pictureContentFiles())
        {
            file(folder, name, false);
        }
        IFile zip = file(folder, "Picture.zip", true);
        IProjectFileSystemSupport fs = mock(IProjectFileSystemSupport.class);
        when(fs.getFile(picture)).thenReturn(root);

        Map<String, IFile> owned = MetadataClonePlan.ownedResources(graph(picture), fs);

        assertSame(root, owned.get("@model"));
        assertSame(zip, owned.get(MetadataClonePlan.PICTURE_CONTENT_KEY + "Picture.zip"));
        assertEquals(2, owned.size());
    }

    @Test
    public void singleImagePictureIsInventoried()
    {
        CommonPicture picture = MdClassFactory.eINSTANCE.createCommonPicture();
        picture.setName("Pic");
        IFolder folder = mock(IFolder.class);
        IFile root = mock(IFile.class);
        when(root.getParent()).thenReturn(folder);
        for (String name : MetadataClonePlan.pictureContentFiles())
        {
            file(folder, name, false);
        }
        IFile png = file(folder, "Picture.png", true);
        IProjectFileSystemSupport fs = mock(IProjectFileSystemSupport.class);
        when(fs.getFile(picture)).thenReturn(root);

        Map<String, IFile> owned = MetadataClonePlan.ownedResources(graph(picture), fs);

        assertSame(png, owned.get(MetadataClonePlan.PICTURE_CONTENT_KEY + "Picture.png"));
        assertFalse(owned.containsKey(MetadataClonePlan.PICTURE_CONTENT_KEY + "Picture.zip"));
    }

    @Test
    public void destinationPlansEveryCandidateContentPath()
    {
        CommonPicture picture = MdClassFactory.eINSTANCE.createCommonPicture();
        picture.setName("Copy");
        IFolder folder = mock(IFolder.class);
        IFile root = mock(IFile.class);
        when(root.getParent()).thenReturn(folder);
        for (String name : MetadataClonePlan.pictureContentFiles())
        {
            file(folder, name, false);
        }
        IProjectFileSystemSupport fs = mock(IProjectFileSystemSupport.class);
        when(fs.getFile(picture)).thenReturn(root);

        Map<String, IFile> planned = MetadataClonePlan.destinationResources(graph(picture), fs);

        assertEquals("every extension of EDT's PictureManager", 7, MetadataClonePlan.pictureContentFiles().size());
        for (String name : MetadataClonePlan.pictureContentFiles())
        {
            assertTrue(name, planned.containsKey(MetadataClonePlan.PICTURE_CONTENT_KEY + name));
        }
        for (String extension : new String[] {"gif", "bmp", "png", "jpg", "jpeg", "zip", "svg"})
        {
            assertTrue(extension, MetadataClonePlan.pictureContentFiles().contains("Picture." + extension));
        }
    }

    @Test
    public void aJpegSourceIsInventoriedLikeAPng()
    {
        CommonPicture picture = MdClassFactory.eINSTANCE.createCommonPicture();
        picture.setName("Copy");
        IFolder folder = mock(IFolder.class);
        IFile root = mock(IFile.class);
        when(root.getParent()).thenReturn(folder);
        for (String name : MetadataClonePlan.pictureContentFiles())
        {
            file(folder, name, "Picture.jpg".equals(name));
        }
        IProjectFileSystemSupport fs = mock(IProjectFileSystemSupport.class);
        when(fs.getFile(picture)).thenReturn(root);

        Map<String, IFile> owned = MetadataClonePlan.ownedResources(graph(picture), fs);

        assertTrue(owned.containsKey(MetadataClonePlan.PICTURE_CONTENT_KEY + "Picture.jpg"));
        assertFalse(owned.containsKey(MetadataClonePlan.PICTURE_CONTENT_KEY + "Picture.png"));
    }

    @Test
    public void otherKindsHaveNoPictureContent()
    {
        com._1c.g5.v8.dt.metadata.mdclass.Catalog catalog = MdClassFactory.eINSTANCE.createCatalog();
        IFile root = mock(IFile.class);
        IProjectFileSystemSupport fs = mock(IProjectFileSystemSupport.class);
        when(fs.getFile(catalog)).thenReturn(root);

        Map<String, IFile> owned = MetadataClonePlan.ownedResources(Map.of("", catalog), fs);

        assertTrue(owned.keySet().stream().noneMatch(key -> key.startsWith(MetadataClonePlan.PICTURE_CONTENT_KEY)));
    }
}
