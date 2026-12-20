package com.ditrix.edt.mcp.server.transport;

import com.ditrix.edt.mcp.server.tools.*;
import com.ditrix.edt.mcp.server.protocol.*;
import static org.junit.Assert.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.jar.*;
import java.util.regex.Pattern;

import org.junit.*;

import com.ditrix.edt.mcp.server.dispatch.McpCatalog;
import com.ditrix.edt.mcp.server.ipc.EndpointRegistry;
import com.ditrix.edt.mcp.server.ipc.PrivatePaths;
import com.ditrix.edt.mcp.server.ipc.StdioBootstrap;
import com.ditrix.edt.mcp.server.tools.registry.BuiltInToolRegistrar;
import com.google.gson.*;

public class BootstrapPackagingTest extends StdioTestSupport
{
    // Avoid reserving a host-sized initial heap for each nested launcher and debugger JVM.
    private static final String INITIAL_HEAP = "-Xms16m";
    private static final String MAIN = "com.ditrix.edt.mcp.server.ipc.StdioEntry";
    private static final String STDIO_ENTRY = "com/ditrix/edt/mcp/server/ipc/StdioEntry.class";
    private static final String PRIVATE_PATHS = "com/ditrix/edt/mcp/server/ipc/PrivatePaths.class";
    private static final String PRIVATE_PATHS_HELPER = "com/ditrix/edt/mcp/server/ipc/PrivatePaths$1.class";
    private static final Pattern PROJECT_CLASS_REFERENCE = Pattern.compile("com/ditrix/[A-Za-z0-9_$/]+");
    /** The entry runs before any EDT service and must not launch a process an antivirus can stop. */
    private static final Pattern FORBIDDEN_ENTRY_REFERENCE = Pattern.compile(
        "java/lang/ProcessBuilder|java/lang/Runtime(?![A-Za-z0-9_$])|(?i:powershell)|org/eclipse/|org/osgi/|com/google/gson/");
    private byte[] fakeRuntime;
    private record EntryFiles(Path directory, Path entry, Path runtime, Path marker) { }
    private record Execution(int exit, String stdout, String stderr) { }

    private Execution runBootstrap(String... args) throws Exception
    { return runBootstrapInput("", args); }

    private Execution runBootstrapInput(String input, String... args) throws Exception
    {
        Path directory = temporary.newFolder().toPath(), runtime = runtimeJar(directory);
        var command = new ArrayList<>(List.of(jdkBinary("java").toString(), INITIAL_HEAP, "-cp", runtime.toString(),
            "com.ditrix.edt.mcp.server.ipc.StdioBootstrap"));
        command.addAll(List.of(args)); return executeInput(directory, input, command.toArray(String[]::new));
    }

    /** Copies the runtime jar the plugin ships into the directory, as {@code runtime.jar}. */
    private static Path runtimeJar(Path directory) throws IOException
    {
        Path runtime = directory.resolve("runtime.jar");
        try (var resource = StdioBootstrap.class.getResourceAsStream("/bootstrap/edt-mcp-runtime.jar"))
        { assertNotNull(resource); Files.copy(resource, runtime); }
        return runtime;
    }

    @Test public void missingInstallNamesTheOptionAndConfigurationFix() throws Exception
    {
        Path missing = temporary.getRoot().toPath().resolve("no-such-edt");
        var result = runBootstrap("-install", missing.toString(), "-data", temporary.getRoot().toString());
        assertEquals(1, result.exit()); assertEquals("", result.stdout());
        assertEquals("EDT MCP bootstrap: -install path does not exist: " + missing
            + ". Set -install to the EDT installation directory in .mcp.json." + System.lineSeparator(), result.stderr());
    }

    @Test public void installFileNamesTheOptionAndConfigurationFix() throws Exception
    {
        Path file = temporary.newFile("not-an-install").toPath();
        var result = runBootstrap("-install", file.toString(), "-data", temporary.getRoot().toString());
        assertEquals(1, result.exit()); assertEquals("", result.stdout());
        assertEquals("EDT MCP bootstrap: -install is not a directory: " + file
            + ". Set -install to the EDT installation directory in .mcp.json." + System.lineSeparator(), result.stderr());
    }

    @Test public void invalidMainOptionsNameTheOptionAndConfigurationFix() throws Exception
    {
        Path install = temporary.newFolder().toPath(); Files.writeString(install.resolve("1cedt.ini"), "");
        for (String option : List.of("-data", "-configuration"))
        {
            var result = option.equals("-data") ? runBootstrap("-install", install.toString(), "-data", ".")
                : runBootstrap("-install", install.toString(), "-data", temporary.getRoot().toString(), option, ".");
            assertEquals(1, result.exit()); assertEquals("", result.stdout());
            assertEquals("EDT MCP bootstrap: " + option + " must be an absolute path: ."
                + " Set an absolute directory path in .mcp.json." + System.lineSeparator(), result.stderr());
        }
    }

