// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.emf.common.util.BasicEList;

import com._1c.g5.v8.dt.debug.core.model.IBslStackFrame;
import com._1c.g5.v8.dt.debug.core.model.IBslVariable;
import com._1c.g5.v8.dt.debug.core.model.IBslVariableFactory;
import com._1c.g5.v8.dt.debug.core.model.IRuntimeDebugClientTarget;
import com._1c.g5.v8.dt.debug.core.model.evaluation.IEvaluationEngine;
import com._1c.g5.v8.dt.debug.core.model.evaluation.IEvaluationListener;
import com._1c.g5.v8.dt.debug.core.model.evaluation.IEvaluationResult;
import com._1c.g5.v8.dt.debug.core.model.values.BslValuePath;
import com._1c.g5.v8.dt.debug.core.model.values.IBslValue;
import com._1c.g5.v8.dt.debug.model.calculations.ContextPropertyData;
import com._1c.g5.v8.dt.debug.model.calculations.CalculationResultBaseData;
import com._1c.g5.v8.dt.debug.model.calculations.CalculationResultContextPropertyInfo;
import com._1c.g5.v8.dt.debug.model.calculations.CalculationResultObjData;

/** A suspended BSL frame whose debugger answers with the given variables, or never. */
public final class DebugFrameFixture
{
    public final IBslStackFrame frame = mock(IBslStackFrame.class);

    private final IBslVariableFactory factory = mock(IBslVariableFactory.class);

    private volatile IBslVariable[] locals;

    private final CountDownLatch asked = new CountDownLatch(1);

    /** @param locals what the debugger answers; {@code null} for one that does not answer */
    public DebugFrameFixture(IBslVariable... locals) throws Exception
    {
        IEvaluationEngine engine = mock(IEvaluationEngine.class);
        IRuntimeDebugClientTarget target = mock(IRuntimeDebugClientTarget.class);
        when(frame.isEnabled()).thenReturn(true);
        when(frame.getDebugTarget()).thenReturn(target);
        when(target.getEvaluationEngine()).thenReturn(engine);
        when(target.getVariablesFactory()).thenReturn(factory);
        answerWith(locals);
        doAnswer(call -> {
            asked.countDown();
            if (this.locals != null)
            {
                IEvaluationResult answer = evaluated(this.locals);
                call.<IEvaluationListener>getArgument(1).evaluationComplete(answer);
            }
            return null;
        }).when(engine).evaluateVariables(any(), any());
    }

    /** Returns once the debugger was asked for the locals. */
    public void awaitAsked() throws InterruptedException
    {
        assertTrue("the debugger must be asked", asked.await(60, TimeUnit.SECONDS)); //$NON-NLS-1$
    }

    /** Replaces what the debugger answers from now on. */
    public void answerWith(IBslVariable... variables)
    {
        locals = variables;
    }

    private IEvaluationResult evaluated(IBslVariable[] variables)
    {
        BasicEList<CalculationResultContextPropertyInfo> rows = new BasicEList<>();
        for (IBslVariable variable : variables)
        {
            String name = variable.getName();
            ContextPropertyData property = mock(ContextPropertyData.class);
            when(property.getPropName()).thenReturn(name);
            CalculationResultContextPropertyInfo row = mock(CalculationResultContextPropertyInfo.class);
            when(row.getPropInfo()).thenReturn(property);
            when(factory.createVariable(any(), same(property), any(), any(), any(), any())).thenReturn(variable);
            rows.add(row);
        }
        CalculationResultObjData data = mock(CalculationResultObjData.class);
        when(data.getValueOfContextPropInfo()).thenReturn(rows);
        CalculationResultBaseData result = mock(CalculationResultBaseData.class);
        when(result.getCalculationResult()).thenReturn(data);
        IEvaluationResult answer = mock(IEvaluationResult.class);
        when(answer.isSuccess()).thenReturn(true);
        when(answer.getResult()).thenReturn(result);
        return answer;
    }

    /** A variable as EDT creates it: its value is known, its members are not loaded. */
    public static IBslVariable variable(String name)
    {
        IBslValue value = mock(IBslValue.class);
        when(value.getPath()).thenReturn(new BslValuePath(name));
        IBslVariable variable = mock(IBslVariable.class);
        when(variable.getName()).thenReturn(name);
        when(variable.getValue()).thenReturn(value);
        return variable;
    }
}
