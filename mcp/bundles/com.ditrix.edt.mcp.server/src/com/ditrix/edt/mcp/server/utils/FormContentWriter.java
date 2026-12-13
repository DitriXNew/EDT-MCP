/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.Collections;
import java.util.List;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;

import com._1c.g5.v8.dt.core.model.IModelObjectFactory;
import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.platform.version.Version;

/** Builds the editable content model and initializes the designer's predefined command bar. */
public final class FormContentWriter
{
    private FormContentWriter()
    {
    }

    private static final String ECLASS_FORM_COMMAND_INTERFACE_ITEMS = "FormCommandInterfaceItems"; //$NON-NLS-1$
    private static final String ECLASS_FORM_COMMAND_INTERFACE = "FormCommandInterface"; //$NON-NLS-1$
    /** The {@code Auto} enum literal/name ({@code FormChildrenGroup.AUTO}, {@code ShowTitle851.AUTO}). */
    private static final String LITERAL_AUTO = "Auto"; //$NON-NLS-1$
    /** {@code FormChildrenGroup.VERTICAL} - the designer default children grouping before 8.5.1. */
    private static final String LITERAL_VERTICAL = "Vertical"; //$NON-NLS-1$
    private static final String FEATURE_COMMAND_BAR = "commandBar"; //$NON-NLS-1$
    private static final String FEATURE_NAVIGATION_PANEL = "navigationPanel"; //$NON-NLS-1$
    private static final String FEATURE_COMMAND_INTERFACE = "commandInterface"; //$NON-NLS-1$

    /**
     * Re-asserts the predefined command bar's {@code id = -1} sentinel on a top-level form's content,
     * after the caller's {@code fillDefaultReferences} has reset it. A no-op when the form has no
     * content or no command bar. See {@link FormContentWriter#enforceAutoCommandBarIdSentinel} (issue #189).
     *
     * @param commonForm the top-level form object
     */
    public static void enforceContentFormCommandBarId(BasicForm commonForm)
    {
        Object content = commonForm.eGet(MdClassPackage.Literals.BASIC_FORM__FORM);
        if (content instanceof EObject)
        {
            enforceAutoCommandBarIdSentinel((EObject)content);
        }
    }

    /**
     * Builds the content {@code Form} with EDT's default structure. Prefers the FORM model factory
     * ({@code FormObjectFactory}) - {@code create(Form, owner, version)} produces exactly what the
     * "New form" wizard builds (predefined {@code autoCommandBar}, command interface, form flags).
     * Falls back to a bare EFactory create when the factory is absent. In both cases the
     * render-critical {@code autoCommandBar} and the standard form-level defaults are applied
     * explicitly afterwards (filling only what the factory left unset), so the form renders whether
     * or not the factory ran.
     * <p>
     * Fully reflective: the {@code Form} EClass is reached through {@link #contentFormEClass()} (the
     * EMF package registry, by nsURI), so no compile-time dependency on
     * {@code com._1c.g5.v8.dt.form.model} is needed. Package-visible for the headless unit test.
     * <p>
     * This overload leaves the form EMPTY (no attributes) - the default {@code create_metadata}
     * behaviour; use {@link #createContentForm(IModelObjectFactory, MdObject, Version, boolean, boolean,
     * String, List)} with {@code generateContent} to also seed the main {@code Object} attribute.
     */
    static EObject createContentForm(IModelObjectFactory formFactory, MdObject owner, Version version,
        boolean russianAutoNames)
    {
        return createContentForm(formFactory, owner, version, russianAutoNames, false, null, null);
    }

    /**
     * The {@code generateContent}-aware build WITHOUT explicit object fields - the seeded form carries
     * only its main {@code Object} attribute (no bound fields). Equivalent to passing {@code null}
     * object fields, which resolves to NO fields here (the per-kind defaults apply only via
     * {@link FormObjectWriter#createForm}). Kept for the headless unit tests that exercised the pre-#208-round-2 shape.
     */
    static EObject createContentForm(IModelObjectFactory formFactory, MdObject owner, Version version,
        boolean russianAutoNames, boolean generateContent, String ownerEnglishType)
    {
        return createContentForm(formFactory, owner, version, russianAutoNames, generateContent,
            ownerEnglishType, Collections.emptyList());
    }

