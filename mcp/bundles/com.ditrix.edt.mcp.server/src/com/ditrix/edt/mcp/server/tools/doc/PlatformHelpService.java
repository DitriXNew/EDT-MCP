/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.doc;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

import org.eclipse.core.runtime.Platform;
import org.osgi.framework.Bundle;

import com._1c.g5.v8.dt.platform.doc.PlatformDocPage;
import com._1c.g5.v8.dt.platform.doc.PlatformDocProvider;
import com._1c.g5.v8.dt.platform.doc.PlatformDocTreeNode;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.host.Log;
import com.google.inject.Injector;

/**
 * Reads the 1C:Enterprise SYNTAX HELPER (the platform's own documentation) for a type and its
 * members. Issue #299.
 *
 * <p>Why this exists: the {@code mcore} model a platform type is built from carries names,
 * parameter lists and flags, but NOT the prose - and not even the return value of every method
 * ({@code Chart.GetValue} is documented as returning "the chart value at the given point and
 * series", which the model renders as a bare type). Everything this class adds - what a method
 * returns, and the DESCRIPTION of a type, method or property - exists only in the syntax helper.
 *
 * <p>It adds nothing where the helper itself has nothing: {@code AccessToken.Sign}, the case the
 * report cited, is documented as a PROCEDURE with no return section at all, so no return is
 * rendered for it. Neither source knows one, and none is invented.
 *
 * <p><b>How it reaches the helper, and why that is best-effort.</b> {@link PlatformDocProvider} is a
 * published class, but nothing publishes an INSTANCE: it is not an OSGi service, its constructor
 * takes internal loaders, and the Guice injector that binds it lives in a package EDT does not
 * export ({@code com._1c.g5.v8.dt.bsl.ui.internal}). So the injector is reached REFLECTIVELY and
 * everything after that is normal typed code. Every failure - a renamed activator, a missing
 * binding, a headless workbench with no UI plugin started - is swallowed and simply yields "no
 * documentation": the caller then renders exactly what it rendered before. This must never turn a
 * working doc lookup into an error.
 */
public final class PlatformHelpService
{
    /** The page section holding a type's / member's prose. Mirrors {@code PlatformDocPage.DESCRIPTION}. */
    private static final String DESCRIPTION_SECTION = "description"; //$NON-NLS-1$

    /** The page section holding what a method returns. Mirrors {@code PlatformDocPage.RETURN}. */
    private static final String RETURN_SECTION = "return"; //$NON-NLS-1$

    /** The BSL language id whose Guice injector binds the platform doc provider. */
    private static final String BSL_LANGUAGE_ID = "com._1c.g5.v8.dt.bsl.Bsl"; //$NON-NLS-1$

    /** The bundle that owns the injector. Its class is loaded THROUGH the bundle, not through our
     * own class loader: the package is not exported, so {@code Class.forName} cannot see it. */
    private static final String BSL_UI_BUNDLE = "com._1c.g5.v8.dt.bsl.ui"; //$NON-NLS-1$

    /** The activator that owns the injector; not exported, hence reached reflectively. */
    private static final String BSL_ACTIVATOR = "com._1c.g5.v8.dt.bsl.ui.internal.BslActivator"; //$NON-NLS-1$

    /** Resolved once: the provider, or {@code null} when the syntax helper is unreachable. */
    private static PlatformDocProvider provider;

    private static boolean providerResolved;

    /** Cache of node path to the parsed page, for the same reason: one page, one parse. */
    private final Map<String, PlatformDocPage> pages = new HashMap<>();

    final Version version;

    final String language;

    /** {@code true} for the {@link #disabled()} instance: every lookup answers "no documentation". */
    private final boolean off;
    private final PlatformHelpTree tree;

    /**
     * An instance that reads nothing. Used by the CONCISE rendering, which discards every
     * description anyway - looking them up would walk the doc tree and parse a page per member on
     * the UI thread only to throw the result away.
     *
     * @return a service whose every lookup returns {@code null}
     */
    public static PlatformHelpService disabled()
    {
        return new PlatformHelpService(null, null, true);
    }

    /**
     * @param version the platform version whose documentation to read
     * @param language the documentation language ({@code "en"} / {@code "ru"})
     */
    public PlatformHelpService(Version version, String language)
    {
        this(version, language, false);
    }

    private PlatformHelpService(Version version, String language, boolean off)
    {
        this.version = version;
        this.language = language;
        this.off = off;
        this.tree = new PlatformHelpTree(version, language);
    }

    /**
     * Whether the syntax helper is reachable at all. When {@code false} every lookup returns
     * {@code null} and the caller renders what it always did.
     *
     * @return {@code true} when documentation can be read
     */
    public boolean isAvailable()
    {
        return !off && version != null && docProvider() != null;
    }

