// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests.ingest;

import java.io.InputStream;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import javax.xml.XMLConstants;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.veridger.application.write.TestResultsOperation;
import org.veridger.application.write.TestSyncOperation;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.value.TestCaseKey;
import org.veridger.domain.value.TestCaseText;

/**
 * Reads the test cases of a JUnit XML file (Maven Surefire, Gradle, jest-junit, the junit reporter of Vitest, pytest
 * {@code --junitxml}) in one streaming pass. The parser reads no DTD and no external entity and refuses a document type, so an
 * entity expansion (billion laughs) or an external entity (XXE) never runs; it refuses a file deeper than
 * {@link IngestLimits#MAX_XML_DEPTH}, an element with more than {@link IngestLimits#MAX_XML_ATTRIBUTES} attributes and more than
 * {@link IngestLimits#MAX_CASES} cases, and it keeps at most {@link IngestLimits#MAX_TEXT_CHARS} characters of a text. The
 * output of a test ({@code system-out}, {@code system-err}) and the stack trace are never kept: of a failure only its message,
 * or the first line of its text, is.
 *
 * <p>The key of a case is {@code classname.name}, or {@code name} alone when the class name is empty or the name already
 * starts with it (jest-junit writes the suite title in both). A retry is read from the case itself: the Surefire elements
 * {@code flakyFailure}, {@code flakyError}, {@code rerunFailure} and {@code rerunError} and the element {@code rerun} count
 * failed attempts before the final one.
 */
public final class JUnitXmlReader {

    /** One element {@code testcase} as read. */
    public record XmlCase(TestCaseKey key, String name, String file, TestOutcome outcome, int failedAttempts, Long durationMs,
            String message, long line) {
    }

    private static final String TESTCASE = "testcase";

    /** The elements of a case that stand for an attempt that failed before the final one. */
    private static final Set<String> RETRIES = Set.of("flakyFailure", "flakyError", "rerunFailure", "rerunError", "rerun");

    private JUnitXmlReader() {
    }

    /** Reads every case of {@code content} into {@code sink}, in the order of the file; returns how many there were. */
    public static int read(InputStream content, Consumer<XmlCase> sink) {
        XMLStreamReader xml;
        try {
            xml = factory().createXMLStreamReader(content);
        } catch (XMLStreamException unreadable) {
            throw refusal(unreadable, IngestProblem.MALFORMED_XML, 0);
        }
        Walk walk = new Walk(sink);
        try {
            while (xml.hasNext()) {
                walk.event(xml, xml.next());
            }
            xml.close();
        } catch (XMLStreamException broken) {
            long line = broken.getLocation() == null ? walk.line : broken.getLocation().getLineNumber();
            throw refusal(broken, IngestProblem.MALFORMED_XML, line);
        }
        if (!walk.rooted) {
            throw new IngestFormatException(IngestProblem.NOT_JUNIT, 0);
        }
        return walk.cases;
    }

