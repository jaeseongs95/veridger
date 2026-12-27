// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testformat;

import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Reads a coverage report in XML in one streaming pass: that of JaCoCo (root {@code report}) or that of coverage.py, which has the
 * form of Cobertura (root {@code coverage}). Both name a document type, which is passed over: the parser reads no DTD and no external
 * entity, and a reference to an entity that the document declares is refused.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class CoverageXmlReader {

    static void read(InputStream content, CoverageReports into) {
        XMLStreamReader xml;
        try {
            xml = SafeXml.factory().createXMLStreamReader(content);
        } catch (XMLStreamException unreadable) {
            throw SafeXml.refusal(unreadable, 0);
        }
        Walk walk = new Walk(into);
        try {
            try {
                while (xml.hasNext()) {
                    walk.event(xml, xml.next());
                }
            } finally {
                xml.close();
            }
        } catch (XMLStreamException broken) {
            throw SafeXml.refusal(broken, broken.getLocation() == null ? walk.at : broken.getLocation().getLineNumber());
        }
    }

    /** The state of the pass. */
    @RequiredArgsConstructor
    private static final class Walk {

        /** The branches of a line of Cobertura, as in {@code 50% (1/2)}. */
        private static final Pattern CONDITIONS = Pattern.compile("[0-9.]+% \\((\\d{1,9})/(\\d{1,9})\\)");

        private final CoverageReports into;
        private final Deque<String> open = new ArrayDeque<>();
        private long at;
        private boolean jacoco;
        /** The package of JaCoCo, or the folder of the sources of Cobertura, that the files are in. */
        private String folder = "";
        private @Nullable StringBuilder source;
        private @Nullable String file;

        void event(XMLStreamReader xml, int event) {
            at = xml.getLocation() == null ? at : xml.getLocation().getLineNumber();
            switch (event) {
                case XMLStreamReader.ENTITY_REFERENCE -> throw new IngestFormatException(IngestProblem.MALFORMED_XML, at);
                case XMLStreamReader.START_ELEMENT -> start(xml);
                case XMLStreamReader.END_ELEMENT -> end();
                case XMLStreamReader.CHARACTERS, XMLStreamReader.CDATA -> {
                    if (source != null && source.length() < IngestLimits.MAX_TEXT_CHARS) {
                        source.append(xml.getText());
                    }
                }
                default -> {
                    // the document type, comments and processing instructions measure nothing
                }
            }
        }

        private void start(XMLStreamReader xml) {
            String name = xml.getLocalName();
            open.push(name);
            SafeXml.requireBounds(xml, open.size(), at);
            if (open.size() == 1) {
                jacoco = "report".equals(name);
                if (!jacoco && !"coverage".equals(name)) {
                    throw new IngestFormatException(IngestProblem.NOT_COVERAGE, at);
                }
            } else if (jacoco) {
                ofJacoco(xml, name);
            } else {
                ofCobertura(xml, name);
            }
        }

        private void ofJacoco(XMLStreamReader xml, String name) {
            switch (name) {
                case "package" -> folder = required(xml, "name");
                case "sourcefile" -> file = "jacoco:" + folder + "/" + required(xml, "name");
                case "line" -> {
                    String of = requireFile();
                    int number = number(xml, "nr");
                    into.line(of, number, number(xml, "ci") > 0);
                    int ran = number(xml, "cb");
                    long total = (long) ran + number(xml, "mb");
                    if (total > 0) {
                        into.branches(of, number, total, ran);
                    }
                }
                default -> {
                    // the classes, methods and counters say the same in other sums
                }
            }
        }

        private void ofCobertura(XMLStreamReader xml, String name) {
            switch (name) {
                case "source" -> source = folder.isEmpty() ? new StringBuilder() : null;
                case "class" -> file = "xml:" + folder + "/" + required(xml, "filename").replace('\\', '/');
                case "line" -> {
                    String of = requireFile();
                    int number = number(xml, "number");
                    into.line(of, number, number(xml, "hits") > 0);
                    if ("true".equals(SafeXml.attribute(xml, "branch"))) {
                        Matcher conditions = CONDITIONS.matcher(required(xml, "condition-coverage"));
                        if (!conditions.lookingAt()) {
                            throw bad();
                        }
                        long ran = Long.parseLong(conditions.group(1));
                        long total = Long.parseLong(conditions.group(2));
                        if (ran > total) {
                            throw bad();
                        }
                        into.branches(of, number, total, ran);
                    }
                }
                default -> {
                    // the rates are counted anew
                }
            }
        }

        private void end() {
            String name = open.pop();
            if (source != null && "source".equals(name)) {
                folder = source.toString().strip().replace('\\', '/');
                source = null;
            } else if ("sourcefile".equals(name) || "class".equals(name)) {
                file = null;
            }
        }

        private String requireFile() {
            if (file == null) {
                throw bad();
            }
            return file;
        }

        private String required(XMLStreamReader xml, String attribute) {
            String value = SafeXml.attribute(xml, attribute);
            if (value == null) {
                throw bad();
            }
            return value;
        }

        /** A count or the number of a line. */
        private int number(XMLStreamReader xml, String attribute) {
            try {
                long value = Long.parseLong(required(xml, attribute));
                if (value < 0) {
                    throw bad();
                }
                return Math.clamp(value, 0, Integer.MAX_VALUE);
            } catch (NumberFormatException noNumber) {
                throw bad();
            }
        }

        private IngestFormatException bad() {
            return new IngestFormatException(IngestProblem.BAD_COVERAGE, at);
        }
    }
}