    /**
     * Whether the syntax helper has a page for this type at all - asked before committing to a name,
     * when the caller has two to choose from. A metadata TYPE SET is normally documented under its
     * own name ({@code CatalogObject.<Catalog name>}), but not always: {@code Characteristic} has no
     * page while the generic type behind it ({@code CharacteristicsDescription}) does, and asking
     * under the set would silently lose every description. The node is cached, so the probe costs
     * nothing beyond the lookup the following read would do anyway.
     *
     * @param typeName the English or Russian type name
     * @return {@code true} when a page exists for it
     */
    public boolean documents(String typeName)
    {
        return !off && tree.findTypeNode(typeName) != null;
    }

    /**
     * The documentation of a TYPE itself.
     *
     * @param typeName the English or Russian type name
     * @return the type's description, or {@code null} when the helper has none
     */
    public String typeDescription(String typeName)
    {
        return read(typeName, null, DESCRIPTION_SECTION);
    }

    /**
     * The documentation of one MEMBER of a type - a method, property or event.
     *
     * @param typeName the owning type's name
     * @param memberName the member's English or Russian name
     * @return the member's description, or {@code null} when the helper has none
     */
    public String memberDescription(String typeName, String memberName)
    {
        return read(typeName, memberName, DESCRIPTION_SECTION);
    }

    /**
     * What a METHOD returns, as the syntax helper states it - the wording the {@code mcore} model
     * does not carry, and for some methods the only place a return is recorded at all. {@code null}
     * for a method the documentation describes as a procedure.
     *
     * @param typeName the owning type's name
     * @param methodName the method's English or Russian name
     * @return the documented return value, or {@code null} when the helper has none
     */
    public String methodReturnValue(String typeName, String methodName)
    {
        return read(typeName, methodName, RETURN_SECTION);
    }

    /**
     * Reads parameter prose only when its documented name matches the model parameter at that
     * position. A mismatched signature must not attach another parameter's description.
     *
     * @param typeName the owning type, including "Global context" for builtins
     * @param methodName the method's English name
     * @param overloadIndex zero-based syntax variant, or -1 for a single signature
     * @param parameterIndex zero-based parameter position
     * @param parameterName the model parameter name in the documentation language
     * @return plain parameter prose, or null for absent/mismatched documentation
     */
    public String methodParameterDescription(String typeName, String methodName, int overloadIndex,
        int parameterIndex, String parameterName)
    {
        String prefix = overloadIndex < 0 ? "" : "sv-" + overloadIndex + "-"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String key = prefix + "parameter-" + parameterIndex; //$NON-NLS-1$
        String documentedName = read(typeName, methodName, key);
        return parameterName != null && parameterName.equalsIgnoreCase(documentedName)
            ? read(typeName, methodName, key + "-description") : null; //$NON-NLS-1$
    }

    /**
     * The single entry point every lookup goes through, and the single place a failure is absorbed.
     * <p>
     * It catches {@link LinkageError} as well as {@link Exception}: the {@code platform.doc} package
     * is an OPTIONAL import, so on an EDT that does not ship it the first touch of a helper type
     * raises {@code NoClassDefFoundError} - an Error, which would otherwise sail past every
     * {@code catch (Exception)} and fail the whole documentation request instead of quietly
     * degrading to the model-only view.
     *
     * @param typeName the owning type
     * @param memberName the member, or {@code null} to read the TYPE's own page
     * @param section the page section to read
     * @return the section text, or {@code null} when there is none
     */
    private String read(String typeName, String memberName, String section)
    {
        if (off)
        {
            return null;
        }
        try
        {
            PlatformDocTreeNode node =
                memberName == null ? tree.findTypeNode(typeName) : tree.findMemberNode(typeName, memberName);
            return valueOf(node, section);
        }
        catch (Exception | LinkageError e) // NOSONAR optional enrichment: never fail the caller's lookup
        {
            Log.info("Platform help lookup failed (" + e.getClass().getSimpleName() //$NON-NLS-1$
                + "): documentation falls back to the model-only view"); //$NON-NLS-1$
            return null;
        }
    }

    /**
     * Loads the page a doc node points at and reads one of its sections.
     *
     * @return the section text, or {@code null} when the node/page/section is absent
     */
    private String valueOf(PlatformDocTreeNode node, String section)
    {
        if (off)
        {
            return null;
        }
        PlatformDocProvider docProvider = docProvider();
        if (node == null || docProvider == null)
        {
            return null;
        }
        try
        {
            String path = node.getPath();
            PlatformDocPage page;
            if (pages.containsKey(path))
            {
                page = pages.get(path);
            }
            else
            {
                page = docProvider.loadPage(path, version, language);
                pages.put(path, page);
            }
            if (page == null)
            {
                return null;
            }
            return toPlainText(page.getValue(section));
        }
        catch (Exception e) // NOSONAR the syntax helper is an optional enrichment: never fail the lookup
        {
            Log.info("Platform help page could not be read: " + e); //$NON-NLS-1$
            return null;
        }
    }

