// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.Provider;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.TaskAction;

/**
 * Fails when a file that a trust rule of gradle/verification-metadata.xml matches is resolved on a configuration, that is, when an
 * artifact that skips checksum verification could reach a build. The trust rules exist only for the source jars that an IDE downloads
 * during Gradle sync; Gradle matches a rule against the file name alone, so a jar with a "sources" classifier, or a jar whose version
 * ends in "-sources", would also skip verification if it reached a classpath. The file names of the resolved artifacts are an input
 * (a provider), as in {@link VerifyRuntimeClasspath}.
 */
public abstract class VerifyTrustedArtifactsOffClasspath extends DefaultTask {

    private static final Set<String> FILE_RULE_ATTRIBUTES = Set.of("file", "regex", "reason");

    /** "configuration: file name" of every artifact resolved on the checked configurations. */
    @Input
    public abstract SetProperty<String> getResolvedFiles();

    @Input
    public abstract ListProperty<String> getTrustedFilePatterns();

    @Input
    public abstract Property<String> getCheckedScope();

    @TaskAction
    public void verify() {
        List<Pattern> patterns = getTrustedFilePatterns().get().stream().map(Pattern::compile).toList();
        String scope = getCheckedScope().get();
        List<String> problems = getResolvedFiles().get().stream().sorted().filter(entry -> {
            String fileName = entry.substring(entry.indexOf(": ") + 2);
            return patterns.stream().anyMatch(pattern -> pattern.matcher(fileName).matches());
        }).map(entry -> scope + " " + entry).toList();
        if (!problems.isEmpty()) {
            throw new GradleException("artifacts that skip dependency verification (trust rules of gradle/verification-metadata.xml) "
                    + "were resolved: " + problems);
        }
    }

    /**
     * The file name patterns of the trust rules of the verification metadata. Only file rules are accepted: a rule by group, name or
     * version would trust whole artifacts that this guard cannot tell apart from source jars.
     */
    static List<String> trustPatterns(String metadata) {
        List<String> patterns = new ArrayList<>();
        try {
            XMLStreamReader reader = XmlFiles.factory().createXMLStreamReader(new StringReader(metadata));
            try {
                while (reader.hasNext()) {
                    if (reader.next() == XMLStreamConstants.START_ELEMENT && Objects.equals(reader.getLocalName(), "trust")) {
                        patterns.add(filePattern(reader));
                    }
                }
            } finally {
                reader.close();
            }
        } catch (XMLStreamException e) {
            throw new GradleException("gradle/verification-metadata.xml is no XML file that can be read", e);
        }
        return patterns;
    }

    /** The file name pattern of the trust element that the reader is at; Gradle reads the value of regex without regard to case. */
    private static String filePattern(XMLStreamReader reader) {
        Map<String, String> attributes = new TreeMap<>();
        for (int i = 0; i < reader.getAttributeCount(); i++) {
            attributes.put(reader.getAttributeLocalName(i), reader.getAttributeValue(i));
        }
        String file = attributes.get("file");
        if (file == null || !FILE_RULE_ATTRIBUTES.containsAll(attributes.keySet())) {
            throw new GradleException("gradle/verification-metadata.xml: only <trust file=\"...\"> rules are allowed, but found one with "
                    + attributes);
        }
        return Boolean.parseBoolean(attributes.get("regex")) ? file : Pattern.quote(file);
    }

    /** The name is taken out first: the provider must not hold the configuration, which the configuration cache cannot store. */
    static Provider<List<String>> resolvedFileNames(Configuration configuration) {
        String configurationName = configuration.getName();
        return configuration.getIncoming().getArtifacts().getResolvedArtifacts().map(artifacts -> artifacts.stream()
                .map(artifact -> configurationName + ": " + artifact.getFile().getName()).toList());
    }
}
