/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.Test;
import org.osgi.framework.Bundle;

import com.ditrix.edt.mcp.server.tools.WorkmateToolTest;

import com.ditrix.edt.mcp.server.utils.WorkmateGateway.GatewayException;

public class WorkmateRegistryTest
{
    @Test public void sessionIdUsesPublicContractOfHiddenImplementation()
    {
        var hidden = WorkmateToolTest.hiddenSession();
        assertEquals("generated", WorkmateSessions.readSessionId(WorkmateToolTest.Session.class, hidden));
    }

    public static class Legacy
    {
        public void callTools() {}
    }

    public interface Token
    {
        Boolean isCanceled();
    }

    public static class Function
    {
        public String name;
        public String arguments;
    }

    public static class Call
    {
        public String id;
        public String type;
        public Function function;
    }

    public static class Registry
    {
        Call received;

        public CompletableFuture<Result> callTools(java.util.ArrayList<Call> calls, Token token)
        {
            assertFalse(token.isCanceled());
            assertEquals(1, calls.size());
            received = calls.get(0);
            Result answer = new Result();
            answer.messages.get(0).status = "ok";
            answer.messages.get(0).content = "opaque text";
            return CompletableFuture.completedFuture(answer);
        }

        public CompletableFuture<?> getSpecifications()
        {
            return CompletableFuture.completedFuture(List.of(Map.of("function",
                Map.of("name", "Read", "description", "file", "parameters", Map.of("type", "object")))));
        }
    }

    private static WorkmateToolCall.Registry fake(Object source) throws Exception
    {
        Bundle bundle = (Bundle)java.lang.reflect.Proxy.newProxyInstance(Bundle.class.getClassLoader(),
            new Class<?>[] {Bundle.class}, (proxy, method, args) -> switch ((String)args[0])
            {
                case "com.e1c.edt.ai.assistent.model.McpToolCall" -> Call.class;
                case "com.e1c.edt.ai.assistent.model.McpToolCallFunctionCall" -> Function.class;
                default -> throw new ClassNotFoundException();
            });
        var method = source instanceof Legacy ? Legacy.class.getMethod("callTools")
            : Registry.class.getMethod("callTools", java.util.ArrayList.class, Token.class);
        return new WorkmateToolCall.Registry(bundle, java.util.ArrayList.class, Token.class, method, source);
    }

    @Test public void callBuildsOneUnprefixedFunctionAndRespectsCancellation() throws Exception
    {
        Registry source = new Registry();
        var registry = fake(source);
        String arguments = "{\"file_path\":\"folder\",\"items\":[false,null,3]}";
        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(1);
        assertEquals("opaque text", registry.call("Read", arguments, deadline, ignored -> {}));
        assertEquals("function", source.received.type);
        assertEquals("Read", source.received.function.name);
        assertEquals(arguments, source.received.function.arguments);
        source.received = null;
        Thread.currentThread().interrupt();
        try
        {
            registry.call("Write", arguments, deadline, ignored -> {});
            fail("Cancelled before invocation");
        }
        catch (GatewayException e)
        {
            assertNull(source.received);
            assertEquals(WorkmateGateway.FailureKind.CALL_FAILED, e.getKind());
        }
        finally
        {
            Thread.interrupted();
        }
    }

    @Test public void discoversSpecificationsThroughFuture() throws Exception
    {
        var specs = WorkmateToolCall.specifications(fake(new Registry()));
        assertEquals(List.of(new WorkmateGateway.Specification("Read", "file", "{\"type\":\"object\"}")), specs);
    }

    @Test public void oldRegistryLacksDiscovery() throws Exception
    {
        try
        {
            WorkmateToolCall.specifications(fake(new Legacy()));
            fail("Missing getSpecifications must refuse discovery");
        }
        catch (GatewayException e)
        {
            assertEquals(WorkmateGateway.FailureKind.INCOMPATIBLE, e.getKind());
            assertTrue(e.getDetail().contains("getSpecifications"));
        }
    }

    public static class Message
    {
        public String status = "error";
        public String content = "Workmate refused this call";
    }

    public static class Result
    {
        public List<Message> messages = List.of(new Message());
    }

    @Test public void completedFailureRetainsWorkmateMessage() throws Exception
    {
        try
        {
            WorkmateToolResult.readToolResult(CompletableFuture.completedFuture(new Result()),
                System.nanoTime() + TimeUnit.MINUTES.toNanos(1), new AtomicBoolean(), "Read", ignored -> {});
            fail("Workmate status was ignored");
        }
        catch (GatewayException failure)
        {
            assertEquals("Workmate refused this call", failure.getDetail());
        }
    }
}