    /**
     * Turns a syntax-helper section into plain text a caller can read.
     * <p>
     * The stored sections are HTML fragments: tags, entities, and the help's own
     * <code>{ссылка:...}</code> cross-reference markers. Rendering them raw put markup and
     * seven-levels-up relative hrefs straight into the answer, so they are stripped down to the
     * words - a link keeps its TEXT, everything else goes.
     *
     * @param html the raw section (may be {@code null})
     * @return readable one-paragraph text, or {@code null} when nothing is left
     */
    static String toPlainText(String html)
    {
        if (html == null || html.isBlank())
        {
            return null;
        }
        String text = html;
        // Keep a link's visible text, drop the anchor itself.
        text = text.replaceAll("(?is)<a[^>]*>(.*?)</a>", "$1"); //$NON-NLS-1$ //$NON-NLS-2$
        // Every BLOCK boundary is a word boundary: a list of chart kinds is stored as
        // <li>Area;</li><li>Stacked areas;</li>, and stripping those tags without a separator
        // would run the items together into "Area;Stacked areas;".
        text = text.replaceAll("(?i)<(br|/p|/li|/div|/tr|/td|/h[1-6])\\s*/?>", " "); //$NON-NLS-1$ //$NON-NLS-2$
        text = text.replaceAll("<[^>]+>", " "); //$NON-NLS-1$ //$NON-NLS-2$
        // The help's own cross-reference markers, e.g. {ссылка:Объекты; 772; ИнтернетПочта} - keep
        // the readable tail (the referenced name), drop the bookkeeping. ONLY that shape: braces
        // also carry real content the documentation means literally, such as the XDTO namespace
        // {http://v8.1c.ru/8.1/xdto} or a quantifier like {3,5}, which must survive verbatim.
        text = text.replaceAll("\\{\\p{L}++:(?:[^{};]*+;)++(?:\\s++(?=[^\\s{};])|(?:\\s(?=\\s))*+)([^{};]++)\\}", "$1"); //$NON-NLS-1$ //$NON-NLS-2$
        text = text.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            .replace("&quot;", "\"").replace("&amp;", "&"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        text = text.replaceAll("\\s+", " ").trim(); //$NON-NLS-1$ //$NON-NLS-2$
        return text.isEmpty() ? null : text;
    }

    /**
     * The platform doc provider, resolved once per session.
     * <p>
     * Nothing publishes an instance of it, so the Guice injector that binds it is reached through
     * the BSL UI activator - a class EDT does not export, hence reflection. A failure here is not an
     * error: it only means the tool renders the model-only documentation it always did.
     */
    static synchronized PlatformDocProvider docProvider()
    {
        if (providerResolved)
        {
            return provider;
        }
        try
        {
            Bundle bundle = Platform.getBundle(BSL_UI_BUNDLE);
            if (bundle == null)
            {
                // NOT latched: a bundle that is not started yet may well be by the next call, and
                // latching here would keep answering "no documentation" for the whole session.
                Log.info("Platform help unavailable: the BSL UI bundle is not installed"); //$NON-NLS-1$
                return null;
            }
            Class<?> activatorClass = bundle.loadClass(BSL_ACTIVATOR);
            Object activator = activatorClass.getMethod("getInstance").invoke(null); //$NON-NLS-1$
            if (activator == null)
            {
                // Also not latched, same reason: the plugin starts lazily.
                Log.info("Platform help unavailable: the BSL UI plugin is not started"); //$NON-NLS-1$
                return null;
            }
            Method getInjector = activatorClass.getMethod("getInjector", String.class); //$NON-NLS-1$
            Object injector = getInjector.invoke(activator, BSL_LANGUAGE_ID);
            if (injector instanceof Injector)
            {
                provider = ((Injector)injector).getInstance(PlatformDocProvider.class);
            }
            else
            {
                // Two different Guice bundles would make the cast fail while everything else looks
                // fine - say so explicitly rather than reporting a bare "no documentation".
                Log.info("Platform help unavailable: the BSL injector is not a " //$NON-NLS-1$
                    + "com.google.inject.Injector visible to this bundle"); //$NON-NLS-1$
            }
        }
        catch (Exception | LinkageError e) // NOSONAR optional enrichment: an EDT that moved this API must not break the tool
        {
            // LinkageError too, not just Exception: the platform.doc import is OPTIONAL, so on an
            // EDT without that package the typed calls below raise NoClassDefFoundError - an Error,
            // which would otherwise escape every handler and fail the whole documentation request.
            Log.info("Platform help unavailable (" + e.getClass().getSimpleName() //$NON-NLS-1$
                + "): documentation falls back to the model-only view"); //$NON-NLS-1$
        }
        // Latched only once something was decided: a successful resolution, or a failure that will
        // not fix itself (a moved API). The "not started yet" cases above return without latching.
        providerResolved = true;
        return provider;
    }
}
