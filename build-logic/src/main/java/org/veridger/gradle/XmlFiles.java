// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import javax.xml.stream.XMLInputFactory;

/** How the build reads an XML file: with the parser of the JDK, which loads no document type and no outside entity. */
final class XmlFiles {

    private XmlFiles() {
    }

    static XMLInputFactory factory() {
        XMLInputFactory factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        return factory;
    }
}