    /**
     * Builds the content {@code Form} (see {@link #createContentForm(IModelObjectFactory, MdObject,
     * Version, boolean)}) and, when {@code generateContent}, additionally seeds the form's main
     * {@code Object} attribute the way the EDT "New form" wizard does for an object form:
     * <ul>
     * <li>name {@code Object} / {@code Объект} (per {@code russianAutoNames}),</li>
     * <li>value type {@code <Type>Object.<Name>} (e.g. {@code DocumentObject.Invoice}), taken from the
     * {@code owner}'s OWN produced object type ({@code MdClassUtil.getProducedTypes} ->
     * {@code BasicDbObjectTypes.getObjectType}) - left unset when the {@code owner} is {@code null}
     * (headless) or has no produced object type yet (the attribute is still seeded), so this stays
     * unattended-safe,</li>
     * <li>{@code main = true} (it is the form's main data source) and {@code savedData = true}.</li>
     * </ul>
     * The seeding mirrors the proven {@code configureDynamicListQuery} / {@code createAttribute} pattern
     * (reflective {@code valueType} set + the form-attribute id space) and re-runs
     * {@link FormIdNormalizer#normalizeFormAttributeIds} afterwards. Like the empty build it keeps
     * {@link #enforceAutoCommandBarIdSentinel} idempotent; the caller {@link FormObjectWriter#createForm} re-asserts it
     * LAST after the BM integration (issue #189). Package-visible for the headless unit test.
     *
     * <p>
     * When {@code generateContent} is on, after the main {@code Object} attribute the form is also seeded
     * with one bound {@code InputField} per name in {@code objectFields} (dataPath {@code Object.<name>},
     * via the same {@link FormFieldWriter#createField} the manual create uses, so each field carries the identical
     * designer defaults + auto-children). The fields land under the form ROOT, after the main attribute.
     *
     * @param generateContent when {@code true}, seeds the main {@code Object} attribute; otherwise the
     *     form is left empty (today's behaviour - byte-stable)
     * @param ownerEnglishType the owner's English-singular TYPE token - the object-form-type GATE (only a
     *     {@code Catalog} / {@code Document} / ... is seeded); may be {@code null}/blank (then no seed).
     *     The value type itself is taken from {@code owner}'s produced types, not from this token.
     * @param objectFields the owner attribute names to render as bound input fields (dataPath
     *     {@code Object.<name>}) when {@code generateContent} is on: a non-empty list -> exactly those
     *     names; an empty / {@code null} list -> no fields (only the main {@code Object} attribute). The
     *     per-kind defaults (Document -> Number/Date, Catalog -> Code/Description) are resolved by
     *     {@link FormObjectWriter#createForm} BEFORE this point, so here {@code null} means "no fields".
     */
    static EObject createContentForm(IModelObjectFactory formFactory, MdObject owner, Version version, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        boolean russianAutoNames, boolean generateContent, String ownerEnglishType, List<String> objectFields)
    {
        EClass formEClass = contentFormEClass();
        EObject content = null;
        if (formFactory != null)
        {
            content = formFactory.create(formEClass, owner, version);
        }
        if (content == null)
        {
            content = formEClass.getEPackage().getEFactoryInstance().create(formEClass);
        }
        // Guard: the factory may not run in this environment (its injector may be absent), or a future
        // change may stop seeding the command bar. Ensure the render-critical element is present.
        EObject autoCommandBar = FormModelAccess.singleReference(content, FEATURE_AUTO_COMMAND_BAR);
        if (autoCommandBar == null)
        {
            autoCommandBar = createDefaultAutoCommandBar(content, russianAutoNames);
            FormModelAccess.setSingleReference(content, FEATURE_AUTO_COMMAND_BAR, autoCommandBar);
        }
        // The FormObjectFactory-built bar does NOT carry the id=-1 sentinel a form's own predefined
        // command bar requires, so EDT validation flags it (form-invalid-item-id). Enforce id=-1 on
        // the bar regardless of who created it (the fallback bar already set it; this is idempotent).
        // NOTE: when this runs as part of createForm, the later BM integration (attachTopObject +
        // fillDefaultReferences) RESETS this id back to 0, so createForm re-applies it as its last
        // step (6a). This set here still matters for the direct (headless / no-BM) callers. Issue #189.
        enforceAutoCommandBarIdSentinel(content);
        applyFormDefaults(content, version);
        // Seed the main Object attribute BEFORE the id normalize so it gets an id in the form-attribute
        // id space, mirroring a designer-built object form. Default false keeps the empty-form behaviour.
        if (generateContent)
        {
            FormObjectAttribute.seedMainObjectAttribute(content, russianAutoNames, ownerEnglishType, owner, version);
            // Then the bound object fields (dataPath Object.<name>) under the form root, mirroring the
            // designer wizard's checked attribute list. Each via createField, so it carries the same
            // designer defaults + auto-children as a manually-created field. Only when the main Object
            // attribute is actually present (it gates createField's dotted-path acceptance). Issue #208.
            FormObjectFields.seedObjectFields(content, russianAutoNames, objectFields);
        }
        FormIdNormalizer.normalizeFormIds(content);
        return content;
    }

