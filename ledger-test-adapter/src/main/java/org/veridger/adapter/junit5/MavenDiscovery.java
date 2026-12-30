// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Runs {@link VeridgerJUnitDiscovery} for the Maven project that is built: the profile {@code veridger-discover} of
 * {@code adapters/maven} starts it with the goal {@code java} of the exec plugin. That plugin makes a {@link Runnable} with the
 * Maven objects that its constructor parameters name.
 *
 * <p>The discovery needs the launcher of exactly the JUnit Platform that the project uses, which no dependency of a profile can
 * say. So Maven is asked for the version among the resolved dependencies and, unless the project has the launcher itself, for
 * that launcher. The tag filters are the ones of the execution {@code default-test} of Surefire, so that the discovered tests are
 * the ones that the run executes. Every system property {@code veridger.discovery.<option>} is passed on as
 * {@code --<option>=<value>}.
 *
 * <p>The Maven objects are used by reflection, for this module has no dependencies, and the discovery runs in a JVM of its own,
 * whose class path is the one of the tests with the launcher.
 */
@RequiredArgsConstructor
public final class MavenDiscovery implements Runnable {

    private static final String OPTION_PREFIX = "veridger.discovery.";
    /** How long a killed process is given to end. */
    private static final long END_SECONDS = 10;
    private static final String PLATFORM = "org.junit.platform";
    private static final String LAUNCHER = "junit-platform-launcher";

    // The exec plugin finds what to pass by the names of the constructor parameters, which are those of these two fields.
    private final Object container;
    private final Object session;

    @Override
    public void run() {
        try {
            Object project = get(session, "getCurrentProject");
            List<String> classPath = new ArrayList<>();
            ((Collection<?>) get(project, "getTestClasspathElements")).forEach(element -> classPath.add(element.toString()));
            if (platformVersion(project, LAUNCHER) == null) {
                classPath.add(resolveLauncher(project));
            }
            start(Path.of(get(get(project, "getBuild"), "getDirectory").toString()), classPath, options(project));
        } catch (InvocationTargetException refused) {
            throw new IllegalStateException("Maven refused what the discovery asked for: " + refused.getCause(), refused);
        } catch (ReflectiveOperationException unknown) {
            throw new IllegalStateException("this version of Maven has another interface: " + unknown, unknown);
        } catch (CharacterCodingException unwritable) {
            throw new IllegalStateException("the class path or an option of the discovery has a character that " + argumentCharset()
                    + ", the encoding of this system, does not have", unwritable);
        } catch (IOException failed) {
            throw new IllegalStateException("the discovery could not be run: " + failed.getMessage(), failed);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("the discovery was interrupted", interrupted);
        }
    }

    /** The version of an artifact of the JUnit Platform among the resolved dependencies of the project, or null. */
    private static @Nullable String platformVersion(Object project, String artifactId) throws ReflectiveOperationException {
        for (Object artifact : (Collection<?>) get(project, "getArtifacts")) {
            if (PLATFORM.equals(get(artifact, "getGroupId")) && Objects.equals(artifactId, get(artifact, "getArtifactId"))) {
                return get(artifact, "getVersion").toString();
            }
        }
        return null;
    }

    /** The file of the launcher of the JUnit Platform of the project, from its repositories. */
    private String resolveLauncher(Object project) throws ReflectiveOperationException {
        String version = platformVersion(project, "junit-platform-engine");
        if (version == null) {
            throw new IllegalStateException("the test dependencies of the project hold no engine of the JUnit Platform");
        }
        Object repositorySystem = container.getClass().getMethod("lookup", String.class)
                .invoke(container, "org.eclipse.aether.RepositorySystem");
        ClassLoader maven = repositorySystem.getClass().getClassLoader();
        Object launcher = maven.loadClass("org.eclipse.aether.artifact.DefaultArtifact").getConstructor(String.class)
                .newInstance(PLATFORM + ":" + LAUNCHER + ":" + version);
        List<?> repositories = (List<?>) get(project, "getRemoteProjectRepositories");
        Class<?> requestType = maven.loadClass("org.eclipse.aether.resolution.ArtifactRequest");
        Object request = requestType
                .getConstructor(maven.loadClass("org.eclipse.aether.artifact.Artifact"), List.class, String.class)
                .newInstance(launcher, repositories, "");
        Object result = repositorySystem.getClass()
                .getMethod("resolveArtifact", maven.loadClass("org.eclipse.aether.RepositorySystemSession"), requestType)
                .invoke(repositorySystem, get(session, "getRepositorySession"), request);
        return get(get(result, "getArtifact"), "getFile").toString();
    }

