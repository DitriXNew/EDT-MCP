package com.ditrix.edt.mcp.server.utils.yaml;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.io.StringReader;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IPath;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.yaml.snakeyaml.error.YAMLException;

import com.ditrix.edt.mcp.server.groups.internal.GroupServiceImpl;
import com.ditrix.edt.mcp.server.groups.model.Group;
import com.ditrix.edt.mcp.server.groups.model.GroupStorage;
import com.ditrix.edt.mcp.server.groups.repository.YamlGroupRepository;
import com.ditrix.edt.mcp.server.tags.TagConstants;
import com.ditrix.edt.mcp.server.tags.TagService;
import com.ditrix.edt.mcp.server.tags.TagYamlStore;
import com.ditrix.edt.mcp.server.tags.model.Tag;
import com.ditrix.edt.mcp.server.tags.model.TagStorage;

/** Exercises the production YAML configuration and project-store synchronization. */
public class ProjectYamlStoreTest {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private final TagYamlStore tags = new TagYamlStore();
    private final YamlGroupRepository groups = new YamlGroupRepository();
    private IProject project;
    private Path directory;

    @Before
    public void setUp() throws Exception {
        directory = temporary.newFolder("project").toPath();
        Files.createDirectories(directory.resolve(".settings"));
        project = mock(IProject.class);
        when(project.getName()).thenReturn("association-test");
        IFolder folder = mock(IFolder.class);
        when(folder.exists()).thenReturn(true);
        when(project.getFolder(any(IPath.class))).thenReturn(folder);
        Map<IPath, IFile> files = new ConcurrentHashMap<>();
        when(project.getFile(any(IPath.class))).thenAnswer(invocation -> {
            IPath relative = invocation.getArgument(0);
            return files.computeIfAbsent(relative, key -> file(directory.resolve(key.toPortableString())));
        });
    }

    @After
    public void tearDown() {
        TagService.dispose();
    }

