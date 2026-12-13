/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.archcheck;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideOutsideOfPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.AccessTarget.CodeUnitAccessTarget;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;

/** Strict layering rules for the server bundle. */
class ArchitectureTest
{
    private static final String ROOT = "com.ditrix.edt.mcp.server"; //$NON-NLS-1$

    private static final String TAGS_GROUPS_REASON =
        "tags and groups are sibling features; shared code goes to a common base"; //$NON-NLS-1$

    static final ArchRule PACKAGE_CYCLES = classes().should(PackageCycleEdges.notCloseAPackageCycle(ROOT))
        .as("package dependencies form no cycle") //$NON-NLS-1$
        .because("a cycle ties every package on it into one unit that cannot change alone"); //$NON-NLS-1$

    static final ArchRule TAGS_TO_GROUPS = noClasses().that().resideInAPackage(ROOT + ".tags..") //$NON-NLS-1$
        .should().dependOnClassesThat().resideInAPackage(ROOT + ".groups..") //$NON-NLS-1$
        .because(TAGS_GROUPS_REASON);

    static final ArchRule GROUPS_TO_TAGS = noClasses().that().resideInAPackage(ROOT + ".groups..") //$NON-NLS-1$
        .should().dependOnClassesThat().resideInAPackage(ROOT + ".tags..") //$NON-NLS-1$
        .because(TAGS_GROUPS_REASON);

    private static JavaClasses classes;

    @BeforeAll
    static void importBundle()
    {
        Path dir = Path.of(System.getProperty("archcheck.classes", //$NON-NLS-1$
            "../../mcp/bundles/com.ditrix.edt.mcp.server/target/classes")); //$NON-NLS-1$
        assertTrue(Files.isDirectory(dir.resolve("com/ditrix/edt/mcp/server")), //$NON-NLS-1$
            "No compiled classes in " + dir.toAbsolutePath() //$NON-NLS-1$
                + "; build the plugin first (bash source/compile.sh --skip-tests)"); //$NON-NLS-1$
        classes = new ClassFileImporter().importPath(dir);
    }

    @Test
    void toolsImplHoldsOnlyTools()
    {
        classes().that().resideInAPackage(ROOT + ".tools.impl..") //$NON-NLS-1$
            .and().areTopLevelClasses()
            .and().doNotHaveSimpleName("package-info") //$NON-NLS-1$
            .should().implement(ROOT + ".tools.IMcpTool") //$NON-NLS-1$
            .andShould().notHaveModifier(JavaModifier.ABSTRACT)
            .because("tools/impl holds concrete IMcpTool classes only: helpers go to utils/, bases to tools/base/") //$NON-NLS-1$
            .check(classes);
    }

    @Test
    void ipcStaysOutsideEclipse()
    {
        noClasses().that().resideInAPackage(ROOT + ".ipc..") //$NON-NLS-1$
            .should().dependOnClassesThat().resideInAnyPackage("org.eclipse..", "org.osgi..", //$NON-NLS-1$ //$NON-NLS-2$
                "com._1c..", "com.e1c..", ROOT + ".tags..", ROOT + ".groups..") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            .because("ipc runs in the stdio bootstrap process, outside OSGi") //$NON-NLS-1$
            .check(classes);
    }

    @Test
    void sharedHelpersStayIndependentOfToolsAndUi()
    {
        noClasses().that().resideInAPackage(ROOT + ".utils..") //$NON-NLS-1$
            .should().dependOnClassesThat().resideInAnyPackage(ROOT + ".tools..", ROOT + ".ui..", //$NON-NLS-1$ //$NON-NLS-2$
                ROOT + ".preferences..", ROOT + ".dispatch..", ROOT + ".transport..") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .because("a shared helper must work without tool registration, dispatch or preference UI") //$NON-NLS-1$
            .check(classes);
    }

    @Test
    void wireTypesStayIndependentOfTheRestOfTheServer()
    {
        noClasses().that().resideInAPackage(ROOT + ".protocol..") //$NON-NLS-1$
            .should().dependOnClassesThat(resideInAPackage(ROOT + "..") //$NON-NLS-1$
            .and(resideOutsideOfPackage(ROOT + ".protocol.."))) //$NON-NLS-1$
            .because("both transports and the bootstrap share the wire types") //$NON-NLS-1$
            .check(classes);
    }

