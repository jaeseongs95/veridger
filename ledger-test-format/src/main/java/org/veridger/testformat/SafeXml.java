// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testformat;

import java.io.CharConversionException;
import java.nio.charset.CharacterCodingException;
import java.util.Objects;
import javax.xml.XMLConstants;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamReader;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/** How the XML of other tools is parsed: no DTD, no external entity and no expansion, within the depth and width of {@link IngestLimits}. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class SafeXml {

    static XMLInputFactory factory() {
        XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, false);
        factory.setProperty(XMLInputFactory.IS_COALESCING, false);
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        return factory;
    }

    /** Refuses an element that is nested too deep or has too many attributes. */
    static void requireBounds(XMLStreamReader xml, int depth, long line) {
        if (depth > IngestLimits.MAX_XML_DEPTH) {
            throw new IngestFormatException(IngestProblem.TOO_DEEP, line);
        }
        if (xml.getAttributeCount() > IngestLimits.MAX_XML_ATTRIBUTES) {
            throw new IngestFormatException(IngestProblem.TOO_MANY_ATTRIBUTES, line);
        }
    }

    /** A limit or a refusal of a lower layer passes as it is; anything else is the problem given, with no text of the cause. */
    static IngestFormatException refusal(Throwable thrown, long line) {
        for (Throwable t = thrown; t != null; t = t.getCause()) {
            if (t instanceof IngestFormatException own) {
                return own;
            }
            if (t instanceof CharacterCodingException || t instanceof CharConversionException) {
                return new IngestFormatException(IngestProblem.BAD_ENCODING, line);
            }
        }
        return new IngestFormatException(IngestProblem.MALFORMED_XML, line);
    }

    /** The value of the attribute of that local name, or null. */
    static @Nullable String attribute(XMLStreamReader xml, String name) {
        for (int i = 0; i < xml.getAttributeCount(); i++) {
            if (Objects.equals(name, xml.getAttributeLocalName(i))) {
                return xml.getAttributeValue(i);
            }
        }
        return null;
    }
}