    private IFile file(Path path) {
        try {
            IFile file = mock(IFile.class);
            when(file.exists()).thenAnswer(invocation -> Files.exists(path));
            when(file.getLocation()).thenReturn(org.eclipse.core.runtime.Path.fromOSString(path.toString()));
            when(file.getFullPath()).thenReturn(org.eclipse.core.runtime.Path.fromOSString(path.toString()));
            when(file.getContents()).thenAnswer(invocation -> Files.newInputStream(path));
            when(file.getContents(anyBoolean())).thenAnswer(invocation -> Files.newInputStream(path));
            doAnswer(invocation -> { Files.deleteIfExists(path); return null; }).when(file).delete(true, null);
            return file;
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    @Test
    public void foreignGlobalTagsAreRejectedBeforeConstruction() {
        ForeignBean.constructions.set(0);
        for (String collection : new String[]{"tags", "groups"}) {
            AbstractProjectYamlStore<?> store = collection.equals("tags") ? tags : groups;
            for (String type : new String[]{"java.net.URL", ForeignBean.class.getName()}) {
                YAMLException failure = assertThrows(YAMLException.class, () -> store.readYaml(
                    new StringReader(collection + ": [!!" + type + " {}]")));
                assertTrue(failure.getMessage(), failure.getMessage().contains("Global tag is not allowed"));
            }
        }
        assertEquals(0, ForeignBean.constructions.get());
    }

    @Test
    public void diskLoadRefusesForeignGlobalTags() throws Exception {
        Files.writeString(directory.resolve(".settings/metadata-tags.yaml"),
            "tags: [!!java.net.URL [https://example.invalid]]", StandardCharsets.UTF_8);
        Files.writeString(directory.resolve(".settings/groups.yaml"),
            "groups: [!!java.net.URL [https://example.invalid]]", StandardCharsets.UTF_8);
        assertTrue(tags.load(project).getTags().isEmpty());
        assertTrue(groups.load(project).getGroups().isEmpty());
    }

    @Test
    public void tagFormatAndRoundTripStayIdentical() {
        TagStorage storage = new TagStorage();
        storage.addTag(new Tag("Review", "#112233", "Needs review"));
        storage.assignTag("Catalog.Items", "Review");
        String yaml = tags.dump(storage);
        assertEquals("assignments:\n  Catalog.Items:\n  - Review\ntags:\n- color: '#112233'\n"
            + "  description: Needs review\n  name: Review\n", yaml);
        TagStorage restored = tags.readYaml(new StringReader(yaml));
        assertEquals(storage.getAssignments(), restored.getAssignments());
        assertEquals("#112233", restored.getTags().get(0).getColor());
        assertEquals(yaml, tags.dump(restored));
    }

    @Test
    public void groupFormatSortingAndRoundTripStayIdentical() {
        GroupStorage storage = new GroupStorage();
        Group group = new Group("Review", "Catalogs");
        group.addChild("Catalog.Z");
        group.addChild("Catalog.A");
        storage.addGroup(group);
        String yaml = groups.dump(storage);
        assertEquals("groups:\n- children:\n  - Catalog.A\n  - Catalog.Z\n  description: null\n"
            + "  name: Review\n  order: 0\n  path: Catalogs\n", yaml);
        assertEquals(yaml, groups.dump(groups.readYaml(new StringReader(yaml))));
        assertEquals("Formatting must not mutate live children", "Catalog.Z", group.getChildren().get(0));
    }

    @Test
    public void tagSnapshotsAndMutationResultsCannotChangeTheCache() {
        Tag created = tags.update(project, storage -> {
            Tag tag = new Tag("Review");
            storage.addTag(tag);
            storage.assignTag("Catalog.Items", "Review");
            return tag;
        }, result -> result != null);
        created.setName("Changed");
        TagStorage snapshot = tags.snapshot(project);
        snapshot.getTags().get(0).setColor("#000000");
        snapshot.getTags().clear();
        snapshot.getAssignments().get("Catalog.Items").clear();
        TagStorage actual = tags.snapshot(project);
        assertNotNull(actual.getTagByName("Review"));
        assertEquals("#808080", actual.getTags().get(0).getColor());
        assertEquals(java.util.Set.of("Review"), actual.getTagNames("Catalog.Items"));
    }

    @Test
    public void loadedAssignmentOrderSurvivesSnapshotsAndSaves() throws Exception {
        String yaml = "assignments:\n  Catalog.Z:\n  - Review\n  Catalog.A:\n  - Review\n"
            + "tags:\n- color: '#112233'\n  description: Needs review\n  name: Review\n";
        Path file = directory.resolve(".settings/metadata-tags.yaml");
        Files.writeString(file, yaml);
        TagStorage snapshot = tags.snapshot(project);
        assertEquals(yaml, tags.dump(snapshot));
        assertTrue(tags.save(project, snapshot));
        assertEquals(yaml, Files.readString(file));
    }

    @Test
    public void groupServiceReturnsDetachedBeansAndStorage() {
        GroupServiceImpl service = new GroupServiceImpl();
        Group created = service.createGroup(project, "Review", "Catalogs", "Original");
        created.setName("Changed");
        assertTrue(service.addObjectToGroup(project, "Catalog.Items", "Catalogs/Review"));
        GroupStorage snapshot = service.getGroupStorage(project);
        snapshot.getGroups().get(0).setDescription("Changed");
        snapshot.getGroups().clear();
        assertEquals("Original", service.getAllGroups(project).get(0).getDescription());
        assertNotNull(service.findGroupForObject(project, "Catalog.Items"));
        assertTrue(service.renameObject(project, "Catalog.Items", "Catalog.Products"));
        service.refresh(project);
        assertNotNull(service.findGroupForObject(project, "Catalog.Products"));
    }

    @Test
    public void renamingTagPreservesAssignmentsInMemoryAndAfterReload() {
        TagService service = TagService.getInstance();
        service.createTag(project, "Review", "#112233", "description");
        service.createTag(project, "Other", null, null);
        assertTrue(service.assignTag(project, "Catalog.Items", "Review"));
        assertTrue(service.assignTag(project, "Catalog.Second", "Review"));
        assertTrue(service.assignTag(project, "Catalog.Items", "Other"));

        assertTrue(service.updateTag(project, "Review", "Approved", null, null));
        TagStorage memory = service.getTagStorage(project);
        service.refresh(project);
        TagStorage persisted = service.getTagStorage(project);

        for (TagStorage snapshot : java.util.List.of(memory, persisted)) {
            assertEquals(java.util.Set.of("Catalog.Items", "Catalog.Second"),
                snapshot.getObjectsByTag("Approved"));
            assertTrue(snapshot.getObjectsByTag("Review").isEmpty());
            assertNull(snapshot.getTagByName("Review"));
            assertNotNull(snapshot.getTagByName("Approved"));
            assertEquals(java.util.Set.of("Approved", "Other"), snapshot.getTagNames("Catalog.Items"));
        }
    }

    @Test
    public void invalidGroupMovePreservesMemoryAndDisk() throws Exception {
        GroupServiceImpl service = new GroupServiceImpl();
        service.createGroup(project, "Initial", "Catalogs", "description");
        assertTrue(service.addObjectToGroup(project, "Catalog.Items", "Catalogs/Initial"));
        Path file = directory.resolve(".settings/groups.yaml");
        byte[] before = Files.readAllBytes(file);

        assertFalse(service.addObjectToGroup(project, "Catalog.Items", "Catalogs/Missing"));
        assertEquals("Catalogs/Initial", service.findGroupForObject(project, "Catalog.Items").getFullPath());
        assertArrayEquals(before, Files.readAllBytes(file));
        service.refresh(project);
        assertEquals("Catalogs/Initial", service.findGroupForObject(project, "Catalog.Items").getFullPath());
        assertArrayEquals(before, Files.readAllBytes(file));
    }

    @Test
    public void tagServiceReadersCanIterateDuringWrites() throws Exception {
        TagService service = TagService.getInstance();
        concurrent(() -> {
            for (int i = 0; i < 80; i++) {
                String name = "Tag" + i;
                Tag created = service.createTag(project, name, "#112233", "description");
                assertNotNull(created);
                created.setName("Detached");
                assertTrue(service.assignTag(project, "Catalog.Items" + i, name));
            }
        }, () -> {
            for (int i = 0; i < 160; i++) {
                TagStorage snapshot = service.getTagStorage(project);
                snapshot.getTags().forEach(tag -> assertFalse(tag.getName().isEmpty()));
                snapshot.getAssignments().entrySet().forEach(entry -> entry.getValue().forEach(value ->
                    assertNotNull(snapshot.getTagByName(value))));
            }
        });
        assertEquals(80, service.getTags(project).size());
        service.refresh(project);
        assertEquals(80, service.getTags(project).size());
        assertEquals(80, service.getTagStorage(project).getAssignments().size());
    }

    @Test
    public void groupServiceReadersCanIterateDuringWrites() throws Exception {
        GroupServiceImpl service = new GroupServiceImpl();
        concurrent(() -> {
            for (int i = 0; i < 80; i++) {
                assertNotNull(service.createGroup(project, "Group" + i, "Catalogs", "description"));
                assertTrue(service.addObjectToGroup(project, "Catalog.Items" + i, "Catalogs/Group" + i));
            }
        }, () -> {
            for (int i = 0; i < 160; i++) {
                GroupStorage snapshot = service.getGroupStorage(project);
                snapshot.getGroups().forEach(group -> group.getChildren().forEach(child -> assertNotNull(child)));
            }
        });
        assertEquals(80, service.getAllGroups(project).size());
        service.refresh(project);
        assertEquals(80, service.getAllGroups(project).size());
    }

    @Test
    public void concurrentWritersDoNotLoseUpdates() throws Exception {
        concurrent(() -> addTags("A"), () -> addTags("B"));
        assertEquals(80, tags.snapshot(project).getTags().size());
        tags.invalidate(project);
        assertEquals(80, tags.snapshot(project).getTags().size());
    }

    private void addTags(String prefix) {
        for (int i = 0; i < 40; i++) {
            String name = prefix + i;
            assertTrue(tags.update(project, storage -> storage.addTag(new Tag(name)), Boolean.TRUE::equals));
        }
    }

    @Test
    public void deniedFileLockDoesNotTruncateEitherStore() throws Exception {
        TagStorage tagStorage = new TagStorage();
        tagStorage.addTag(new Tag("Review"));
        GroupStorage groupStorage = new GroupStorage();
        groupStorage.addGroup(new Group("Review", "Catalogs"));
        for (String name : new String[]{TagConstants.TAGS_FILE, "groups.yaml"}) {
            Path path = directory.resolve(".settings").resolve(name);
            Files.writeString(path, "original");
            try (FileChannel channel = FileChannel.open(path, StandardOpenOption.WRITE);
                 FileLock lock = channel.lock()) {
                assertTrue(lock.isValid());
                assertFalse(name.equals(TagConstants.TAGS_FILE)
                    ? tags.save(project, tagStorage) : groups.save(project, groupStorage));
            }
            assertEquals("original", Files.readString(path));
        }
    }

    @Test
    public void tagIteratorsRemainValidAfterAnotherThreadMutatesStorage() throws Exception {
        TagService service = TagService.getInstance();
        service.createTag(project, "Initial", null, null);
        service.assignTag(project, "Catalog.Initial", "Initial");
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch written = new CountDownLatch(1);
        concurrent(() -> {
            await(reading);
            try {
                service.createTag(project, "Added", null, null);
                service.assignTag(project, "Catalog.Added", "Added");
            } finally {
                written.countDown();
            }
        }, () -> {
            TagStorage snapshot = service.getTagStorage(project);
            var tagIterator = snapshot.getTags().iterator();
            var assignmentIterator = snapshot.getAssignments().entrySet().iterator();
            reading.countDown();
            await(written);
            assertEquals("Initial", tagIterator.next().getName());
            assertFalse(tagIterator.hasNext());
            assertEquals("Catalog.Initial", assignmentIterator.next().getKey());
            assertFalse(assignmentIterator.hasNext());
        });
        assertEquals(2, service.getTags(project).size());
    }

    @Test
    public void groupIteratorsRemainValidAfterAnotherThreadMutatesStorage() throws Exception {
        GroupServiceImpl service = new GroupServiceImpl();
        service.createGroup(project, "Initial", "Catalogs", null);
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch written = new CountDownLatch(1);
        concurrent(() -> {
            await(reading);
            try {
                service.createGroup(project, "Added", "Catalogs", null);
            } finally {
                written.countDown();
            }
        }, () -> {
            var iterator = service.getGroupStorage(project).getGroups().iterator();
            reading.countDown();
            await(written);
            assertEquals("Initial", iterator.next().getName());
            assertFalse(iterator.hasNext());
        });
        assertEquals(2, service.getAllGroups(project).size());
    }

    @Test
    public void groupEmptyFilePolicyIsPreserved() {
        assertTrue(groups.save(project, new GroupStorage()));
        assertFalse(groups.exists(project));
        assertTrue(tags.save(project, new TagStorage()));
        assertTrue(tags.exists(project));
    }

    /** Codex P2 on #965: a write the file lock refused is neither published nor reported as done. */
    @Test
    public void refusedSaveIsNotPublishedAndReportsFailure() throws Exception {
        TagService service = TagService.getInstance();
        assertNotNull(service.createTag(project, "Existing", null, null));
        Path path = directory.resolve(".settings").resolve(TagConstants.TAGS_FILE);
        byte[] before = Files.readAllBytes(path);
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.WRITE);
             FileLock lock = channel.lock()) {
            assertTrue(lock.isValid());
            assertNull(service.createTag(project, "Refused", null, null));
            assertFalse(service.assignTag(project, "Catalog.Items", "Existing"));
            assertFalse(tags.update(project, storage -> storage.addTag(new Tag("Direct")), Boolean.TRUE::equals));
        }
        assertArrayEquals(before, Files.readAllBytes(path));
        TagStorage after = tags.snapshot(project);
        assertNotNull(after.getTagByName("Existing"));
        assertNull(after.getTagByName("Refused"));
        assertNull(after.getTagByName("Direct"));
        assertTrue(after.getTagNames("Catalog.Items").isEmpty());
    }

