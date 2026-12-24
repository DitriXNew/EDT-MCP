/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.hierarchy;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import com._1c.g5.v8.dt.bsl.model.BslFactory;
import com._1c.g5.v8.dt.bsl.model.Invocation;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.SimpleStatement;
import com._1c.g5.v8.dt.bsl.model.Statement;

/** The loop / try / except marks of a call site, read from its enclosing statements. */
public class CallContextTest
{
    private static final BslFactory F = BslFactory.eINSTANCE;

    /** A statement {@code Calc.Add()} whose invocation is returned. */
    private static Invocation call(Statement[] holder)
    {
        Invocation invocation = F.createInvocation();
        SimpleStatement statement = F.createSimpleStatement();
        statement.setLeft(invocation);
        holder[0] = statement;
        return invocation;
    }

    private static Method method(Statement statement)
    {
        Method method = F.createProcedure();
        method.getStatements().add(statement);
        return method;
    }

    @Test
    public void aCallWithNoEnclosingBlockHasNoMark()
    {
        Statement[] s = new Statement[1];
        Invocation invocation = call(s);
        method(s[0]);
        assertEquals("-", CallContext.of(invocation)); //$NON-NLS-1$
    }

    @Test
    public void aCallInAForEachBodyIsInALoop()
    {
        Statement[] s = new Statement[1];
        Invocation invocation = call(s);
        var loop = F.createForEachStatement();
        loop.getStatements().add(s[0]);
        method(loop);
        assertEquals("loop", CallContext.of(invocation)); //$NON-NLS-1$
    }

    @Test
    public void aCallInAWhileConditionIsInALoop()
    {
        Invocation condition = F.createInvocation();
        var loop = F.createWhileStatement();
        loop.setPredicate(condition);
        method(loop);
        assertEquals("loop", CallContext.of(condition)); //$NON-NLS-1$
    }

    @Test
    public void aCallInAForEachHeaderRunsOnceAndIsNotInALoop()
    {
        Invocation collection = F.createInvocation();
        var loop = F.createForEachStatement();
        loop.setCollection(collection);
        method(loop);
        assertEquals("-", CallContext.of(collection)); //$NON-NLS-1$
    }

    @Test
    public void tryAndExceptBlocksAreTold()
    {
        Statement[] inTry = new Statement[1];
        Invocation tried = call(inTry);
        Statement[] inExcept = new Statement[1];
        Invocation handled = call(inExcept);
        var block = F.createTryExceptStatement();
        block.getTryStatements().add(inTry[0]);
        block.getExceptStatements().add(inExcept[0]);
        method(block);
        assertEquals("try", CallContext.of(tried)); //$NON-NLS-1$
        assertEquals("except", CallContext.of(handled)); //$NON-NLS-1$
    }

    @Test
    public void nestedMarksAreListedInAFixedOrder()
    {
        Statement[] s = new Statement[1];
        Invocation invocation = call(s);
        var block = F.createTryExceptStatement();
        block.getTryStatements().add(s[0]);
        var loop = F.createWhileStatement();
        loop.getStatements().add(block);
        method(loop);
        assertEquals("loop, try", CallContext.of(invocation)); //$NON-NLS-1$
    }
}