    /**
     * Forces the form's predefined {@code autoCommandBar} to carry the {@code id == -1} sentinel - the
     * value a designer-built form persists for its own command bar, keeping it out of the regular
     * element id space. A {@code 0}-id bar serializes WITHOUT an {@code <id>} element and EDT then
     * flags the form with {@code form-invalid-item-id}. Called by {@link #createContentForm} and again
     * by {@link FormObjectWriter#createForm} after the BM integration (which resets the id to the model default). A
     * no-op when the form has no command bar. Package-visible for the headless test. Issue #189.
     */
    static void enforceAutoCommandBarIdSentinel(EObject content)
    {
        EObject bar = FormModelAccess.singleReference(content, FEATURE_AUTO_COMMAND_BAR);
        if (bar != null)
        {
            FormModelValues.setIntFeature(bar, FEATURE_ID, -1);
        }
    }

    /** The form model EPackage nsURI ({@code com._1c.g5.v8.dt.form.model.FormPackage.eNS_URI}). */
    private static final String FORM_PACKAGE_NS_URI = "http://g5.1c.ru/v8/dt/form"; //$NON-NLS-1$
    /** The mcore EPackage nsURI - holds {@code UndefinedValue} (the table's default rowFilter). */
    static final String MCORE_PACKAGE_NS_URI = "http://g5.1c.ru/v8/dt/mcore"; //$NON-NLS-1$

    /**
     * The CONCRETE content {@code Form} EClass, reached WITHOUT a form-model import: the form
     * EPackage is resolved from the global EMF package registry by its nsURI
     * ({@code http://g5.1c.ru/v8/dt/form}) and the {@code Form} classifier by name on it. The
     * mdclass metamodel cannot lead here - the {@code BasicForm.form} reference is deliberately
     * typed by the mdclass-own {@code AbstractForm} base, NOT by the form package - so the registry
     * is the one compile-time-free route. Package-visible for the headless unit test.
     *
     * @throws RuntimeException (wrapped into the tool error by the caller) when the form model
     *     package is not available in this platform
     */
    static EClass contentFormEClass()
    {
        EPackage formPkg = EPackage.Registry.INSTANCE.getEPackage(FORM_PACKAGE_NS_URI);
        EClassifier concrete = formPkg != null ? formPkg.getEClassifier("Form") : null; //$NON-NLS-1$
        if (!(concrete instanceof EClass))
        {
            throw new IllegalStateException("The form model EPackage (" + FORM_PACKAGE_NS_URI //$NON-NLS-1$
                + ") is not available in this platform."); //$NON-NLS-1$
        }
        return (EClass)concrete;
    }

