// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import java.util.Map;
import javax.inject.Inject;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.attributes.Bundling;
import org.gradle.api.attributes.Category;
import org.gradle.api.attributes.LibraryElements;
import org.gradle.api.attributes.Usage;
import org.gradle.api.model.ObjectFactory;
import org.gradle.build.event.BuildEventsListenerRegistry;

/**
 * The checks of the root project: the plugins and their dependencies (the build script classpath of the root project, which
 * `./gradlew buildEnvironment` lists) hold no artifact that a trust rule of the verification metadata matches. Also, the summary of
 * the test times of all modules ({@link TestTimeSummary}). What the tests of the modules leave comes in through two configurations
 * of the root project, {@code testResults} and {@code testLists}, which take the ones of every module ({@link JavaModulePlugin}).
 * A third one, {@code productRuntime}, holds the modules whose code the product ships, with their libraries: the reports on the
 * licenses and the coverage read them there.
 */
public abstract class RootChecksPlugin implements Plugin<Project> {

    /** Gradle gives the registry of the listeners of the build. */
    @Inject
    protected abstract BuildEventsListenerRegistry getListeners();

    @Override
    public void apply(Project project) {
        project.getPluginManager().apply("base");
        // the jobs of the CI that are given the compiled modules say so
        if (project.getProviders().gradleProperty("ledger.ci.compiledGiven").isPresent()) {
            getListeners().onTaskCompletion(project.getGradle().getSharedServices()
                    .registerIfAbsent("compiledModulesCheck", CompiledModulesCheck.class, spec -> { }));
        }
        // the rules by which Gradle picks a variant of a Java module
        project.getPluginManager().apply("jvm-ecosystem");
        var verify = project.getTasks().register("verifyTrustedArtifactsOffClasspath", VerifyTrustedArtifactsOffClasspath.class, task -> {
            task.setGroup("verification");
            task.setDescription("Fails when an artifact that a trust rule of gradle/verification-metadata.xml matches is on the build "
                    + "script classpath.");
            task.getCheckedScope().set("buildscript");
            task.getTrustedFilePatterns().set(VerifyTrustedArtifactsOffClasspath.trustPatterns(project.getProviders()
                    .fileContents(project.getLayout().getProjectDirectory().file("gradle/verification-metadata.xml")).getAsText().get()));
            task.getResolvedFiles().addAll(VerifyTrustedArtifactsOffClasspath.resolvedFileNames(
                    project.getBuildscript().getConfigurations().getByName("classpath")));
        });
        project.getTasks().named("check", check -> check.dependsOn(verify));
        registerProductRuntime(project);
        Configuration testResults = ofEveryModule(project, JavaModulePlugin.TEST_RESULTS);
        ofEveryModule(project, JavaModulePlugin.TEST_LISTS);
        project.getTasks().register("testTimeSummary", TestTimeSummary.class, task -> {
            // the summary reads the results once the tests of the build ran, and starts none
            task.mustRunAfter(testResults);
            task.setGroup("verification");
            task.setDescription("Prints the times of the last test run per module and suite, and the slowest test classes (run it "
                    + "after the tests: ./gradlew check testTimeSummary).");
            task.getRepositoryDirectory().set(project.getLayout().getProjectDirectory());
            task.getSlowest().convention(15);
            task.getReport().set(project.getLayout().getBuildDirectory().file("reports/test-times/summary.txt"));
        });
    }

    /**
     * The modules with main code and what they need at run time. The test platform contains only test code, which no release artifact
     * holds, so neither its libraries nor its classes are those of the product.
     */
    private static void registerProductRuntime(Project root) {
        ObjectFactory objects = root.getObjects();
        root.getConfigurations().register("productRuntime", runtime -> {
            runtime.setCanBeConsumed(false);
            root.getChildProjects().keySet().stream()
                    .filter(module -> !VerifyRuntimeClasspath.TEST_PLATFORM.equals(":" + module))
                    .filter(module -> root.file(module + "/src/main/java").isDirectory())
                    .forEach(module -> runtime.getDependencies().add(root.getDependencies().project(Map.of("path", ":" + module))));
            runtime.attributes(attributes -> attributes
                    .attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.class, Usage.JAVA_RUNTIME))
                    .attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.class, Category.LIBRARY))
                    .attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.class, Bundling.EXTERNAL))
                    .attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.class, LibraryElements.JAR)));
            PatchedVersions.use(runtime);
        });
    }

    /** The configuration that holds the files of the configuration of the same name of every module. */
    private static Configuration ofEveryModule(Project root, String name) {
        Configuration files = root.getConfigurations().create(name, configuration -> configuration.setCanBeConsumed(false));
        root.getChildProjects().keySet().forEach(module -> files.getDependencies().add(
                root.getDependencies().project(Map.of("path", ":" + module, "configuration", name))));
        return files;
    }
}