    @Test
    void toolContractsStayIndependentOfRegistrationAndPreferences()
    {
        noClasses().that().resideInAPackage(ROOT + ".tools") //$NON-NLS-1$
            .should().dependOnClassesThat().resideInAnyPackage(ROOT + ".tools.registry..", //$NON-NLS-1$
                ROOT + ".tools.impl..", ROOT + ".preferences..") //$NON-NLS-1$ //$NON-NLS-2$
            .because("the registrar supplies the implementations and live tool policy") //$NON-NLS-1$
            .check(classes);
    }

    @Test
    void callLifecycleIsSharedAcrossTransports()
    {
        noClasses().that().resideInAPackage(ROOT + ".execution..") //$NON-NLS-1$
            .should().dependOnClassesThat().resideInAnyPackage(ROOT + ".transport..", //$NON-NLS-1$
                ROOT + ".dispatch..", ROOT + ".tools..", ROOT + ".ui..") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .because("call state and cancellation must be usable from both HTTP and IPC") //$NON-NLS-1$
            .check(classes);
    }

    @Test
    void projectsResolveThroughProjectContext()
    {
        noClasses().that().doNotHaveFullyQualifiedName(ROOT + ".utils.ProjectContext") //$NON-NLS-1$
            // the write-gate resolver, and the create/import helpers that name a project not yet in the workspace
            .and().doNotHaveFullyQualifiedName(ROOT + ".tools.base.AbstractMetadataWriteTool") //$NON-NLS-1$
            .and().doNotHaveFullyQualifiedName(ROOT + ".utils.WorkspacePaths") //$NON-NLS-1$
            .and().doNotHaveFullyQualifiedName(ROOT + ".utils.ProjectLocation") //$NON-NLS-1$
            .and().doNotHaveFullyQualifiedName(ROOT + ".utils.WorkspaceProjectImport") //$NON-NLS-1$
            .should().accessTargetWhere(workspaceRootGetProject()) // a call or a method reference
            .because("project resolution goes through ProjectContext.of(...), not a hand-rolled lookup") //$NON-NLS-1$
            .check(classes);
    }

    @Test
    void onlyTheCompositionRootKnowsThePlugin()
    {
        noClasses().that().resideOutsideOfPackage(ROOT)
            .should().dependOnClassesThat().resideInAPackage(ROOT)
            .check(classes);
    }

    @Test
    void noPackageCycles()
    {
        PACKAGE_CYCLES.check(classes);
    }

    /** The shared rule must not carry one evaluation's graph into the next. */
    @Test
    void cycleRuleStartsEachEvaluationFromAnEmptyGraph()
    {
        JavaClasses cycle = new ClassFileImporter().importClasses(
            fixtures.left.Left.class, fixtures.right.Right.class);
        ArchRule rule = classes().should(PackageCycleEdges.notCloseAPackageCycle("fixtures")); //$NON-NLS-1$
        assertTrue(rule.evaluate(cycle).hasViolation());
        JavaClasses one = new ClassFileImporter().importClasses(String.class);
        assertFalse(rule.allowEmptyShould(true).evaluate(one).hasViolation(),
            "edges from the previous evaluation leaked into this one"); //$NON-NLS-1$
    }

    @Test
    void tagsDoNotDependOnGroups()
    {
        TAGS_TO_GROUPS.check(classes);
    }

    @Test
    void groupsDoNotDependOnTags()
    {
        GROUPS_TO_TAGS.check(classes);
    }

    private static DescribedPredicate<JavaAccess<?>> workspaceRootGetProject()
    {
        return DescribedPredicate.describe("IWorkspaceRoot.getProject(String)", //$NON-NLS-1$
            access -> access.getTarget() instanceof CodeUnitAccessTarget target
                && "org.eclipse.core.resources.IWorkspaceRoot".equals(target.getOwner().getName()) //$NON-NLS-1$
                && "getProject".equals(target.getName()) //$NON-NLS-1$
                && target.getRawParameterTypes().size() == 1
                && "java.lang.String".equals(target.getRawParameterTypes().get(0).getName())); //$NON-NLS-1$
    }
}