    /**
     * Sets the standard default form-level properties a managed form authored in EDT has, mirroring the
     * designer's {@code FormObjectFactory.newForm(owner, version)} INCLUDING its version branches:
     * <ul>
     * <li>always: {@code autoTitle}, {@code autoUrl}, {@code autoFillCheck}, {@code allowFormCustomize},
     * {@code enabled}, {@code showCloseButton} true;</li>
     * <li>version &lt; 8.5.1: {@code group = FormChildrenGroup.VERTICAL} and {@code showTitle = true};
     * version &gt;= 8.5.1: {@code group = FormChildrenGroup.AUTO} and
     * {@code showTitle851 = ShowTitle851.AUTO} (the wizard does NOT set the legacy boolean there);</li>
     * <li>{@code saveWindowSettings = true} only for version &gt; 8.3.22 (the wizard leaves it unset on
     * older compatibility versions);</li>
     * <li>an (empty) {@code FormCommandInterface} holding an empty navigation panel and command bar.</li>
     * </ul>
     * A {@code null} version is treated as the legacy (pre-8.5.1, post-8.3.22) shape, preserving the
     * previous behavior of this writer. Every feature is only filled when the factory did not already
     * set it ({@code eIsSet}), so a form built by the real {@code FormObjectFactory} keeps the factory's
     * version-correct values and this method is the authoritative writer only on the manual fallback.
     * The {@code autoCommandBar} is created separately (it is render-critical); this method does not
     * touch it. Reflective (by feature / classifier name), like every other write in this class.
     */
    private static void applyFormDefaults(EObject form, Version version)
    {
        FormModelValues.setBooleanFeatureIfUnset(form, "autoTitle", true); //$NON-NLS-1$
        FormModelValues.setBooleanFeatureIfUnset(form, "autoUrl", true); //$NON-NLS-1$
        FormModelValues.setBooleanFeatureIfUnset(form, "autoFillCheck", true); //$NON-NLS-1$
        FormModelValues.setBooleanFeatureIfUnset(form, "allowFormCustomize", true); //$NON-NLS-1$
        FormModelValues.setBooleanFeatureIfUnset(form, FEATURE_ENABLED, true);
        FormModelValues.setBooleanFeatureIfUnset(form, "showCloseButton", true); //$NON-NLS-1$
        boolean before851 = version == null || version.isLessThan(Version.V8_5_1);
        if (before851)
        {
            FormEnumValues.setEnumFeatureIfUnset(form, FEATURE_GROUP, LITERAL_VERTICAL);
            FormModelValues.setBooleanFeatureIfUnset(form, "showTitle", true); //$NON-NLS-1$
        }
        else
        {
            FormEnumValues.setEnumFeatureIfUnset(form, FEATURE_GROUP, LITERAL_AUTO);
            // NOTE: ShowTitle851's EMF literal string is "auto" while its name is "Auto" - the
            // if-unset setter resolves both, case-insensitively.
            FormEnumValues.setEnumFeatureIfUnset(form, "showTitle851", LITERAL_AUTO); //$NON-NLS-1$
        }
        if (version == null || version.isGreaterThan(Version.V8_3_22))
        {
            FormModelValues.setBooleanFeatureIfUnset(form, "saveWindowSettings", true); //$NON-NLS-1$
        }

        if (FormModelAccess.singleReference(form, FEATURE_COMMAND_INTERFACE) == null)
        {
            EObject commandInterface = FormModelAccess.createFromClassifier(form, ECLASS_FORM_COMMAND_INTERFACE);
            if (commandInterface != null)
            {
                FormModelAccess.setSingleReference(commandInterface, FEATURE_NAVIGATION_PANEL,
                    FormModelAccess.createFromClassifier(form, ECLASS_FORM_COMMAND_INTERFACE_ITEMS));
                FormModelAccess.setSingleReference(commandInterface, FEATURE_COMMAND_BAR,
                    FormModelAccess.createFromClassifier(form, ECLASS_FORM_COMMAND_INTERFACE_ITEMS));
                FormModelAccess.setSingleReference(form, FEATURE_COMMAND_INTERFACE, commandInterface);
            }
        }
    }

    /**
     * Builds the form's predefined automatic command bar, mirroring
     * {@code FormObjectFactory.newAutoCommandBar}: {@code autoFill = true}, {@code horizontalAlign =
     * LEFT}, id {@code -1} (the sentinel EDT persists for a form's own predefined command bar, keeping
     * it out of the regular element id space). The name follows the configuration script variant the
     * way the designer's default-name provider builds it for a predefined item on the form root
     * ({@code FormObjectDefaultNameProvider.getFormDefaultName + getDefaultName(COMMAND_BAR)}):
     * {@code FormCommandBar} for English, {@code ФормаКоманднаяПанель} for Russian.
     *
     * @param formModel any object of the form package (resolves the {@code AutoCommandBar} classifier)
     * @param russianAutoNames whether the configuration script variant is Russian
     * @return the bar, or {@code null} when the classifier does not resolve
     */
    private static EObject createDefaultAutoCommandBar(EObject formModel, boolean russianAutoNames)
    {
        EObject bar = FormModelAccess.createFromClassifier(formModel, ECLASS_AUTO_COMMAND_BAR);
        if (bar == null)
        {
            return null;
        }
        FormModelValues.setBooleanFeature(bar, FEATURE_AUTO_FILL, true);
        FormEnumValues.setEnumFeature(bar, KEY_HORIZONTAL_ALIGN, "Left"); //$NON-NLS-1$
        FormModelValues.setIntFeature(bar, FEATURE_ID, -1);
        FormModelValues.setStringFeature(bar, FEATURE_NAME,
            russianAutoNames ? RU_FORM_COMMAND_BAR : EN_FORM_COMMAND_BAR);
        return bar;
    }

    /** en "FormCommandBar" - the canonical English predefined-command-bar name. */
    private static final String EN_FORM_COMMAND_BAR = "FormCommandBar"; //$NON-NLS-1$

    /** ru "ФормаКоманднаяПанель" - the canonical Russian predefined-command-bar name (pure-ASCII source). */
    private static final String RU_FORM_COMMAND_BAR = cp(0x0424, 0x043e, 0x0440, 0x043c, 0x0430,
        0x041a, 0x043e, 0x043c, 0x0430, 0x043d, 0x0434, 0x043d, 0x0430, 0x044f,
        0x041f, 0x0430, 0x043d, 0x0435, 0x043b, 0x044c);
}
