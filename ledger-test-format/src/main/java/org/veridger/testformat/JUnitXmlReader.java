// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testformat;

import java.io.InputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import javax.xml.XMLConstants;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.value.TestCaseId;

/**
 * Reads the test cases of a JUnit XML file (Maven Surefire, Gradle, jest-junit, the junit reporter of Vitest, pytest
 * {@code --junitxml}) in one streaming pass. The parser reads no DTD and no external entity and refuses a document type, so an
 * entity expansion (billion laughs) or an external entity (XXE) never runs; it refuses a file deeper than
 * {@link IngestLimits#MAX_XML_DEPTH}, an element with more than {@link IngestLimits#MAX_XML_ATTRIBUTES} attributes and more than
 * {@link IngestLimits#MAX_CASES} cases, and it keeps at most {@link IngestLimits#MAX_TEXT_CHARS} characters of a text. The
 * output of a test ({@code system-out}, {@code system-err}) and the stack trace are never kept: of a failure only its message,
 * or the first line of its text, is.
 *
 * <p>The name of a test is {@code classname.name}, or {@code name} alone when the class name is empty or the name already
 * starts with it (jest-junit writes the suite title in both). The numbers of the cases it checks stand in its property
 * {@value #CASE_ID_PROPERTY}, separated by commas. A retry is read from the case itself: the Surefire elements
 * {@code flakyFailure}, {@code flakyError}, {@code rerunFailure} and {@code rerunError} and the element {@code rerun} each stand for
 * one more attempt that failed.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class JUnitXmlReader {

    /** The property of a {@code testcase} that holds the numbers of the cases it checks. */
    public static final String CASE_ID_PROPERTY = "veridger.case_id";

    /** One attempt of a test that failed, and what it said. */
    public record FailedAttempt(TestOutcome outcome, @Nullable String message) {
    }

    /**
     * One element {@code testcase} as read: the result of a test and the numbers of the cases it checks, none without one.
     *
     * @param outcome        what the test itself came to, apart from the attempts below
     * @param failedAttempts the other attempts that the element tells of: those before a pass or a skip, or those that ran again
     *                       after a failure
     * @param message        what the test said with this outcome
     */
    public record XmlCase(String name, List<String> caseIds, TestOutcome outcome, List<FailedAttempt> failedAttempts,
            @Nullable Long durationMs, @Nullable String message, long line) {

        public XmlCase {
            caseIds = List.copyOf(caseIds);
            failedAttempts = List.copyOf(failedAttempts);
        }
    }

    private static final String TESTCASE = "testcase";
    private static final String PROPERTIES = "properties";
    private static final String PROPERTY = "property";

    /** The elements of a case that tell its own outcome; a case without one passed. */
    private static final Map<String, TestOutcome> OUTCOMES = Map.of("failure", TestOutcome.FAIL, "error", TestOutcome.ERROR,
            "skipped", TestOutcome.SKIP);

    /** The elements of a case that stand for one more attempt that failed; {@code rerun} does not say how. */
    private static final Map<String, TestOutcome> RETRIES = Map.of("flakyFailure", TestOutcome.FAIL, "flakyError", TestOutcome.ERROR,
            "rerunFailure", TestOutcome.FAIL, "rerunError", TestOutcome.ERROR, "rerun", TestOutcome.FAIL);

    /** Reads every case of {@code content} into {@code sink}, in the order of the file; returns how many there were. */
    public static int read(InputStream content, Consumer<XmlCase> sink) {
        XMLStreamReader xml;
        try {
            xml = factory().createXMLStreamReader(content);
        } catch (XMLStreamException unreadable) {
            throw refusal(unreadable, 0);
        }
        Walk walk = new Walk(sink);
        try {
            try {
                while (xml.hasNext()) {
                    walk.event(xml, xml.next());
                }
            } finally {
                xml.close();
            }
        } catch (XMLStreamException broken) {
            long line = broken.getLocation() == null ? walk.line : broken.getLocation().getLineNumber();
            throw refusal(broken, line);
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
    private static IngestFormatException refusal(Throwable thrown, long line) {
        for (Throwable t = thrown; t != null; t = t.getCause()) {
            if (t instanceof IngestFormatException own) {
                return own;
            }
            if (t instanceof java.nio.charset.CharacterCodingException || t instanceof java.io.CharConversionException) {
                return new IngestFormatException(IngestProblem.BAD_ENCODING, line);
            }
        }
        return new IngestFormatException(IngestProblem.MALFORMED_XML, line);
    }

    /** The state of the pass. */
    @RequiredArgsConstructor
    private static final class Walk {

        private final Consumer<XmlCase> sink;
        private int depth;
        private boolean rooted;
        private int cases;
        private long line;
        private @Nullable Open open;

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
                            attribute(xml, "time"));
                }
                return;
            }
            if (depth == open.depth + 1) {
                open.inProperties = PROPERTIES.equals(name);
                open.child(name, attribute(xml, "message"), depth);
            } else if (depth == open.depth + 2 && open.inProperties && PROPERTY.equals(name)
                    && CASE_ID_PROPERTY.equals(attribute(xml, "name"))) {
                open.caseIds(attribute(xml, "value"), line);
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

        private static @Nullable String attribute(XMLStreamReader xml, String name) {
            for (int i = 0; i < xml.getAttributeCount(); i++) {
                if (Objects.equals(name, xml.getAttributeLocalName(i))) {
                    return xml.getAttributeValue(i);
                }
            }
            return null;
        }
    }

    /** A case being read. */
    @RequiredArgsConstructor
    private static final class Open {

        private final int depth;
        private final long line;
        private final @Nullable String classname;
        private final @Nullable String name;
        private final @Nullable String time;
        private final List<String> caseIds = new ArrayList<>();
        private boolean inProperties;
        private TestOutcome outcome = TestOutcome.PASS;
        private @Nullable String message;
        private final List<FailedAttempt> failedAttempts = new ArrayList<>();
        private int textDepth = -1;
        /** The element whose text is read, because it has no message. */
        private String textOf = "";
        private @Nullable StringBuilder text;

        /** Reads the numbers of one property; a text that is no number and a number given twice are refused. */
        void caseIds(@Nullable String value, long at) {
            for (String part : value == null ? List.of("") : List.of(value.split(",", -1))) {
                String caseId = part.strip();
                if (!TestCaseId.isValid(caseId) || caseIds.contains(caseId)
                        || caseIds.size() >= TestNdjsonReader.MAX_CASE_IDS) {
                    throw new IngestFormatException(IngestProblem.BAD_KEY, at, CASE_ID_PROPERTY);
                }
                caseIds.add(caseId);
            }
        }

        void child(String element, @Nullable String messageAttribute, int at) {
            if (!OUTCOMES.containsKey(element) && !RETRIES.containsKey(element)) {
                return;
            }
            String said = firstLine(messageAttribute);
            if (said != null) {
                remember(element, said);
            } else {
                textDepth = at;
                textOf = element;
                text = new StringBuilder();
            }
        }

        void append(char[] chars, int start, int length) {
            StringBuilder buffer = Objects.requireNonNull(text);
            int room = IngestLimits.MAX_TEXT_CHARS - buffer.length();
            if (room > 0) {
                buffer.append(chars, start, Math.min(room, length));
            }
        }

        void closeText() {
            remember(textOf, firstLine(Objects.requireNonNull(text).toString()));
            textDepth = -1;
            text = null;
        }

        /** Keeps what an element tells; of several outcomes of the case the gravest one counts, with a message of its own. */
        private void remember(String element, @Nullable String said) {
            String kept = ResultMessage.of(said);
            TestOutcome retried = RETRIES.get(element);
            if (retried != null) {
                if (failedAttempts.size() < TestCaseResult.MAX_ATTEMPTS) {
                    failedAttempts.add(new FailedAttempt(retried, kept));
                }
                return;
            }
            TestOutcome found = Objects.requireNonNull(OUTCOMES.get(element));
            if (rank(found) > rank(outcome)) {
                outcome = found;
                message = kept;
            } else if (found == outcome && message == null) {
                message = kept;
            }
        }

        XmlCase finish() {
            if (name == null || name.isBlank()) {
                throw new IngestFormatException(IngestProblem.BAD_FIELD, line, "name");
            }
            String testName = name.strip();
            String owner = classname == null ? "" : classname.strip();
            String fullName = owner.isEmpty() || testName.startsWith(owner + " ") || Objects.equals(testName, owner)
                    ? testName : owner + "." + testName;
            return new XmlCase(TestNames.clean(fullName), caseIds, outcome, failedAttempts, millis(time), message, line);
        }
    }

    /** How much an outcome weighs among what one attempt reports, and among the attempts of a test that never passed. */
    static int rank(TestOutcome outcome) {
        return switch (outcome) {
            case ERROR -> 3;
            case FAIL -> 2;
            case SKIP -> 1;
            case PASS -> 0;
        };
    }

    /** The first line of a text that is not blank, or null. */
    static @Nullable String firstLine(@Nullable String text) {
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

    /**
     * The time of a case in seconds, as JUnit XML writes it (a decimal, sometimes with group commas), in milliseconds; null when it
     * says none, which is no reason to refuse the results of the file. An exponent may name a number that Java cannot hold.
     */
    static @Nullable Long millis(@Nullable String seconds) {
        if (seconds == null || seconds.isBlank() || seconds.length() > 40) {
            return null;
        }
        try {
            BigDecimal value = new BigDecimal(seconds.strip().replace(",", "")).movePointRight(3);
            return value.signum() < 0 || value.compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) > 0 ? null
                    : value.longValue();
        } catch (NumberFormatException | ArithmeticException notATime) {
            return null;
        }
    }
}