    @Test public void unreadableOrMalformedInstallIniNamesTheInstallFix() throws Exception
    {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        Path install = temporary.newFolder().toPath();
        for (boolean malformed : List.of(false, true))
        {
            if (malformed) { Files.writeString(install.resolve("1cedt.ini"), "-Dosgi.requiredJavaVersion=invalid\n"); }
            var result = runBootstrap("-install", install.toString(), "-data", temporary.getRoot().toString());
            assertEquals(1, result.exit()); assertEquals("", result.stdout());
            assertTrue(result.stderr(), result.stderr().startsWith("EDT MCP bootstrap: Cannot use -install " + install + ": "));
            assertTrue(result.stderr(), result.stderr().endsWith("Set -install to the EDT installation directory in .mcp.json." + System.lineSeparator()));
        }
    }

    @Test public void tooOldJavaPreservesVmAdviceWithoutInstallAdvice() throws Exception
    {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        Path install = temporary.newFolder().toPath(); int required = Runtime.version().feature() + 1;
        Files.writeString(install.resolve("1cedt.ini"), "-Dosgi.requiredJavaVersion=" + required + "\n");
        var result = runBootstrap("-install", install.toString(), "-data", temporary.getRoot().toString());
        assertEquals(1, result.exit()); assertEquals("", result.stdout());
        assertEquals("EDT MCP bootstrap: This EDT install requires Java " + required
            + "; select it with the EDT launcher -vm option." + System.lineSeparator(), result.stderr());
        assertFalse(result.stderr(), result.stderr().contains("-install"));
    }

    @Test public void malformedRequiredJavaVersionKeepsInstallAdviceWithOneFullStop() throws Exception
    {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        Path install = temporary.newFolder().toPath(), ini = install.resolve("1cedt.ini");
        Files.writeString(ini, "-Dosgi.requiredJavaVersion=invalid\n");
        var result = runBootstrap("-install", install.toString(), "-data", temporary.getRoot().toString());
        assertEquals(1, result.exit()); assertEquals("", result.stdout());
        assertEquals("EDT MCP bootstrap: Cannot use -install " + install
            + ": Invalid -Dosgi.requiredJavaVersion value 'invalid' in " + ini
            + ". Set -install to the EDT installation directory in .mcp.json." + System.lineSeparator(), result.stderr());
        assertFalse(result.stderr(), result.stderr().contains(".."));
    }

    @Test public void packagedRuntimeAnswersInitializeWithoutEdt() throws Exception
    {
        Path install = temporary.newFolder().toPath();
        Files.writeString(install.resolve("1cedt.ini"), "");
        var result = runBootstrapInput("""
            {"jsonrpc":"2.0","id":7,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{}}}
            """, "-install", install.toString(), "-data", temporary.getRoot().toString());
        assertEquals(result.stderr(), 0, result.exit());
        var response = JsonParser.parseString(result.stdout()).getAsJsonObject();
        assertEquals("7", response.get("id").toString());
        var init = response.getAsJsonObject("result");
        assertEquals("2025-11-25", init.get("protocolVersion").getAsString());
        assertEquals(McpConstants.SERVER_INSTRUCTIONS, init.get("instructions").getAsString());
    }

    @Test public void packagedRuntimeDiscoversWithoutEdt() throws Exception
    {
        Path install = temporary.newFolder().toPath();
        Files.writeString(install.resolve("1cedt.ini"), "");
        String meta = """
            "io.modelcontextprotocol/protocolVersion":"2026-07-28","io.modelcontextprotocol/clientCapabilities":{}
            """.strip();
        String input = """
            {"jsonrpc":"2.0","id":9,"method":"server/discover","params":{"_meta":{%s}}}
            {"jsonrpc":"2.0","id":10,"method":"skills/list","params":{"_meta":{%s}}}
            {"jsonrpc":"2.0","id":11,"method":"skills/get","params":{"uri":"skill://edt-bsl-code/SKILL.md","_meta":{%s}}}
            {"jsonrpc":"2.0","id":12,"method":"resources/read","params":{"uri":"skill://edt-bsl-code/SKILL.md","_meta":{%s}}}
            {"jsonrpc":"2.0","id":13,"method":"tools/list","params":{"_meta":{%s}}}
            {"jsonrpc":"2.0","id":14,"method":"resources/list","params":{"_meta":{%s}}}
            {"jsonrpc":"2.0","id":15,"method":"resources/read","params":{"uri":"skill://missing","_meta":{%s}}}
            """.formatted(meta, meta, meta, meta, meta, meta, meta);
        var result = runBootstrapInput(input, "-install", install.toString(), "-data", temporary.getRoot().toString());
        assertEquals(result.stderr(), 0, result.exit());
        var lines = result.stdout().lines().map(line -> JsonParser.parseString(line).getAsJsonObject()).toList();
        assertEquals(7, lines.size());
        var response = lines.get(0);
        assertEquals("9", response.get("id").toString());
        assertFalse(response.toString(), response.has("error"));
        var discovery = response.getAsJsonObject("result");
        assertEquals("complete", discovery.get("resultType").getAsString());
        assertEquals("2026-07-28", discovery.getAsJsonArray("supportedVersions").get(0).getAsString());
        assertEquals(new JsonObject(), discovery.getAsJsonObject("capabilities").getAsJsonObject("extensions")
            .get("io.modelcontextprotocol/skills"));
        assertFalse(discovery.getAsJsonObject("capabilities").getAsJsonObject("tools")
            .get("listChanged").getAsBoolean());
        for (var line : lines.subList(0, 6))
        {
            var value = line.getAsJsonObject("result");
            assertEquals("complete", value.get("resultType").getAsString());
            assertEquals("private", value.get("cacheScope").getAsString());
            assertEquals(0, value.get("ttlMs").getAsInt());
        }
        var skills = lines.get(1).getAsJsonObject("result").getAsJsonArray("skills");
        assertEquals(5, skills.size());
        var skill = lines.get(2).getAsJsonObject("result").getAsJsonObject("skill");
        assertTrue(skills.contains(skill));
        var file = lines.get(3).getAsJsonObject("result").getAsJsonArray("contents").get(0).getAsJsonObject();
        assertEquals("skill://edt-bsl-code/SKILL.md", file.get("uri").getAsString());
        assertTrue(file.get("text").getAsString().startsWith("---\nname: edt-bsl-code"));
        assertTrue(lines.get(4).getAsJsonObject("result").getAsJsonArray("tools").size() > 0);
        var resources = lines.get(5).getAsJsonObject("result").getAsJsonArray("resources");
        assertEquals(skills.size(), resources.size());
        for (int i = 0; i < skills.size(); i++)
        {
            assertEquals(skills.get(i).getAsJsonObject().get("uri"), resources.get(i).getAsJsonObject().get("uri"));
        }
        var error = lines.get(6).getAsJsonObject("error");
        assertEquals(-32602, error.get("code").getAsInt());
        assertEquals("skill://missing", error.getAsJsonObject("data").get("uri").getAsString());
    }

