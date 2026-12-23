/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouterTestAccess.description;
import static com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouterTestAccess.type;
import static com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouterTestAccess.typeSet;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.BasicEList;
import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmCrossReference;
import com._1c.g5.v8.bm.core.IBmEngine;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.mcore.TypeSet;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.EventSubscription;
import com._1c.g5.v8.dt.metadata.mdclass.InformationRegister;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdtype.CatalogTypes;
import com._1c.g5.v8.dt.metadata.mdtype.InformationRegisterTypes;
import com._1c.g5.v8.dt.metadata.mdtype.MdManagerType;
import com._1c.g5.v8.dt.metadata.mdtype.MdObjectType;
import com._1c.g5.v8.dt.metadata.mdtype.MdRecordSetType;
import com._1c.g5.v8.dt.metadata.mdtype.MdTypeFactory;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceService.ReferenceCollector;

/**
 * find_references lists the event subscriptions whose source covers the object by a type set, apart from the
 * references. A type set's own types stand in for EDT's index of the project's types, which is not there headless.
 */
public class TypeSetSubscriptionsTest
{
    private static final String FQN = "Catalog.Products"; //$NON-NLS-1$
    private static final String HANDLER = "CommonModule.Handlers.Run"; //$NON-NLS-1$

    private final Type object = type("CatalogObject.Products"); //$NON-NLS-1$
    private final Type manager = type("CatalogManager.Products"); //$NON-NLS-1$
    private final Catalog products = catalog("Products", object, manager); //$NON-NLS-1$

    @Test
    public void aKindWideSourceIsListedWithItsHandlerAndIsNotCounted()
    {
        EventSubscription all = subscription("OnAnyWrite", HANDLER, //$NON-NLS-1$
            covering("CatalogObject", object, type("CatalogObject.Units"))); //$NON-NLS-1$ //$NON-NLS-2$

        String report = report(products, plenty(), all);

        assertTrue(report, report.contains("**Total references found:** 0\n")); //$NON-NLS-1$
        assertTrue(report, report.contains("### Event subscriptions that cover this object by a type set\n")); //$NON-NLS-1$
        assertTrue(report, report.contains("Only subscriptions of project Shop are checked.")); //$NON-NLS-1$
        assertTrue(report, report.endsWith("- EventSubscription.OnAnyWrite - source CatalogObject - event BeforeWrite" //$NON-NLS-1$
            + " - handler CommonModule.Handlers.Run\n")); //$NON-NLS-1$
        assertFalse(report, report.contains("**List incomplete:**")); //$NON-NLS-1$
    }