    private static XMLInputFactory factory() {
        XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, false);
        factory.setProperty(XMLInputFactory.IS_COALESCING, false);
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        return factory;
    }

    /** A limit or a refusal of a lower layer passes as it is; anything else is the problem given, with no text of the cause. */
    private static IngestFormatException refusal(Throwable thrown, IngestProblem problem, long line) {
        for (Throwable t = thrown; t != null; t = t.getCause()) {
            if (t instanceof IngestFormatException own) {
                return own;
            }
            if (t instanceof java.nio.charset.CharacterCodingException || t instanceof java.io.CharConversionException) {
                return new IngestFormatException(IngestProblem.BAD_ENCODING, line);
            }
        }
        return new IngestFormatException(problem, line);
    }

    /** The state of the pass. */
    private static final class Walk {

        private final Consumer<XmlCase> sink;
        private int depth;
        private boolean rooted;
        private int cases;
        private long line;
        private Open open;

        Walk(Consumer<XmlCase> sink) {
            this.sink = sink;
        }

        void event(XMLStreamReader xml, int event) {
            line = xml.getLocation() == null ? line : xml.getLocation().getLineNumber();
            switch (event) {
                case XMLStreamConstants.DTD -> throw new IngestFormatException(IngestProblem.DOCTYPE, line);
                case XMLStreamConstants.ENTITY_REFERENCE -> throw new IngestFormatException(IngestProblem.MALFORMED_XML, line);
                case XMLStreamConstants.START_ELEMENT -> start(xml);
                case XMLStreamConstants.END_ELEMENT -> end();
                case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA, XMLStreamConstants.SPACE -> text(xml);
                default -> {
                    // comments, processing instructions and the document events carry nothing of a test
                }
            }
        }

        private void start(XMLStreamReader xml) {
            depth++;
            if (depth > IngestLimits.MAX_XML_DEPTH) {
                throw new IngestFormatException(IngestProblem.TOO_DEEP, line);
            }
            if (xml.getAttributeCount() > IngestLimits.MAX_XML_ATTRIBUTES) {
                throw new IngestFormatException(IngestProblem.TOO_MANY_ATTRIBUTES, line);
            }
            String name = xml.getLocalName();
            if (depth == 1) {
                if (!"testsuites".equals(name) && !"testsuite".equals(name)) {
                    throw new IngestFormatException(IngestProblem.NOT_JUNIT, line);
                }
                rooted = true;
                return;
            }
            if (open == null) {
                if (TESTCASE.equals(name)) {
                    if (++cases > IngestLimits.MAX_CASES) {
                        throw new IngestFormatException(IngestProblem.TOO_MANY_CASES, line);
                    }
                    open = new Open(depth, line, attribute(xml, "classname"), attribute(xml, "name"),
                            attribute(xml, "file"), attribute(xml, "time"));
                }
                return;
            }
            if (depth == open.depth + 1) {
                open.child(name, attribute(xml, "message"), depth);
            }
        }

        private void end() {
            if (open != null) {
                if (depth == open.depth) {
                    sink.accept(open.finish());
                    open = null;
                } else if (depth == open.textDepth) {
                    open.closeText();
                }
            }
            depth--;
        }

        private void text(XMLStreamReader xml) {
            if (open != null && open.textDepth == depth) {
                open.append(xml.getTextCharacters(), xml.getTextStart(), xml.getTextLength());
            }
        }

        private static String attribute(XMLStreamReader xml, String name) {
            for (int i = 0; i < xml.getAttributeCount(); i++) {
                if (Objects.equals(name, xml.getAttributeLocalName(i))) {
                    return xml.getAttributeValue(i);
                }
            }
            return null;
        }
    }

    /** A case being read. */
    private static final class Open {

        private final int depth;
        private final long line;
        private final String classname;
        private final String name;
        private final String file;
        private final String time;
        private TestOutcome outcome = TestOutcome.PASS;
        private int failedAttempts;
        private String message;
        private String retryMessage;
        private int textDepth = -1;
        private boolean textForFinal;
        private StringBuilder text;

        Open(int depth, long line, String classname, String name, String file, String time) {
            this.depth = depth;
            this.line = line;
            this.classname = classname;
            this.name = name;
            this.file = file;
            this.time = time;
        }

        void child(String element, String messageAttribute, int at) {
            boolean last;
            if ("failure".equals(element)) {
                last = outcome(TestOutcome.FAIL);
            } else if ("error".equals(element)) {
                last = outcome(TestOutcome.ERROR);
            } else if ("skipped".equals(element)) {
                last = outcome(TestOutcome.SKIP);
            } else if (RETRIES.contains(element)) {
                failedAttempts++;
                last = false;
            } else {
                return;
            }
            String said = firstLine(messageAttribute);
            if (said != null) {
                remember(last, said);
            } else {
                textDepth = at;
                textForFinal = last;
                text = new StringBuilder();
            }
        }

        private boolean outcome(TestOutcome found) {
            if (outcome == TestOutcome.PASS || rank(found) > rank(outcome)) {
                outcome = found;
            }
            return true;
        }

        void append(char[] chars, int start, int length) {
            int room = IngestLimits.MAX_TEXT_CHARS - text.length();
            if (room > 0) {
                text.append(chars, start, Math.min(room, length));
            }
        }

        void closeText() {
            String said = firstLine(text.toString());
            if (said != null) {
                remember(textForFinal, said);
            }
            textDepth = -1;
            text = null;
        }

        private void remember(boolean last, String said) {
            if (last && message == null) {
                message = said;
            } else if (!last && retryMessage == null) {
                retryMessage = said;
            }
        }

        XmlCase finish() {
            if (name == null || name.isBlank()) {
                throw new IngestFormatException(IngestProblem.BAD_FIELD, line, "name");
            }
            String testName = name.strip();
            String owner = classname == null ? "" : classname.strip();
            String keyText = owner.isEmpty() || testName.startsWith(owner + " ") || Objects.equals(testName, owner)
                    ? testName : owner + "." + testName;
            TestCaseKey key;
            try {
                key = TestCaseKey.of(keyText, TESTCASE);
            } catch (ValidationException | IllegalArgumentException refused) {
                throw new IngestFormatException(IngestProblem.BAD_KEY, line);
            }
            return new XmlCase(key, clipped(TestCaseKey.withoutLedgerIds(testName), TestCaseText.MAX_TITLE),
                    path(file), outcome, Math.min(failedAttempts, 99), millis(time),
                    clipped(TestCaseKey.withoutLedgerIds(message != null ? message : retryMessage),
                            TestResultsOperation.MAX_MESSAGE), line);
        }

        private static int rank(TestOutcome outcome) {
            return switch (outcome) {
                case ERROR -> 3;
                case FAIL -> 2;
                case SKIP -> 1;
                case PASS -> 0;
            };
        }
    }

    /** The first line of a text that is not blank, or null. */
    static String firstLine(String text) {
        if (text == null) {
            return null;
        }
        for (String line : text.lines().limit(64).toList()) {
            if (!line.isBlank()) {
                return line.strip();
            }
        }
        return null;
    }

    /** At most {@code max} code points of a text. */
    static String clipped(String text, int max) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String value = text.strip();
        return value.codePointCount(0, value.length()) <= max ? value
                : value.substring(0, value.offsetByCodePoints(0, max));
    }

    private static String path(String file) {
        String value = clipped(TestCaseKey.withoutLedgerIds(file), Integer.MAX_VALUE);
        return value == null || value.codePointCount(0, value.length()) > TestSyncOperation.MAX_PATH ? null : value;
    }

    /** The time of a case in seconds, as JUnit XML writes it (a decimal, sometimes with group commas), in milliseconds. */
    static Long millis(String seconds) {
        if (seconds == null || seconds.isBlank() || seconds.length() > 40) {
            return null;
        }
        try {
            BigDecimal value = new BigDecimal(seconds.strip().replace(",", "")).movePointRight(3);
            return value.signum() < 0 || value.compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) > 0 ? null
                    : value.longValue();
        } catch (NumberFormatException notANumber) {
            return null;
        }
    }
}
