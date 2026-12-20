/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.Template;

/**
 * Template address resolution of {@link TemplateScreenshotHelper} (issue #1134): the same shared
 * resolver as template_content, so external-objects templates resolve like configuration ones.
 */
public class TemplateScreenshotResolutionTest
{
    private static final MdClassFactory FACTORY = MdClassFactory.eINSTANCE;

    private static Template template(String name)
    {
        Template template = FACTORY.createTemplate();
        template.setName(name);
        return template;
    }

    @Test
    public void testExternalProcessorTemplateResolvesInBothDialects()
    {
        var processor = FACTORY.createExternalDataProcessor();
        processor.setName("ExtProc"); //$NON-NLS-1$
        Template body = template("Body"); //$NON-NLS-1$
        processor.getTemplates().add(body);
        MetadataScope scope = MetadataScopeTestFixtures.externalObjects(processor);

        assertSame(body, TemplateScreenshotHelper.resolveOnce(scope, "ExternalDataProcessor.ExtProc.Template.Body")); //$NON-NLS-1$
        assertSame(body, TemplateScreenshotHelper.resolveOnce(scope, "ВнешняяОбработка.ExtProc.Макет.Body")); //$NON-NLS-1$
    }

    @Test
    public void testExternalReportTemplateResolvesInBothDialects()
    {
        var report = FACTORY.createExternalReport();
        report.setName("ExtReport"); //$NON-NLS-1$
        Template body = template("Layout"); //$NON-NLS-1$
        report.getTemplates().add(body);
        MetadataScope scope = MetadataScopeTestFixtures.externalObjects(report);

        assertSame(body, TemplateScreenshotHelper.resolveOnce(scope, "ExternalReport.ExtReport.Template.Layout")); //$NON-NLS-1$
        assertSame(body, TemplateScreenshotHelper.resolveOnce(scope, "ВнешнийОтчет.ExtReport.Макет.Layout")); //$NON-NLS-1$
    }

    @Test
    public void testUnknownExternalTemplateIsNotResolved()
    {
        var processor = FACTORY.createExternalDataProcessor();
        processor.setName("ExtProc"); //$NON-NLS-1$
        processor.getTemplates().add(template("Body")); //$NON-NLS-1$
        MetadataScope scope = MetadataScopeTestFixtures.externalObjects(processor);

        assertNull(TemplateScreenshotHelper.resolveOnce(scope, "ExternalDataProcessor.ExtProc.Template.Nope")); //$NON-NLS-1$
        assertNull(TemplateScreenshotHelper.resolveOnce(scope, "ExternalDataProcessor.Other.Template.Body")); //$NON-NLS-1$
    }

    @Test
    public void testConfigurationTemplatesStillResolve()
    {
        var config = FACTORY.createConfiguration();
        var common = FACTORY.createCommonTemplate();
        common.setName("PrintForm"); //$NON-NLS-1$
        config.getCommonTemplates().add(common);
        var catalog = FACTORY.createCatalog();
        catalog.setName("Products"); //$NON-NLS-1$
        Template label = template("Label"); //$NON-NLS-1$
        catalog.getTemplates().add(label);
        config.getCatalogs().add(catalog);
        MetadataScope scope = MetadataScope.ofConfiguration(config);

        assertSame(common, TemplateScreenshotHelper.resolveOnce(scope, "CommonTemplate.PrintForm")); //$NON-NLS-1$
        assertSame(common, TemplateScreenshotHelper.resolveOnce(scope, "ОбщийМакет.PrintForm")); //$NON-NLS-1$
        assertSame(label, TemplateScreenshotHelper.resolveOnce(scope, "Catalog.Products.Template.Label")); //$NON-NLS-1$
        assertSame(label, TemplateScreenshotHelper.resolveOnce(scope, "Справочник.Products.Макет.Label")); //$NON-NLS-1$
        assertNull(TemplateScreenshotHelper.resolveOnce(scope, "CommonTemplate.Nope")); //$NON-NLS-1$
    }