    private List<String> options(Object project) throws ReflectiveOperationException {
        List<String> options = new ArrayList<>();
        Properties system = System.getProperties();
        for (String name : system.stringPropertyNames()) {
            if (name.startsWith(OPTION_PREFIX)) {
                options.add("--" + name.substring(OPTION_PREFIX.length()) + "=" + system.getProperty(name));
            }
        }
        options.add("--include-tags=" + tags(project, "groups"));
        options.add("--exclude-tags=" + tags(project, "excludedGroups"));
        return options;
    }

    /** The tags that Surefire reads: those of its configuration for the execution default-test, else the property of the name. */
    private String tags(Object project, String parameter) throws ReflectiveOperationException {
        Object configuration = project.getClass()
                .getMethod("getGoalConfiguration", String.class, String.class, String.class, String.class)
                .invoke(project, "org.apache.maven.plugins", "maven-surefire-plugin", "default-test", "test");
        Object element = configuration == null ? null
                : configuration.getClass().getMethod("getChild", String.class).invoke(configuration, parameter);
        Object configured = element == null ? null : element.getClass().getMethod("getValue").invoke(element);
        if (configured != null && !configured.toString().isBlank()) {
            return configured.toString();
        }
        Properties ofProject = (Properties) get(project, "getProperties");
        return ((Properties) get(session, "getUserProperties")).getProperty(parameter, ofProject.getProperty(parameter, ""));
    }

    /** What the public method {@code getter} of a Maven object answers. */
    private static Object get(Object target, String getter) throws ReflectiveOperationException {
        return Objects.requireNonNull(target.getClass().getMethod(getter).invoke(target), getter);
    }

    /**
     * Runs the discovery to its end. The arguments go through a file in the folder that Maven builds in, for a class path may be
     * longer than a command line. The file stays there until the build folder is cleaned: it could be removed by its path only,
     * and by then anything may stand there.
     */
    private static void start(Path buildFolder, List<String> classPath, List<String> options)
            throws IOException, InterruptedException {
        List<String> arguments = new ArrayList<>(List.of("-cp", String.join(File.pathSeparator, classPath),
                VeridgerJUnitDiscovery.class.getName()));
        arguments.addAll(options);
        // the build folder may stand behind a link of the project; its real path holds none, unless one is put there meanwhile
        Path file = Files.createTempFile(Files.createDirectories(buildFolder).toRealPath(), "veridger-discovery-", ".args");
        Files.writeString(file, argumentText(arguments), argumentCharset(), StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
        Process discovery = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "@" + file)
                .inheritIO().start();
        // read while it runs: what is listed as its descendant is judged by this moment
        @Nullable Instant started = discovery.info().startInstant().orElse(null);
        try {
            if (discovery.waitFor() != 0) {
                throw new IllegalStateException("the discovery of the tests failed; its output above names the reason");
            }
        } finally {
            if (discovery.isAlive()) {
                end(discovery, DiscoveryProcesses.of(discovery.pid(), started));
            }
        }
    }

    /**
     * Kills the discovery and what it started, and waits until they are gone: a build that is interrupted leaves no process
     * behind that keeps writing into its folder. This module has no dependencies, so it cannot use the one of the product.
     */
    private static void end(Process discovery, DiscoveryProcesses own) {
        Set<ProcessHandle> ended = new HashSet<>();
        List<ProcessHandle> listed = discovery.descendants().toList();
        Instant listedAt = Instant.now();
        List<ProcessHandle> found = Stream.concat(Stream.of(discovery.toHandle()),
                listed.stream().filter(process -> own.holds(process, listedAt))).toList();
        while (!found.isEmpty()) {
            found.forEach(ProcessHandle::destroyForcibly);
            found.forEach(process -> process.onExit().completeOnTimeout(process, END_SECONDS, TimeUnit.SECONDS).join());
            ended.addAll(found);
            // where a child keeps the id of its ended parent, one that was started after the last look is found now
            Instant seenEnded = Instant.now();
            found = found.stream().flatMap(ProcessHandle::descendants)
                    .filter(process -> !ended.contains(process) && own.holds(process, seenEnded)).distinct().toList();
        }
    }

    /** The encoding in which the java command reads the file of its arguments. */
    private static Charset argumentCharset() {
        return Charset.forName(System.getProperty("native.encoding", StandardCharsets.UTF_8.name()));
    }

    /** The arguments as the java command reads them from a file: one on each line, for a line break of its own ends an argument. */
    static String argumentText(List<String> arguments) {
        return arguments.stream().map(argument -> '"' + argument.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
                .replace("\r", "\\r") + '"').collect(Collectors.joining("\n"));
    }
}