    /** #1375: a merge conflict in the committed file is not replaced by the edit made over an empty store. */
    @Test
    public void unparseableTagFileRefusesMutationsAndStaysByteIdentical() throws Exception {
        Path path = directory.resolve(".settings").resolve(TagConstants.TAGS_FILE);
        Files.writeString(path, CONFLICTED_TAGS, StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(path);
        assertNull(TagService.getInstance().createTag(project, "New", null, null));
        assertFalse(TagService.getInstance().assignTag(project, "Catalog.Items", "Review"));
        assertFalse(tags.update(project, storage -> storage.addTag(new Tag("Direct")), Boolean.TRUE::equals));
        assertArrayEquals(before, Files.readAllBytes(path));
        assertTrue("reads still answer empty", tags.snapshot(project).getTags().isEmpty());
        assertTrue(TagService.getInstance().getCurrentTags(project).unparseable());

        Files.writeString(path, "tags:\n- name: Fixed\n", StandardCharsets.UTF_8);
        assertNotNull("a fixed file is read again by the next edit",
            TagService.getInstance().createTag(project, "New", null, null));
        assertFalse(TagService.getInstance().getCurrentTags(project).unparseable());
        assertNotNull(tags.load(project).getTagByName("Fixed"));
    }

    /** #1375: the MCP read tools see the file as it is on disk now; the cached snapshot does not re-read. */
    @Test
    public void currentReadSeesAFileChangedOutsideTheWorkspaceWithItsParseStatus() throws Exception {
        TagService service = TagService.getInstance();
        var empty = service.getCurrentTags(project);
        assertTrue(empty.storage().getTags().isEmpty());
        assertFalse(empty.unparseable());
        Path path = directory.resolve(".settings").resolve(TagConstants.TAGS_FILE);
        Files.writeString(path, "tags:\n- name: Pulled\n", StandardCharsets.UTF_8);
        var pulled = service.getCurrentTags(project);
        assertNotNull(pulled.storage().getTagByName("Pulled"));
        assertFalse(pulled.unparseable());
        // A delta invalidating the cache between two reads cannot split a storage from its status: both
        // come from one read under one lock, in either direction of the change.
        assertFalse(tags.currentRead(project).unparseable());
        Files.writeString(path, CONFLICTED_TAGS, StandardCharsets.UTF_8);
        tags.invalidate(project);
        var conflicted = tags.currentRead(project);
        assertTrue(conflicted.storage().getTags().isEmpty());
        assertTrue(conflicted.unparseable());
        assertTrue(service.getCurrentTags(project).unparseable());
        Files.writeString(path, "tags:\n- name: Fixed\n", StandardCharsets.UTF_8);
        tags.invalidate(project);
        var fixed = tags.currentRead(project);
        assertNotNull(fixed.storage().getTagByName("Fixed"));
        assertFalse(fixed.unparseable());
        assertNotNull(service.getCurrentTags(project).storage().getTagByName("Fixed"));
        Files.delete(path);
        var gone = service.getCurrentTags(project);
        assertTrue(gone.storage().getTags().isEmpty());
        assertFalse(gone.unparseable());
    }

    /**
     * Codex P1 on #1397: a second writer (another EDT on the same project) cannot slip in between the first
     * writer's read and its write; it is refused instead of being overwritten silently.
     */
    @Test
    public void secondWriterIsRefusedWhileTheFirstHoldsTheFile() throws Exception {
        assertTrue(tags.save(project, new TagStorage()));
        TagYamlStore first = new TagYamlStore();
        TagYamlStore second = new TagYamlStore();
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> firstEdit = executor.submit(() -> first.update(project, storage -> {
                inside.countDown();
                try {
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                return storage.addTag(new Tag("First"));
            }, Boolean.TRUE::equals));
            assertTrue(inside.await(60, TimeUnit.SECONDS));
            assertFalse("the second writer is refused, not lost",
                second.update(project, storage -> storage.addTag(new Tag("Second")), Boolean.TRUE::equals));
            release.countDown();
            assertTrue(firstEdit.get(5, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
        TagStorage onDisk = new TagYamlStore().load(project);
        assertNotNull(onDisk.getTagByName("First"));
        assertNull(onDisk.getTagByName("Second"));
        assertTrue(second.update(project, storage -> storage.addTag(new Tag("Second")), Boolean.TRUE::equals));
        assertNotNull(new TagYamlStore().load(project).getTagByName("Second"));
        assertNotNull(new TagYamlStore().load(project).getTagByName("First"));
    }

    /** Codex P1 on #1397: deleting the last group removes a file that is on disk but not in the workspace tree. */
    @Test
    public void deletingTheLastGroupRemovesAFileNotYetInTheWorkspaceTree() throws Exception {
        GroupStorage pulled = new GroupStorage();
        pulled.addGroup(new Group("Pulled", "Catalogs"));
        Path path = directory.resolve(".settings/groups.yaml");
        Files.writeString(path, groups.dump(pulled), StandardCharsets.UTF_8);
        IFile file = project.getFile(new org.eclipse.core.runtime.Path(".settings/groups.yaml"));
        when(file.exists()).thenReturn(false);
        assertEquals(1, groups.snapshot(project).getGroups().size());

        assertTrue(groups.update(project, storage -> storage.removeGroup("Catalogs/Pulled"), Boolean.TRUE::equals));
        assertFalse("the file is gone from disk", Files.exists(path));
        groups.invalidate(project);
        assertTrue("a reload does not bring the group back", groups.snapshot(project).getGroups().isEmpty());
    }

    /** Codex P1 on #1397: a save through a symbolic link writes the file it names and keeps the link. */
    @Test
    public void saveThroughASymbolicLinkUpdatesItsTargetAndKeepsTheLink() throws Exception {
        Path real = Files.createDirectories(directory.resolve("shared")).resolve("tags.yaml");
        Files.writeString(real, "tags:\n- name: Shared\n", StandardCharsets.UTF_8);
        Path link = directory.resolve(".settings").resolve(TagConstants.TAGS_FILE);
        try {
            Files.createSymbolicLink(link, real);
        } catch (java.io.IOException | UnsupportedOperationException e) {
            org.junit.Assume.assumeNoException("symbolic links are not available here", e);
        }
        assertNotNull(TagService.getInstance().createTag(project, "Added", null, null));
        assertTrue("the link is still a link", Files.isSymbolicLink(link));
        TagStorage target = tags.readYaml(new StringReader(Files.readString(real, StandardCharsets.UTF_8)));
        assertNotNull(target.getTagByName("Shared"));
        assertNotNull(target.getTagByName("Added"));
    }

    /**
     * Codex P1 on #1397: between the read an edit applies to and its write, the file stays locked for other
     * processes too, so a writer in another EDT cannot land in between and be overwritten.
     */
    @Test
    public void fileStaysLockedForOtherProcessesFromTheReadToTheWrite() throws Exception {
        Path path = directory.resolve(".settings").resolve(TagConstants.TAGS_FILE);
        Files.writeString(path, "tags:\n- name: Held\n", StandardCharsets.UTF_8);
        Path launcher = Path.of(System.getProperty("java.home"), "bin",
            System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java");
        org.junit.Assume.assumeTrue("a java launcher is required for a second process",
            Files.isExecutable(launcher));
        String classpath = Path.of(LockProbe.class.getProtectionDomain().getCodeSource().getLocation().toURI())
            .toString();
        java.util.List<String> seen = new java.util.ArrayList<>();
        assertTrue(tags.update(project, storage -> {
            try {
                Process probe = new ProcessBuilder(launcher.toString(), "-cp", classpath, LockProbe.class.getName(),
                    path.toString()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
                assertTrue("the probe process ends", probe.waitFor(60, TimeUnit.SECONDS));
                String[] lines = new String(probe.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip()
                    .split("\\R");
                seen.add(lines[lines.length - 1]);
            } catch (Exception e) {
                throw new AssertionError(e);
            }
            return storage.addTag(new Tag("Added"));
        }, Boolean.TRUE::equals));
        assertEquals("another process finds the file locked while the edit runs", java.util.List.of("busy"), seen);
        TagStorage onDisk = tags.load(project);
        assertNotNull(onDisk.getTagByName("Held"));
        assertNotNull(onDisk.getTagByName("Added"));
    }

    /**
     * #1397: a rename over the file while the edit writes it (a checkout, an editor's safe save) leaves the
     * write in a file nothing names; the edit is not reported as saved and the replacement stays.
     */
    @Test
    public void renameOverTheFileDuringTheEditIsNotReportedAsSaved() throws Exception {
        Path path = directory.resolve(".settings").resolve(TagConstants.TAGS_FILE);
        Files.writeString(path, "tags:\n- name: Before\n", StandardCharsets.UTF_8);
        org.junit.Assume.assumeNotNull("file keys are not available here",
            Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes.class).fileKey());
        Path replacement = directory.resolve("replacement.yaml");
        Files.writeString(replacement, "tags:\n- name: Checkout\n", StandardCharsets.UTF_8);
        assertFalse(tags.update(project, storage -> {
            try {
                Files.move(replacement, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.io.IOException e) {
                throw new AssertionError(e);
            }
            return storage.addTag(new Tag("Lost"));
        }, Boolean.TRUE::equals));
        TagStorage onDisk = new TagYamlStore().load(project);
        assertNotNull(onDisk.getTagByName("Checkout"));
        assertNull(onDisk.getTagByName("Lost"));
    }

    /** A write step that writes part of the content and then fails, as a full disk or a size limit does. */
    private static AbstractProjectYamlStore.Held.Replace failingAfterPart(Runnable meanwhile) {
        return (file, content) -> {
            file.setLength(0);
            file.seek(0);
            file.write(content, 0, content.length / 2);
            meanwhile.run();
            throw new java.io.IOException("No space left on device");
        };
    }

    private static void assertLockFree(Path path) throws Exception {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            FileLock lock = channel.tryLock();
            assertNotNull("the lock was released", lock);
            lock.release();
        }
    }

    /** #1397: a write that fails half way puts the previous bytes back through the handle. */
    @Test
    public void failedWriteRestoresThePreviousBytes() throws Exception {
        Path path = directory.resolve(".settings").resolve(TagConstants.TAGS_FILE);
        Files.writeString(path, "tags:\n- name: Kept\n", StandardCharsets.UTF_8);
        try (var held = AbstractProjectYamlStore.Held.open(path, false)) {
            byte[] content = "tags:\n- name: Kept\n- name: New\n".getBytes(StandardCharsets.UTF_8);
            assertThrows(java.io.IOException.class, () -> held.write(content, failingAfterPart(() -> { })));
        }
        assertEquals("tags:\n- name: Kept\n", Files.readString(path, StandardCharsets.UTF_8));
        assertLockFree(path);
    }

    /**
     * #1397: a first save that fails leaves the file it created empty and deletes nothing by path, so a
     * dangling link through which it was created stays a link.
     */
    @Test
    public void failedFirstSaveLeavesTheCreatedFileEmptyAndTheLinkInPlace() throws Exception {
        Path path = directory.resolve(".settings").resolve(TagConstants.TAGS_FILE);
        Path target = directory.resolve(".settings").resolve("target.yaml");
        boolean linked;
        try {
            Files.createSymbolicLink(path, target.getFileName());
            linked = true;
        } catch (java.io.IOException | UnsupportedOperationException e) {
            linked = false;
        }
        byte[] content = "tags:\n- name: New\n".getBytes(StandardCharsets.UTF_8);
        try (var held = AbstractProjectYamlStore.Held.open(path, true)) {
            assertThrows(java.io.IOException.class, () -> held.write(content, failingAfterPart(() -> { })));
        }
        assertTrue(Files.exists(path));
        assertEquals(0L, Files.size(path));
        assertTrue("an empty file reads as no tags", new TagYamlStore().load(project).getTags().isEmpty());
        if (linked) {
            assertTrue("the link stays", Files.isSymbolicLink(path));
            assertTrue(Files.exists(target));
        }
        assertLockFree(path);
    }

    /** #1397: a file renamed over the path while a failing first save writes it is not touched. */
    @Test
    public void failedFirstSaveLeavesAFileRenamedOverItInPlace() throws Exception {
        Path path = directory.resolve(".settings").resolve(TagConstants.TAGS_FILE);
        Path replacement = directory.resolve("replacement.yaml");
        Files.writeString(replacement, "tags:\n- name: Checkout\n", StandardCharsets.UTF_8);
        byte[] content = "tags:\n- name: New\n".getBytes(StandardCharsets.UTF_8);
        try (var held = AbstractProjectYamlStore.Held.open(path, true)) {
            assertThrows(java.io.IOException.class, () -> held.write(content, failingAfterPart(() -> {
                try {
                    Files.move(replacement, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                } catch (java.io.IOException e) {
                    // Windows does not rename over a file this handle holds open: nothing to replace there.
                }
            })));
        }
        if (!Files.exists(replacement)) {
            assertEquals("tags:\n- name: Checkout\n", Files.readString(path, StandardCharsets.UTF_8));
        }
    }

    /** #1397: where the file system cannot lock, the last group's file is still deleted, as before. */
    @Test
    public void fileSystemWithoutLocksStillDeletesTheEmptiedFile() throws Exception {
        Path path = directory.resolve(".settings").resolve("groups.yaml");
        byte[] bytes = "groups: []\n".getBytes(StandardCharsets.UTF_8);
        Files.write(path, bytes);
        try (FileChannel channel = new NoLocks(FileChannel.open(path, StandardOpenOption.READ,
                StandardOpenOption.WRITE))) {
            assertTrue(AbstractProjectYamlStore.deleteIfUnchanged(channel, path, bytes));
        }
        assertFalse(Files.exists(path));
    }

    /** #1397: a failure after the lock is taken releases it instead of leaving it with an unreachable handle. */
    @Test
    public void openReleasesTheLockWhenTheFileCannotBeIdentifiedAfterLocking() throws Exception {
        Path path = directory.resolve(".settings").resolve(TagConstants.TAGS_FILE);
        Files.writeString(path, "tags: []\n", StandardCharsets.UTF_8);
        AtomicInteger lookups = new AtomicInteger();
        AbstractProjectYamlStore.FileKeys failingSecond = location -> {
            if (lookups.incrementAndGet() == 2) {
                throw new java.io.IOException("attributes unavailable");
            }
            return AbstractProjectYamlStore.Held.fileKey(location);
        };
        assertThrows(java.io.IOException.class, () -> AbstractProjectYamlStore.Held.open(path, false, failingSecond));
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            FileLock lock = channel.tryLock();
            assertNotNull("the lock was released", lock);
            lock.release();
        }
    }

    /** A channel on a file system that cannot lock: every lock attempt fails as such a file system does. */
    private static final class NoLocks extends FileChannel {
        private final FileChannel delegate;

        NoLocks(FileChannel delegate) {
            this.delegate = delegate;
        }

        @Override
        public FileLock tryLock(long position, long size, boolean shared) throws java.io.IOException {
            throw new java.io.IOException("No locks available");
        }

        @Override
        public FileLock lock(long position, long size, boolean shared) throws java.io.IOException {
            throw new java.io.IOException("No locks available");
        }

        @Override
        public int read(java.nio.ByteBuffer dst) throws java.io.IOException {
            return delegate.read(dst);
        }

        @Override
        public long read(java.nio.ByteBuffer[] dsts, int offset, int length) throws java.io.IOException {
            return delegate.read(dsts, offset, length);
        }

        @Override
        public int write(java.nio.ByteBuffer src) throws java.io.IOException {
            return delegate.write(src);
        }

        @Override
        public long write(java.nio.ByteBuffer[] srcs, int offset, int length) throws java.io.IOException {
            return delegate.write(srcs, offset, length);
        }

        @Override
        public long position() throws java.io.IOException {
            return delegate.position();
        }

        @Override
        public FileChannel position(long newPosition) throws java.io.IOException {
            delegate.position(newPosition);
            return this;
        }

        @Override
        public long size() throws java.io.IOException {
            return delegate.size();
        }

        @Override
        public FileChannel truncate(long size) throws java.io.IOException {
            delegate.truncate(size);
            return this;
        }

        @Override
        public void force(boolean metaData) throws java.io.IOException {
            delegate.force(metaData);
        }

        @Override
        public long transferTo(long position, long count, java.nio.channels.WritableByteChannel target)
                throws java.io.IOException {
            return delegate.transferTo(position, count, target);
        }

        @Override
        public long transferFrom(java.nio.channels.ReadableByteChannel src, long position, long count)
                throws java.io.IOException {
            return delegate.transferFrom(src, position, count);
        }

        @Override
        public int read(java.nio.ByteBuffer dst, long position) throws java.io.IOException {
            return delegate.read(dst, position);
        }

        @Override
        public int write(java.nio.ByteBuffer src, long position) throws java.io.IOException {
            return delegate.write(src, position);
        }

        @Override
        public java.nio.MappedByteBuffer map(MapMode mode, long position, long size) throws java.io.IOException {
            return delegate.map(mode, position, size);
        }

        @Override
        protected void implCloseChannel() throws java.io.IOException {
            delegate.close();
        }
    }

    /** Tries the file's lock from its own process and says whether it was free. */
    public static final class LockProbe {
        public static void main(String[] args) throws Exception {
            try (FileChannel channel = FileChannel.open(Path.of(args[0]), StandardOpenOption.WRITE);
                 FileLock lock = channel.tryLock()) {
                System.out.println(lock == null ? "busy" : "free");
            }
        }
    }

    /**
     * #1397: a file that does not exist yet has nothing to lock while the edit is computed; when another
     * writer creates it meanwhile, the edit is applied again to that content instead of replacing it.
     */
    @Test
    public void fileCreatedByAnotherWriterDuringTheFirstEditIsNotReplaced() throws Exception {
        TagYamlStore first = new TagYamlStore();
        TagYamlStore second = new TagYamlStore();
        AtomicInteger calls = new AtomicInteger();
        assertTrue(first.update(project, storage -> {
            if (calls.getAndIncrement() == 0) {
                assertTrue(second.update(project, other -> other.addTag(new Tag("Second")), Boolean.TRUE::equals));
            }
            return storage.addTag(new Tag("First"));
        }, Boolean.TRUE::equals));
        assertEquals("the edit was applied again to the file the other writer created", 2, calls.get());
        TagStorage onDisk = new TagYamlStore().load(project);
        assertNotNull(onDisk.getTagByName("First"));
        assertNotNull(onDisk.getTagByName("Second"));
    }

    /**
     * Codex P1 on #1397: a dangling relative link inside a linked {@code .settings} resolves against the
     * physical directory, as the system does, not against the spelled path.
     */
    @Test
    public void danglingRelativeLinkInALinkedFolderCreatesTheFileItNames() throws Exception {
        Path shared = Files.createDirectories(directory.resolve("shared/settings"));
        Path settings = directory.resolve(".settings");
        Files.delete(settings);
        Path link = settings.resolve(TagConstants.TAGS_FILE);
        try {
            Files.createSymbolicLink(settings, Path.of("shared", "settings"));
            Files.createSymbolicLink(link, Path.of("..", "tags.yaml"));
        } catch (java.io.IOException | UnsupportedOperationException e) {
            org.junit.Assume.assumeNoException("symbolic links are not available here", e);
        }
        assertNotNull(TagService.getInstance().createTag(project, "Added", null, null));
        Path intended = shared.getParent().resolve("tags.yaml");
        assertTrue("the file the link names is created", Files.exists(intended));
        assertFalse("nothing is written next to the spelled path", Files.exists(directory.resolve("tags.yaml")));
        assertNotNull(tags.readYaml(new StringReader(Files.readString(intended, StandardCharsets.UTF_8)))
            .getTagByName("Added"));
        assertTrue(Files.isSymbolicLink(link));
    }

    /** Codex P2 on #1397: an edit keeps the permissions of the file it rewrites. */
    @Test
    public void editKeepsTheFilePermissions() throws Exception {
        Path path = directory.resolve(".settings").resolve(TagConstants.TAGS_FILE);
        Files.writeString(path, "tags:\n- name: Shared\n", StandardCharsets.UTF_8);
        org.junit.Assume.assumeTrue("POSIX permissions are not available here",
            Files.getFileStore(path).supportsFileAttributeView("posix"));
        var shared = java.nio.file.attribute.PosixFilePermissions.fromString("rw-rw-r--");
        Files.setPosixFilePermissions(path, shared);
        assertNotNull(TagService.getInstance().createTag(project, "Added", null, null));
        assertEquals(shared, Files.getPosixFilePermissions(path));
        assertNotNull(tags.load(project).getTagByName("Added"));
    }

    /** #1375: the same for groups.yaml. */
    @Test
    public void unparseableGroupFileRefusesMutationsAndStaysByteIdentical() throws Exception {
        Path path = directory.resolve(".settings/groups.yaml");
        Files.writeString(path, "groups:\n<<<<<<< HEAD\n- name: Ours\n  path: Catalogs\n=======\n"
            + "- name: Theirs\n  path: Catalogs\n>>>>>>> branch\n", StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(path);
        GroupServiceImpl service = new GroupServiceImpl();
        assertNull(service.createGroup(project, "New", "Catalogs", null));
        assertArrayEquals(before, Files.readAllBytes(path));
    }

    /** #1375: a file replaced on disk without a workspace delta (command-line git pull) is re-read before a write. */
    @Test
    public void tagFileChangedOnDiskAfterLoadIsNotOverwritten() throws Exception {
        TagService service = TagService.getInstance();
        assertNotNull(service.createTag(project, "Local", null, null));
        TagStorage pulled = tags.load(project);
        pulled.addTag(new Tag("Pulled"));
        pulled.assignTag("Catalog.Items", "Pulled");
        Path path = directory.resolve(".settings").resolve(TagConstants.TAGS_FILE);
        Files.writeString(path, tags.dump(pulled), StandardCharsets.UTF_8);

        assertNotNull(service.createTag(project, "After", null, null));
        TagStorage onDisk = tags.readYaml(new StringReader(Files.readString(path, StandardCharsets.UTF_8)));
        assertNotNull(onDisk.getTagByName("Local"));
        assertNotNull("the pulled tag survives the next edit", onDisk.getTagByName("Pulled"));
        assertEquals(java.util.Set.of("Pulled"), onDisk.getTagNames("Catalog.Items"));
        assertNotNull(onDisk.getTagByName("After"));
    }

    /** #1375: a groups.yaml that arrives for the first time is not replaced by the next group edit. */
    @Test
    public void groupFileArrivingOnDiskAfterLoadIsNotOverwritten() throws Exception {
        GroupServiceImpl service = new GroupServiceImpl();
        assertTrue(service.getAllGroups(project).isEmpty());
        GroupStorage pulled = new GroupStorage();
        pulled.addGroup(new Group("Pulled", "Catalogs"));
        Path path = directory.resolve(".settings/groups.yaml");
        Files.writeString(path, groups.dump(pulled), StandardCharsets.UTF_8);

        assertNotNull(service.createGroup(project, "Local", "Catalogs", null));
        GroupStorage onDisk = groups.readYaml(new StringReader(Files.readString(path, StandardCharsets.UTF_8)));
        assertEquals(2, onDisk.getGroups().size());
    }

    private static final String CONFLICTED_TAGS = "assignments:\n<<<<<<< HEAD\n  Catalog.Items:\n  - Review\n"
        + "=======\n  Catalog.Items:\n  - Done\n>>>>>>> branch\ntags:\n- name: Review\n- name: Done\n";

    /** An unreadable file is not replaced by a store built from nothing. */
    @Test
    public void unreadableFileRefusesMutations() throws Exception {
        Path path = directory.resolve(".settings").resolve(TagConstants.TAGS_FILE);
        Files.createDirectories(path);
        assertFalse(tags.update(project, storage -> storage.addTag(new Tag("Lost")), Boolean.TRUE::equals));
        assertNull(TagService.getInstance().createTag(project, "Lost", null, null));
        assertTrue(Files.isDirectory(path));
        assertTrue(tags.snapshot(project).getTags().isEmpty());
        var current = tags.currentRead(project);
        assertTrue("a file that cannot be read is not reported as an empty one", current.unreadable());
        assertFalse(current.unparseable());
    }

    /** A read that fails mid-stream (Linux opens a directory and fails on read) is not a parse error. */
    @Test
    public void failingReadIsNotMistakenForAnEmptyFile() throws Exception {
        IProject broken = mock(IProject.class);
        when(broken.getName()).thenReturn("broken-read");
        IFile file = mock(IFile.class);
        when(file.exists()).thenReturn(true);
        when(file.getContents(anyBoolean())).thenAnswer(invocation -> new java.io.InputStream() {
            @Override public int read() throws java.io.IOException { throw new java.io.IOException("Is a directory"); }
        });
        when(broken.getFile(any(IPath.class))).thenReturn(file);
        assertFalse(tags.update(broken, storage -> storage.addTag(new Tag("Lost")), Boolean.TRUE::equals));
        verify(file, never()).setContents(any(java.io.InputStream.class), anyBoolean(), anyBoolean(), any());
        verify(file, never()).create(any(java.io.InputStream.class), anyBoolean(), any());
        verify(file, never()).refreshLocal(anyInt(), any());
    }

    @Test
    public void refusedResultIsFalseForAFlagAndNullOtherwise() {
        assertEquals(Boolean.FALSE, AbstractProjectYamlStore.refused(Boolean.TRUE));
        assertNull(AbstractProjectYamlStore.refused(new Tag("Created")));
    }

    /**
     * Codex P1 on #965: a resource listener invalidates while the workspace holds a rule that a writer
     * holding the project lock waits for; invalidation must not wait for that lock.
     */
    @Test
    public void invalidateDoesNotWaitForTheProjectLock() throws Exception {
        tags.update(project, storage -> storage.addTag(new Tag("Cached")), Boolean.TRUE::equals);
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> writer = executor.submit(() -> tags.update(project, storage -> {
                holding.countDown();
                await(release);
                return false;
            }, Boolean.TRUE::equals));
            await(holding);
            Future<?> listener = executor.submit(() -> tags.invalidate(project));
            listener.get(2, TimeUnit.SECONDS);
            release.countDown();
            writer.get(5, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
        Files.writeString(directory.resolve(".settings").resolve(TagConstants.TAGS_FILE),
            "tags:\n- name: External\n", StandardCharsets.UTF_8);
        tags.invalidate(project);
        TagStorage reloaded = tags.snapshot(project);
        assertNotNull("an invalidation reloads the file", reloaded.getTagByName("External"));
        assertNull(reloaded.getTagByName("Cached"));
    }

    private static void concurrent(Runnable first, Runnable second) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<?> a = executor.submit(() -> { await(start); first.run(); });
            Future<?> b = executor.submit(() -> { await(start); second.run(); });
            start.countDown();
            a.get(30, TimeUnit.SECONDS);
            b.get(30, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private static void await(CountDownLatch start) {
        try {
            assertTrue(start.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    public static class ForeignBean {
        static final AtomicInteger constructions = new AtomicInteger();
        public ForeignBean() {
            constructions.incrementAndGet();
        }
    }
}