    @Test
    public void aRussianObjectNameIsCovered()
    {
        Type russian = type("CatalogObject.Товары"); //$NON-NLS-1$
        Catalog goods = catalog("Товары", russian, type("CatalogManager.Товары")); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(List.of("ПриЗаписи"), names(goods, //$NON-NLS-1$
            subscription("ПриЗаписи", HANDLER, covering("CatalogObject", russian)))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A source that names the object is an ordinary reference, also when the same source covers its kind. */
    @Test
    public void aSourceThatNamesTheObjectIsNotListed()
    {
        assertEquals(List.of(), names(products,
            subscription("Named", HANDLER, type("CatalogObject.Products")), //$NON-NLS-1$ //$NON-NLS-2$
            subscription("NamedFirst", HANDLER, type("CatalogObject.Products"), covering("CatalogObject", object)), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            subscription("NamedLast", HANDLER, covering("CatalogObject", object), type("CatalogObject.Products")))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** Manager and object sets are different sets of the same kind; the row names the ones that match. */
    @Test
    public void managersAndObjectsAreMatchedApart()
    {
        Catalog objectOnly = catalog("Units", type("CatalogObject.Units"), null); //$NON-NLS-1$ //$NON-NLS-2$
        TypeSet objects = covering("CatalogObject", object, type("CatalogObject.Units")); //$NON-NLS-1$ //$NON-NLS-2$
        TypeSet managers = covering("CatalogManager", manager); //$NON-NLS-1$
        EventSubscription both = subscription("Both", HANDLER, objects, managers, //$NON-NLS-1$
            covering("DocumentObject", type("DocumentObject.Order"))); //$NON-NLS-1$ //$NON-NLS-2$

        TypeSetSubscriptions.Result result =
            TypeSetSubscriptions.covering(products, List.of(both), () -> true);

        assertEquals(List.of("CatalogObject", "CatalogManager"), result.subscriptions().get(0).typeSets()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(List.of(),
            names(objectOnly, subscription("Managers", HANDLER, covering("CatalogManager", manager)))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aRecordSetSetCoversTheRegister()
    {
        Type recordSet = type("InformationRegisterRecordSet.Prices"); //$NON-NLS-1$
        InformationRegister prices = MdClassFactory.eINSTANCE.createInformationRegister();
        prices.setName("Prices"); //$NON-NLS-1$
        InformationRegisterTypes types = MdTypeFactory.eINSTANCE.createInformationRegisterTypes();
        MdRecordSetType slot = MdTypeFactory.eINSTANCE.createMdRecordSetType();
        slot.setType(recordSet);
        types.setRecordSetType(slot);
        prices.setProducedTypes(types);

        assertEquals(List.of("OnRecords"), names(prices, //$NON-NLS-1$
            subscription("OnRecords", HANDLER, covering("InformationRegisterRecordSet", recordSet)), //$NON-NLS-1$ //$NON-NLS-2$
            subscription("OnCatalogs", HANDLER, covering("CatalogObject", object)))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Membership comes from EDT's expansion of the set, not from its name. */
    @Test
    public void aSetIsListedOnlyWhenItsTypesHoldTheObject()
    {
        assertEquals(List.of("OnWritable"), names(products, //$NON-NLS-1$
            subscription("OnWritable", HANDLER, covering("DefinedType.Writable", object)), //$NON-NLS-1$ //$NON-NLS-2$
            subscription("OnOther", HANDLER, covering("DefinedType.Other", type("CatalogObject.Units"))), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            subscription("OnEmptyKind", HANDLER, typeSet("CatalogObject")))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void rowsAreSortedAndAnUnsetHandlerIsNamed()
    {
        String report = report(products, plenty(),
            subscription("Second", null, covering("CatalogObject", object)), //$NON-NLS-1$ //$NON-NLS-2$
            subscription("First", HANDLER, covering("CatalogObject", object))); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(report, report.indexOf("EventSubscription.First") < report.indexOf("EventSubscription.Second")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(report, report.contains("EventSubscription.Second - source CatalogObject - event BeforeWrite" //$NON-NLS-1$
            + " - handler (not set)\n")); //$NON-NLS-1$
    }

    @Test
    public void aSpentBudgetSaysTheListIsIncomplete()
    {
        AtomicInteger asked = new AtomicInteger();

        TypeSetSubscriptions.Result result = TypeSetSubscriptions.covering(products,
            List.of(subscription("First", HANDLER, covering("CatalogObject", object)), //$NON-NLS-1$ //$NON-NLS-2$
                subscription("Unseen", HANDLER, covering("CatalogObject", object))), //$NON-NLS-1$ //$NON-NLS-2$
            () -> asked.incrementAndGet() == 1);

        assertEquals(1, result.subscriptions().size());
        assertFalse(result.complete());
        String section = MetadataReferenceService.typeSetSubscriptionsSection(result, "Shop"); //$NON-NLS-1$
        assertTrue(section, section.contains("**List incomplete:**")); //$NON-NLS-1$
        assertTrue(section, section.contains("EventSubscription.First")); //$NON-NLS-1$
    }

    @Test
    public void anUnreadableSourceDoesNotReadAsNoSubscriptions()
    {
        EventSubscription broken = mock(EventSubscription.class);
        when(broken.getSource()).thenThrow(new IllegalStateException("not computed")); //$NON-NLS-1$

        TypeSetSubscriptions.Result result = TypeSetSubscriptions.covering(products, List.of(broken), () -> true);

        assertFalse(result.complete());
        assertTrue(MetadataReferenceService.typeSetSubscriptionsSection(result, "Shop") //$NON-NLS-1$
            .contains("**List incomplete:**")); //$NON-NLS-1$
    }

    /** The limit bounds references; the subscriptions are not references. */
    @Test
    public void aSearchStoppedByTheLimitStillListsTheSubscriptions()
    {
        String report = report(products, ReferenceSearchBound.of(1, 1000, () -> 0L),
            subscription("OnAnyWrite", HANDLER, covering("CatalogObject", object))); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue(report, report.contains("**Search stopped early:**")); //$NON-NLS-1$
        assertTrue(report, report.contains("EventSubscription.OnAnyWrite - source CatalogObject")); //$NON-NLS-1$
    }

    /** A code-only search looks at no subscription and says so. */
    @Test
    public void aCodeOnlySearchListsNoSubscriptions()
    {
        String report = report(products, plenty(), MetadataReferenceService.Scope.CODE,
            subscription("OnAnyWrite", HANDLER, covering("CatalogObject", object))); //$NON-NLS-1$ //$NON-NLS-2$

        assertFalse(report, report.contains("OnAnyWrite")); //$NON-NLS-1$
        assertTrue(report, report.contains("event subscriptions were not searched")); //$NON-NLS-1$
    }

    @Test
    public void noCoveringSubscriptionAddsNoSection()
    {
        String report = report(products, plenty(),
            subscription("OnDocuments", HANDLER, covering("DocumentObject", type("DocumentObject.Order"))), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            subscription("NoSource", HANDLER)); //$NON-NLS-1$

        assertFalse(report, report.contains("type set")); //$NON-NLS-1$
    }

    // ================================ fixtures ================================

    private static ReferenceSearchBound plenty()
    {
        AtomicLong clock = new AtomicLong();
        return ReferenceSearchBound.of(100, 1000, clock::get);
    }

    private static List<String> names(MdObject target, EventSubscription... subscriptions)
    {
        TypeSetSubscriptions.Result result =
            TypeSetSubscriptions.covering(target, List.of(subscriptions), () -> true);
        assertTrue(result.complete());
        return result.subscriptions().stream().map(TypeSetSubscriptions.Covering::name).toList();
    }

    /** Runs the production collection; a limit of 1 meets two back references. */
    private static String report(Catalog target, ReferenceSearchBound bound, EventSubscription... subscriptions)
    {
        return report(target, bound, MetadataReferenceService.Scope.ALL, subscriptions);
    }

    private static String report(Catalog target, ReferenceSearchBound bound, MetadataReferenceService.Scope scope,
        EventSubscription... subscriptions)
    {
        Configuration config = mock(Configuration.class);
        when(config.getEventSubscriptions()).thenReturn(new BasicEList<>(List.of(subscriptions)));
        IBmEngine engine = mock(IBmEngine.class);
        List<IBmCrossReference> back = bound.limit() == 1 ? List.of(backReference("One"), backReference("Two")) //$NON-NLS-1$ //$NON-NLS-2$
            : List.of();
        when(engine.getBackReferences((IBmObject)target)).thenReturn(back);
        IBmModel model = mock(IBmModel.class);
        when(model.getEngine()).thenReturn(engine);
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("Shop"); //$NON-NLS-1$
        ReferenceCollector collector =
            new ReferenceCollector(project, model, (IBmObject)target, bound.limit(), bound, config);
        collector.bslFromBase = true;
        collector.scope = scope;
        collector.collect(() -> null, any -> null);
        return MetadataReferenceService.formatOutput(FQN, collector);
    }

    private static IBmCrossReference backReference(String name)
    {
        IBmObject source = mock(IBmObject.class);
        when(source.eClass()).thenReturn(MdClassPackage.Literals.SUBSYSTEM);
        when(source.bmIsTop()).thenReturn(true);
        when(source.bmGetFqn()).thenReturn("Subsystem." + name); //$NON-NLS-1$
        IBmCrossReference reference = mock(IBmCrossReference.class);
        when(reference.getObject()).thenReturn(source);
        return reference;
    }

    private static Catalog catalog(String name, Type objectType, Type managerType)
    {
        Catalog catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setName(name);
        CatalogTypes types = MdTypeFactory.eINSTANCE.createCatalogTypes();
        MdObjectType objectSlot = MdTypeFactory.eINSTANCE.createMdObjectType();
        objectSlot.setType(objectType);
        types.setObjectType(objectSlot);
        if (managerType != null)
        {
            MdManagerType managerSlot = MdTypeFactory.eINSTANCE.createMdManagerType();
            managerSlot.setType(managerType);
            types.setManagerType(managerSlot);
        }
        catalog.setProducedTypes(types);
        return catalog;
    }

    private static TypeSet covering(String name, Type... types)
    {
        TypeSet set = typeSet(name);
        set.getTypes().addAll(List.of(types));
        return set;
    }

    private static EventSubscription subscription(String name, String handler, TypeItem... sources)
    {
        EventSubscription subscription = MdClassFactory.eINSTANCE.createEventSubscription();
        subscription.setName(name);
        TypeDescription source = description(sources);
        subscription.setSource(source);
        subscription.setEvent("BeforeWrite"); //$NON-NLS-1$
        subscription.setHandler(handler);
        return subscription;
    }
}