    @Test
    public void testCyrillicNamesResolveByProgrammaticNameFromEitherToken()
    {
        var config = FACTORY.createConfiguration();
        var catalog = FACTORY.createCatalog();
        catalog.setName("Товары"); //$NON-NLS-1$
        Template label = template("Этикетка"); //$NON-NLS-1$
        catalog.getTemplates().add(label);
        config.getCatalogs().add(catalog);
        var common = FACTORY.createCommonTemplate();
        common.setName("Счет"); //$NON-NLS-1$
        config.getCommonTemplates().add(common);
        MetadataScope scope = MetadataScope.ofConfiguration(config);

        assertSame(label, TemplateScreenshotHelper.resolveOnce(scope, "Catalog.Товары.Template.Этикетка")); //$NON-NLS-1$
        assertSame(label, TemplateScreenshotHelper.resolveOnce(scope, "Справочник.Товары.Макет.Этикетка")); //$NON-NLS-1$
        assertSame(common, TemplateScreenshotHelper.resolveOnce(scope, "ОбщийМакет.Счет")); //$NON-NLS-1$
        assertNull("a synonym is not a Name", //$NON-NLS-1$
            TemplateScreenshotHelper.resolveOnce(scope, "Catalog.Goods.Template.Этикетка")); //$NON-NLS-1$
    }

    @Test
    public void testYoFallbackResolvesTemplateWithOtherLetter()
    {
        var common = FACTORY.createCommonTemplate();
        common.setName("Печать\u0435"); //$NON-NLS-1$
        var config = FACTORY.createConfiguration();
        config.getCommonTemplates().add(common);
        MetadataScope scope = MetadataScope.ofConfiguration(config);

        assertSame(common, TemplateScreenshotHelper.resolveOnce(scope, "CommonTemplate.Печать\u0451")); //$NON-NLS-1$
    }

    @Test
    public void testRetryReturnsLastErrorWhenEveryAttemptFails()
    {
        MetadataScope scope = MetadataScopeTestFixtures.failingExternalObjects();
        AtomicInteger pauses = new AtomicInteger();

        TemplateScreenshotHelper.Resolution resolution = TemplateScreenshotHelper.resolveWithRetry(
            () -> TemplateScreenshotHelper
                .describe(TemplateScreenshotHelper.resolveOnce(scope, "ExternalDataProcessor.ExtProc.Template.Body")), //$NON-NLS-1$
            3, pauses::incrementAndGet);

        assertNull(resolution.ref());
        assertNotNull(resolution.error());
        assertEquals(3, pauses.get());
        assertFalse(resolution.error().isEmpty());
    }

    @Test
    public void testRetryReportsNotFoundWhenNothingFailed()
    {
        var config = FACTORY.createConfiguration();
        MetadataScope scope = MetadataScope.ofConfiguration(config);

        TemplateScreenshotHelper.Resolution resolution = TemplateScreenshotHelper.resolveWithRetry(
            () -> TemplateScreenshotHelper.describe(TemplateScreenshotHelper.resolveOnce(scope, "CommonTemplate.Nope")), //$NON-NLS-1$
            2, () -> {
            });

        assertNull(resolution.ref());
        assertNull(resolution.error());
    }

    @Test
    public void testRetryRecoversAfterTransientFailure()
    {
        AtomicInteger calls = new AtomicInteger();
        TemplateScreenshotHelper.Resolution resolution = TemplateScreenshotHelper.resolveWithRetry(() -> {
            if (calls.incrementAndGet() < 3)
            {
                throw new IllegalStateException("starting"); //$NON-NLS-1$
            }
            return new TemplateScreenshotHelper.TemplateRef(7L, true, "Template"); //$NON-NLS-1$
        }, 5, () -> {
        });

        assertEquals(7L, resolution.ref().bmId());
        assertNull(resolution.error());
    }
}