    @Test public void truncatedStdioFrameNamesClientConnectionAndFrameFix() throws Exception
    {
        Path install = temporary.newFolder().toPath(); Files.writeString(install.resolve("1cedt.ini"), "");
        var result = runBootstrapInput("{", "-install", install.toString(), "-data", temporary.getRoot().toString());
        assertEquals(1, result.exit()); assertEquals("", result.stdout());
        assertEquals("EDT MCP bootstrap: MCP stdio transport failed: Truncated JSON-RPC frame. "
            + "Check the client's stdio connection and newline-delimited UTF-8 JSON-RPC frames."
            + System.lineSeparator(), result.stderr());
    }

    private static Path jdkBinary(String name)
    {
        return Path.of(System.getProperty("java.home"), "bin", name
            + (System.getProperty("os.name").startsWith("Windows") ? ".exe" : ""));
    }

    private static Execution execute(Path directory, String... command) throws Exception
    { return executeInput(directory, "", command); }

    private static Execution executeInput(Path directory, String input, String... command) throws Exception
    {
        Path stdout = directory.resolve("stdout"), stderr = directory.resolve("stderr");
        var builder = new ProcessBuilder(command).redirectOutput(stdout.toFile()).redirectError(stderr.toFile());
        for (String variable : List.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"))
        { builder.environment().remove(variable); }
        Process process = builder.start();
        try
        {
            try (var stdin = process.getOutputStream()) { stdin.write(input.getBytes(StandardCharsets.UTF_8)); }
            assertTrue("Owned child JVM must finish", process.waitFor(20, TimeUnit.SECONDS));
            return new Execution(process.exitValue(), Files.readString(stdout), Files.readString(stderr));
        }
        finally { if (process.isAlive()) { process.destroyForcibly(); process.waitFor(5, TimeUnit.SECONDS); } }
    }

    private byte[] fakeRuntime() throws Exception
    {
        if (fakeRuntime != null) { return fakeRuntime; }
        fakeRuntime = fakeRuntime("runtime executed"); return fakeRuntime;
    }

    private byte[] fakeRuntime(String message) throws Exception
    {
        Path directory = temporary.newFolder().toPath(); Path source = directory.resolve("StdioBootstrap.java");
        Files.writeString(source, """
            package com.ditrix.edt.mcp.server.ipc;
            public final class StdioBootstrap {
                static {
                    try { java.nio.file.Files.writeString(java.nio.file.Path.of(System.getProperty("entry.marker")), "runtime executed"); }
                    catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
                }
                public static void main(String[] args) { }
            }
            """);
        Files.writeString(source, Files.readString(source).replace("runtime executed", message));
        var compiled = execute(directory, jdkBinary("javac").toString(), "-J" + INITIAL_HEAP, "--release", "17", "-d", directory.toString(), source.toString());
        assertEquals(compiled.stderr(), 0, compiled.exit());
        var bytes = new ByteArrayOutputStream();
        try (var jar = new JarOutputStream(bytes))
        {
            String name = "com/ditrix/edt/mcp/server/ipc/StdioBootstrap.class";
            var entry = new JarEntry(name); entry.setTime(0); jar.putNextEntry(entry);
            jar.write(Files.readAllBytes(directory.resolve(name))); jar.closeEntry();
        }
        return bytes.toByteArray();
    }

    private EntryFiles entryFiles() throws Exception
    {
        Path root = EndpointRegistry.userPath(System.getProperty("os.name"),
            Map.of("LOCALAPPDATA", temporary.newFolder().toString(),
                "XDG_RUNTIME_DIR", temporary.newFolder().toString()), temporary.getRoot().toPath());
        PrivatePaths.directory(root);
        Path directory = PrivatePaths.directory(root.resolve("bootstrap/install"));
        Path entry = directory.resolve("entry.jar");
        try (var input = StdioBootstrap.class.getResourceAsStream("/bootstrap/edt-mcp-bootstrap.jar"))
        {
            assertNotNull("Use the real entry jar built into the plugin", input); Files.copy(input, entry);
        }
        byte[] bytes = fakeRuntime();
        String name = StdioPluginSupportTest.runtimeName(bytes);
        Path runtime = directory.resolve(name);
        PrivatePaths.atomicWrite(runtime, bytes);
        PrivatePaths.atomicWrite(directory.resolve("current"), (name + "\n").getBytes(StandardCharsets.UTF_8));
        return new EntryFiles(directory, entry, runtime, directory.resolve("executed.marker"));
    }

    private Execution runEntry(EntryFiles files) throws Exception
    {
        return execute(files.directory(), jdkBinary("java").toString(), INITIAL_HEAP, "-Dentry.marker=" + files.marker(),
            "-cp", files.entry().toString(), MAIN);
    }

    private static void assertRefused(EntryFiles files, Execution result) throws Exception
    {
        assertFalse("Refused runtime must never initialize", Files.exists(files.marker()));
        assertEquals("Nothing may reach stdout", "", result.stdout());
        assertEquals(1, result.exit());
        assertTrue(result.stderr(), result.stderr().startsWith("EDT MCP entry: "));
        assertEquals(result.stderr(), 1, result.stderr().lines().count());
    }

    @Test public void builtEntryDoesNotUseAnotherAbiPointer() throws Exception
    {
        var files = entryFiles();
        // A different ABI namespace must not substitute for the installed launcher's pointer.
        PrivatePaths.atomicWrite(files.directory().resolve("current-abi-2"),
            ("abi-2-" + files.runtime().getFileName() + "\n").getBytes(StandardCharsets.UTF_8));
        PrivatePaths.atomicWrite(files.directory().resolve("abi-2-" + files.runtime().getFileName()), fakeRuntime());
        Files.deleteIfExists(files.directory().resolve("current"));
        assertRefused(files, runEntry(files));
    }

    @Test public void builtEntryRejectsAnExecutableRuntimeFromAnotherAbi() throws Exception
    {
        var files = entryFiles();
        String otherAbi = "abi-2-" + files.runtime().getFileName();
        PrivatePaths.atomicWrite(files.directory().resolve(otherAbi), fakeRuntime());
        PrivatePaths.atomicWrite(files.directory().resolve("current"),
            (otherAbi + "\n").getBytes(StandardCharsets.UTF_8));
        assertRefused(files, runEntry(files));
    }

    @Test public void builtEntryExecutesAValidRuntimeWithOnlyTheEntryJarOnItsClasspath() throws Exception
    {
        var files = entryFiles();
        EndpointRegistryTest.makeForeignWritable(files.directory().getParent().getParent().getParent());
        var result = runEntry(files);
        assertTrue("Runtime marker must exist; stderr=" + result.stderr(), Files.exists(files.marker()));
        assertEquals("runtime executed", Files.readString(files.marker()));
        assertEquals(result.stderr(), 0, result.exit());
        assertEquals("", result.stdout()); assertEquals("", result.stderr());
    }

    @Test public void retainedEntryExecutesTheNewRuntimeWhenReplacementIsDenied() throws Exception
    {
        var files = entryFiles();
        byte[] oldEntry = Files.readAllBytes(files.entry());
        Path destination = files.directory().resolve("edt-mcp-bootstrap.jar");
        PrivatePaths.atomicWrite(destination, oldEntry);
        byte[] replacement = fakeRuntime("updated runtime executed");
        assertThrows(java.nio.file.AccessDeniedException.class, () ->
            StdioPluginSupport.extractBootstrap(files.directory(), replacement, new byte[]{0}, Files::delete,
                (target, bytes) -> { throw new java.nio.file.AccessDeniedException(target.toString()); }));
        assertArrayEquals(oldEntry, Files.readAllBytes(destination));
        var retained = new EntryFiles(files.directory(), destination, files.runtime(), files.marker());
        var result = runEntry(retained);
        assertEquals(result.stderr(), 0, result.exit());
        assertEquals("", result.stdout()); assertEquals("", result.stderr());
        assertEquals("updated runtime executed", Files.readString(files.marker()));
    }

    @Test public void builtEntryRejectsForeignWritableDirectoryBeforeRuntimeInitialization() throws Exception
    {
        var files = entryFiles(); EndpointRegistryTest.makeForeignWritable(files.directory());
        assertRefused(files, runEntry(files));
    }

    private void assertForeignWritableAncestorRefused(int depth) throws Exception
    {
        var files = entryFiles(); Path ancestor = files.directory();
        for (int level = 0; level < depth; level++) { ancestor = ancestor.getParent(); }
        EndpointRegistryTest.makeForeignWritable(ancestor);
        assertRefused(files, runEntry(files));
    }

    @Test public void builtEntryRejectsForeignWritableBootstrapParent() throws Exception
    { assertForeignWritableAncestorRefused(1); }

    @Test public void builtEntryRejectsForeignWritableStorageRoot() throws Exception
    { assertForeignWritableAncestorRefused(2); }

    @Test public void builtEntryRejectsRuntimeBytesThatDoNotMatchTheirContentAddress() throws Exception
    {
        var files = entryFiles();
        // Keep a loadable jar so the marker exposes execution by an unchecked entry.
        try (var fileSystem = FileSystems.newFileSystem(files.runtime(), Map.of()))
        { Files.writeString(fileSystem.getPath("/altered.txt"), "changed after publication"); }
        assertRefused(files, runEntry(files));
    }

    @Test public void builtEntryRejectsAForeignWriteGrantBeforeRuntimeInitialization() throws Exception
    {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var files = entryFiles(); var view = Files.getFileAttributeView(files.runtime(), AclFileAttributeView.class);
        var entries = new ArrayList<>(view.getAcl());
        entries.add(EndpointRegistryTest.grant(EndpointRegistryTest.windowsAccounts().get("everyone"),
            Set.of(AclEntryPermission.WRITE_DATA), false)); view.setAcl(entries);
        assertRefused(files, runEntry(files));
    }

    @Test public void builtEntryRefusesAMissingRuntimeOnStderrWithoutExecutingAnything() throws Exception
    {
        var files = entryFiles(); Files.delete(files.runtime());
        assertRefused(files, runEntry(files));
    }

    private final class PausedEntry implements AutoCloseable
    {
        final Path control;
        final Process process;

        PausedEntry(EntryFiles files) throws Exception
        {
            control = temporary.newFolder().toPath();
            Path source = control.resolve("PauseEntry.java");
            Files.writeString(source, """
                import com.sun.jdi.*;
                import com.sun.jdi.event.*;
                import java.nio.file.*;
                import java.util.concurrent.TimeUnit;
                public class PauseEntry {
                    public static void main(String[] args) throws Exception {
                        Path control = Path.of(args[2]);
                        var connector = Bootstrap.virtualMachineManager().defaultConnector();
                        var options = connector.defaultArguments();
                        options.get("main").setValue("com.ditrix.edt.mcp.server.ipc.StdioEntry");
                        options.get("options").setValue(args[3] + " -cp \\\"" + args[0] + "\\\" -Dentry.marker=\\\"" + args[1] + "\\\"");
                        options.get("home").setValue(System.getProperty("java.home"));
                        var vm = connector.launch(options); var child = vm.process();
                        try {
                            var request = vm.eventRequestManager().createMethodEntryRequest();
                            request.addClassFilter("java.net.URLClassLoader"); request.enable(); vm.resume();
                            boolean paused = false;
                            while (!paused) {
                                var events = vm.eventQueue().remove(15000);
                                if (events == null) { throw new AssertionError("Entry did not reach its loader"); }
                                for (var event : events) {
                                    if (event instanceof MethodEntryEvent method && method.method().isConstructor()) {
                                        request.disable(); paused = true;
                                        Files.writeString(control.resolve("paused"), "verified runtime, unopened loader");
                                        if (System.in.read() != 'x') { throw new AssertionError("Missing resume signal"); }
                                    }
                                }
                                events.resume();
                            }
                            vm.dispose();
                            if (!child.waitFor(15, TimeUnit.SECONDS)) { throw new AssertionError("Entry did not finish"); }
                            Files.writeString(control.resolve("exit"), Integer.toString(child.exitValue()));
                            Files.write(control.resolve("stdout"), child.getInputStream().readAllBytes());
                            Files.write(control.resolve("stderr"), child.getErrorStream().readAllBytes());
                        } finally {
                            if (child.isAlive()) { child.destroyForcibly(); child.waitFor(5, TimeUnit.SECONDS); }
                        }
                    }
                }
                """);
            var builder = new ProcessBuilder(jdkBinary("java").toString(), INITIAL_HEAP, "--add-modules", "jdk.jdi",
                source.toString(), files.entry().toString(), files.marker().toString(), control.toString(), INITIAL_HEAP)
                .redirectOutput(control.resolve("probe.stdout").toFile()).redirectError(control.resolve("probe.stderr").toFile());
            for (String variable : List.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"))
            { builder.environment().remove(variable); }
            Process started = builder.start();
            process = started;
            Path paused = control.resolve("paused");
            if (!com.ditrix.edt.mcp.server.Poller.sees(() -> Files.exists(paused) || !started.isAlive(), 20_000)
                || !Files.exists(control.resolve("paused")))
            {
                close(); fail("Entry did not pause: " + Files.readString(control.resolve("probe.stderr")));
            }
        }

        Execution resume() throws Exception
        {
            process.getOutputStream().write('x'); process.getOutputStream().close();
            assertTrue("Debugger helper must finish", process.waitFor(20, TimeUnit.SECONDS));
            assertEquals(Files.readString(control.resolve("probe.stderr")), 0, process.exitValue());
            return new Execution(Integer.parseInt(Files.readString(control.resolve("exit"))),
                Files.readString(control.resolve("stdout")), Files.readString(control.resolve("stderr")));
        }

        @Override public void close() throws Exception
        {
            process.getOutputStream().close();
            if (!process.waitFor(5, TimeUnit.SECONDS)) { process.destroyForcibly(); process.waitFor(5, TimeUnit.SECONDS); }
        }
    }

    @Test public void deletingVerifiedRuntimeBeforeLoaderOpensItMakesTheShippedEntryFail() throws Exception
    {
        var files = entryFiles();
        try (var paused = new PausedEntry(files))
        {
            Files.delete(files.runtime());
            StdioPluginSupportTest.assertListing(files.directory(), "current", "entry.jar");
            var result = paused.resume(); assertRefused(files, result);
            assertEquals("EDT MCP entry: com.ditrix.edt.mcp.server.ipc.StdioBootstrap" + System.lineSeparator(), result.stderr());
        }
    }

    @Test public void cleanupPreservesVerifiedPredecessorUntilTheShippedEntryLoadsIt() throws Exception
    {
        var files = entryFiles(); byte[] stale = "obsolete runtime".getBytes(StandardCharsets.UTF_8);
        String staleName = StdioPluginSupportTest.runtimeName(stale);
        PrivatePaths.atomicWrite(files.directory().resolve(staleName), stale);
        byte[] replacement = "next runtime".getBytes(StandardCharsets.UTF_8);
        String current = StdioPluginSupportTest.runtimeName(replacement);
        try (var paused = new PausedEntry(files))
        {
            byte[] entry = Files.readAllBytes(files.entry());
            StdioPluginSupport.extractBootstrap(files.directory(), replacement, entry, Files::delete);
            StdioPluginSupport.extractBootstrap(files.directory(), replacement, entry, Files::delete);
            var result = paused.resume();
            assertEquals(result.stderr(), 0, result.exit());
            assertEquals("", result.stdout()); assertEquals("", result.stderr());
            assertEquals("runtime executed", Files.readString(files.marker()));
            StdioPluginSupportTest.assertListing(files.directory(), "current", "previous", "extract.lock",
                "entry.jar", "edt-mcp-bootstrap.jar", current, files.runtime().getFileName().toString(), "executed.marker");
        }
    }

    @Test public void stableEntryRemainsByteIdenticalToThePublishedAbiOneLauncher() throws Exception
    {
        var files = entryFiles();
        String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
            .digest(Files.readAllBytes(files.entry())));
        // edt-mcp-bootstrap.jar from the published MCP-EDT.v2.26.1.zip release.
        assertEquals("A different stable entry requires an explicit ABI migration",
            "26b2d4c1384cee32e8c5c56cf78b988b9b18a5ae79612d6558e8dbd4f92f3e6b", hash);
    }

    @Test public void stableEntryLicenseUsesReleaseLineEndings() throws Exception
    {
        var files = entryFiles();
        try (var jar = new JarFile(files.entry().toFile());
             var input = jar.getInputStream(jar.getJarEntry("META-INF/LICENSE-edt-mcp.txt")))
        {
            assertFalse("Checkout CRLF must not change the stable launcher bytes",
                new String(input.readAllBytes(), StandardCharsets.UTF_8).contains("\r"));
        }
    }

    @Test public void entryJarShipsItsCompletePrivatePathsFamilyWithoutRuntimeOrGsonClasses() throws Exception
    {
        var files = entryFiles(); var classes = new HashSet<String>(); var referenced = new HashMap<String, Set<String>>();
        try (var jar = new JarFile(files.entry().toFile()))
        {
            assertEquals(MAIN, jar.getManifest().getMainAttributes().getValue("Main-Class"));
            var entries = jar.entries();
            while (entries.hasMoreElements())
            {
                var entry = entries.nextElement();
                if (!entry.getName().endsWith(".class")) { continue; }
                assertTrue(entry.getName(), entry.getName().equals("com/ditrix/edt/mcp/server/ipc/StdioEntry.class")
                    || entry.getName().startsWith("com/ditrix/edt/mcp/server/ipc/PrivatePaths"));
                try (var input = jar.getInputStream(entry))
                {
                    byte[] bytes = input.readAllBytes();
                    assertEquals("Entry classes must target Java 17", 61, ((bytes[6] & 255) << 8) | (bytes[7] & 255));
                    // A class file stores its names as modified UTF-8, which stays ASCII for these names.
                    String text = new String(bytes, StandardCharsets.ISO_8859_1);
                    var forbidden = FORBIDDEN_ENTRY_REFERENCE.matcher(text);
                    if (forbidden.find()) { fail(entry.getName() + " must not reference " + forbidden.group()); }
                    var names = new HashSet<String>();
                    var matcher = PROJECT_CLASS_REFERENCE.matcher(text);
                    while (matcher.find()) { names.add(matcher.group() + ".class"); }
                    referenced.put(entry.getName(), names);
                    if (entry.getName().equals(PRIVATE_PATHS))
                    {
                        assertTrue("The reference scan must read the constant pool", text.contains("java/lang/ProcessHandle"));
                        assertTrue("The reference scan must see PrivatePaths' helper", names.contains(PRIVATE_PATHS_HELPER));
                    }
                }
                classes.add(entry.getName());
            }
        }
        assertEquals("Entry must carry exactly StdioEntry and the PrivatePaths family",
            Set.of(STDIO_ENTRY, PRIVATE_PATHS, PRIVATE_PATHS_HELPER), classes);
        assertTrue("The reference scan must see StdioEntry's use of PrivatePaths", referenced.get(STDIO_ENTRY).contains(PRIVATE_PATHS));
        for (var references : referenced.entrySet())
        { assertTrue(references.getKey() + " must resolve inside the entry jar: " + references.getValue(), classes.containsAll(references.getValue())); }
    }

    @Test public void builtEntryAcceptsSystemAndAdministratorsGrants() throws Exception
    {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        var files = entryFiles(); var accounts = EndpointRegistryTest.windowsAccounts();
        var view = Files.getFileAttributeView(files.runtime(), AclFileAttributeView.class);
        var entries = new ArrayList<>(view.getAcl()); var full = EnumSet.allOf(AclEntryPermission.class);
        entries.add(EndpointRegistryTest.grant(accounts.get("system"), full, false));
        entries.add(EndpointRegistryTest.grant(accounts.get("administrators"), full, false));
        view.setAcl(entries);
        var result = runEntry(files);
        assertEquals(result.stderr(), 0, result.exit());
        assertEquals("runtime executed", Files.readString(files.marker()));
        assertEquals("", result.stdout()); assertEquals("", result.stderr());
    }

    @Test public void embeddedJarContainsGeneratedSchemasAndNoPlatformClasses() throws Exception
    {
        BuiltInToolRegistrar.registerAll(McpToolRegistry.getInstance());
        JsonObject generated = null;
        try (var input = StdioBootstrap.class.getResourceAsStream("/bootstrap/edt-mcp-runtime.jar"))
        {
            assertNotNull("The plugin must ship the bootstrap inside the bundle", input);
            try (var jar = new java.util.jar.JarInputStream(input))
            {
                java.util.jar.JarEntry entry;
                while ((entry = jar.getNextJarEntry()) != null)
                {
                    assertFalse(entry.getName(), entry.getName().startsWith("org/eclipse/"));
                    assertFalse(entry.getName(), entry.getName().startsWith("org/osgi/"));
                    if (entry.getName().equals("bootstrap-catalog.json"))
                    { generated = JsonParser.parseString(new String(jar.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject(); }
                    if (entry.getName().startsWith("com/ditrix/") && entry.getName().endsWith(".class"))
                    {
                        byte[] bytes = jar.readAllBytes();
                        assertEquals("Bootstrap classes must target Java 17", 61, ((bytes[6] & 255) << 8) | (bytes[7] & 255));
                    }
                }
            }
        }
        assertNotNull(generated);
        assertEquals(GsonProvider.get().toJsonTree(McpCatalog.toolCatalog(
            McpToolRegistry.getInstance().getAllTools(), ClientCapabilities.ABSENT)), generated.get("tools"));
    }

    @Test public void everyClassTheRuntimeJarsOwnClassesNameIsInsideItOrInTheJdk() throws Exception
    {
        // A class the bridge names only in a branch no test drives - forward, receive, the attach - would fail with
        // NoClassDefFoundError in use. So the constant pools are read instead: every class they name must be in
        // the jar or in the JDK.
        Path runtime = runtimeJar(temporary.newFolder().toPath());
        Set<String> inJar = new HashSet<>();
        Map<String, byte[]> own = new TreeMap<>();
        try (var jar = new JarFile(runtime.toFile()))
        {
            for (var entries = jar.entries(); entries.hasMoreElements();)
            {
                var entry = entries.nextElement();
                if (!entry.getName().endsWith(".class")) { continue; }
                String name = entry.getName().substring(0, entry.getName().length() - ".class".length());
                inJar.add(name);
                if (name.startsWith("com/ditrix/")) { try (var input = jar.getInputStream(entry)) { own.put(name, input.readAllBytes()); } }
            }
        }
        assertTrue(own.keySet().toString(), own.containsKey("com/ditrix/edt/mcp/server/ipc/StdioBootstrap"));
        List<String> missing = new ArrayList<>();
        for (var entry : own.entrySet())
        {
            for (String named : namedClasses(entry.getValue()))
            {
                if (inJar.contains(named)) { continue; }
                try { Class.forName(named.replace('/', '.'), false, ClassLoader.getPlatformClassLoader()); }
                catch (ClassNotFoundException e) { missing.add(entry.getKey() + " -> " + named); }
            }
        }
        assertEquals("classes the runtime jar's own classes name but cannot load from it", List.of(), missing);
    }

    /**
     * The classes a class file uses through its constant pool: the owners of the fields and methods it reaches,
     * its supertypes, and every type in a descriptor. A class entry nothing refers to is left out: the Eclipse
     * compiler keeps one for the owner of each constant it inlines, and the JVM never resolves it.
     */
    private static Set<String> namedClasses(byte[] classFile) throws IOException
    {
        var input = new DataInputStream(new ByteArrayInputStream(classFile));
        input.skipBytes(8);
        int count = input.readUnsignedShort();
        String[] text = new String[count];
        int[] classNames = new int[count];
        List<Integer> used = new ArrayList<>(), descriptors = new ArrayList<>();
        for (int index = 1; index < count; index++)
        {
            int tag = input.readUnsignedByte();
            switch (tag)
            {
                case 1 -> text[index] = input.readUTF();
                case 7 -> classNames[index] = input.readUnsignedShort();
                case 9, 10, 11 -> { used.add(input.readUnsignedShort()); input.readUnsignedShort(); }
                case 12 -> { input.readUnsignedShort(); descriptors.add(input.readUnsignedShort()); }
                case 16 -> descriptors.add(input.readUnsignedShort());
                case 8, 19, 20 -> input.readUnsignedShort();
                case 15 -> { input.readUnsignedByte(); input.readUnsignedShort(); }
                case 3, 4, 17, 18 -> input.readInt();
                case 5, 6 -> { input.readLong(); index++; }
                default -> throw new IOException("Unknown constant pool tag " + tag);
            }
        }
        input.readUnsignedShort();
        input.readUnsignedShort();
        used.add(input.readUnsignedShort());
        for (int interfaces = input.readUnsignedShort(); interfaces > 0; interfaces--) { used.add(input.readUnsignedShort()); }
        // The descriptors of the class's own fields, then of its methods.
        for (int kind = 0; kind < 2; kind++)
        {
            for (int members = input.readUnsignedShort(); members > 0; members--)
            {
                input.readUnsignedShort(); input.readUnsignedShort();
                descriptors.add(input.readUnsignedShort());
                for (int attributes = input.readUnsignedShort(); attributes > 0; attributes--)
                {
                    input.readUnsignedShort();
                    input.skipBytes(input.readInt());
                }
            }
        }
        Set<String> names = new TreeSet<>();
        Pattern type = Pattern.compile("L([^;<]+);");
        for (int index : used)
        {
            String name = index == 0 ? null : text[classNames[index]];
            if (name == null) { continue; }
            if (!name.startsWith("[")) { names.add(name); continue; }
            for (var match = type.matcher(name); match.find();) { names.add(match.group(1)); }
        }
        for (int index : descriptors)
        {
            for (var match = type.matcher(text[index]); match.find();) { names.add(match.group(1)); }
        }
        return names;
    }

    @Test public void runtimeJarAloneResolvesTheProtocolClassesTheBridgeUses() throws Exception
    {
        Path runtime = runtimeJar(temporary.newFolder().toPath());
        // The bridge runs from this jar with nothing else on its class path: a class it names must be inside,
        // together with everything that class needs.
        try (var loader = new java.net.URLClassLoader(new java.net.URL[] { runtime.toUri().toURL() },
            ClassLoader.getPlatformClassLoader()))
        {
            Class<?> ids = Class.forName("com.ditrix.edt.mcp.server.protocol.WireIds", true, loader);
            assertSame("loaded from the jar, not from the test's class path", loader, ids.getClassLoader());
            assertEquals("n:7", ids.getMethod("key", Object.class).invoke(null, 7L));
            Class<?> results = Class.forName("com.ditrix.edt.mcp.server.protocol.ToolResult", true, loader);
            Object refusal = results.getMethod("error", String.class).invoke(null, "refused");
            assertTrue(String.valueOf(results.getMethod("toJson").invoke(refusal)).contains("refused"));

            // The bridge itself, driven the way its reader drives it: the refusal of a tool call goes through
            // the shared result builder, and a cancellation is recognised by a name that lives in a class the
            // jar does not carry - it must have been compiled in, not looked up.
            Class<?> bridge = Class.forName("com.ditrix.edt.mcp.server.ipc.StdioBootstrap", true, loader);
            Object noId = Class.forName("com.google.gson.JsonNull", true, loader).getField("INSTANCE").get(null);
            String refused = (String)Class.forName("com.ditrix.edt.mcp.server.protocol.jsonrpc.JsonRpcResponse", true, loader)
                .getMethod("toolRefusal", Object.class, String.class).invoke(null, noId, "refused");
            assertEquals("{\"jsonrpc\":\"2.0\",\"id\":null,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"refused\"}],"
                + "\"isError\":true}}", refused);
            Class<?> registries = Class.forName("com.ditrix.edt.mcp.server.ipc.StdioBootstrap$RegistryProvider", true, loader);
            Class<?> starter = Class.forName("com.ditrix.edt.mcp.server.ipc.StartupCoordinator$Starter", true, loader);
            java.lang.reflect.InvocationHandler unused = (proxy, method, arguments) -> {
                throw new IllegalStateException("no EDT in this test");
            };
            Object catalog = Class.forName("com.google.gson.JsonParser", true, loader)
                .getMethod("parseString", String.class)
                .invoke(null, "{\"versions\":[],\"initialize\":{},\"tools\":{\"tools\":[]}}");
            var written = new ByteArrayOutputStream();
            Object instance = bridge.getConstructor(registries, starter, OutputStream.class,
                Class.forName("com.google.gson.JsonObject", true, loader)).newInstance(
                    java.lang.reflect.Proxy.newProxyInstance(loader, new Class<?>[] { registries }, unused),
                    java.lang.reflect.Proxy.newProxyInstance(loader, new Class<?>[] { starter }, unused), written, catalog);
            var accept = bridge.getMethod("accept", String.class);
            accept.invoke(instance, com.ditrix.edt.mcp.server.TestFrames.cancellation("7"));
            accept.invoke(instance, com.ditrix.edt.mcp.server.TestFrames.ping("8"));
            // The cold tool list asks the client's capabilities, through the class the server itself uses.
            accept.invoke(instance, com.ditrix.edt.mcp.server.TestFrames.initialize("1"));
            accept.invoke(instance, com.ditrix.edt.mcp.server.TestFrames.initialized());
            accept.invoke(instance, com.ditrix.edt.mcp.server.TestFrames.toolsList("3"));
            assertTrue(written.toString(StandardCharsets.UTF_8), written.toString(StandardCharsets.UTF_8).contains("\"id\":3,\"result\""));
            assertTrue(written.toString(StandardCharsets.UTF_8), written.toString(StandardCharsets.UTF_8).contains("\"id\":8"));
            bridge.getMethod("close").invoke(instance);
        }
    }
}
