/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO Encoder - XML
 * ----------------------------------------------------------------------------
 * Licensed under the European Space Agency Public License, Version 2.0
 * You may not use this file except in compliance with the License.
 *
 * Except as expressly set forth in this License, the Software is provided to
 * You on an "as is" basis and without warranties of any kind, including without
 * limitation merchantability, fitness for a particular purpose, absence of
 * defects or errors, accuracy or non-infringement of intellectual property rights.
 *
 * See the License for the specific language governing permissions and
 * limitations under the License.
 * ----------------------------------------------------------------------------
 */
package esa.mo.mal.encoder.xml;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Random;
import org.ccsds.moims.mo.mal.MALContextFactory;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALHelper;
import org.ccsds.moims.mo.mal.encoding.MALElementOutputStream;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Element;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.IdentifierList;
import org.ccsds.moims.mo.mal.structures.NamedValue;
import org.ccsds.moims.mo.mal.structures.StringList;
import org.ccsds.moims.mo.mal.structures.Union;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Tests that texts and Blobs arrive as they were sent. An XML parser may hand
 * over a text in several pieces: it starts a new one at each reference, such as
 * {@code &lt;}, and whenever it reads the next block of the document.
 */
public class XMLTextTest {

    private static final String ROCKET = "\uD83D\uDE80";

    @BeforeClass
    public static void setUpClass() {
        MALContextFactory.getElementsRegistry().loadFullArea(MALHelper.MAL_AREA);
    }

    @Test
    public void aTextArrivesAsItWasSent() throws MALException {
        assertArrives("");
        assertArrives("a<b & c>d");
        assertArrives("a]]>b<![CDATA[c]]>d<!-- e -->f&amp;g&#65;h");
        assertArrives("\u03BB \u4E2D\u6587 " + ROCKET + " a");
    }

    @Test
    public void aLongTextArrivesWhole() throws MALException {
        assertArrives("0123456789".repeat(100000));
        assertArrives(("a<&>\r\u4E2D" + ROCKET).repeat(30000));
    }

    /**
     * The parser of Java 24 and later allows only 100,000 references, such as
     * {@code &lt;}, in a document. Older versions get the same limits here.
     */
    @Test
    public void aTextWithManyReferencesArrivesWhole() throws MALException {
        String[] limits = {"jdk.xml.maxGeneralEntitySizeLimit", "jdk.xml.totalEntitySizeLimit"};
        for (String limit : limits) {
            System.setProperty(limit, "100000");
        }

        try {
            assertArrives("<".repeat(100001));
        } finally {
            for (String limit : limits) {
                System.clearProperty(limit);
            }
        }
    }

    /**
     * With entities of its own, a small document could become a text that fills
     * the memory.
     */
    @Test(expected = MALException.class)
    public void anEntityOfTheDocumentIsRefused() throws MALException {
        String document = "<!DOCTYPE Body [<!ENTITY a \"b\">]><Body><Identifier>&a;</Identifier></Body>";
        new XMLStreamReader(new ByteArrayInputStream(document.getBytes(StandardCharsets.UTF_8))).decodeIdentifier();
    }

    @Test
    public void theWhiteSpaceOfATextIsKept() throws MALException {
        for (String text : new String[]{" ", "\n", "\t ", "  a  ", "\na\n", "\r", "a\r\nb\rc\n"}) {
            assertArrives(text);
        }
    }

    @Test
    public void aLongBlobArrivesWhole() throws MALException {
        for (int length : new int[]{0, 1, 16000, 1000000}) {
            byte[] octets = new byte[length];
            new Random(length).nextBytes(octets);
            Blob received = (Blob) sendAndReceive(new Blob(octets));
            assertNotNull("The Blob of " + length + " octets is null", received);
            assertArrayEquals(octets, received.getValue());
        }
    }

    /**
     * Another writer can use CDATA sections and any reference for the same text.
     * A comment is not a part of it.
     */
    @Test
    public void aTextOfAnotherWriterIsReadWhole() throws MALException {
        XMLStreamReader reader = reader("<Identifier>a<![CDATA[<b>]]>&#99;<!-- no --> &lt;d</Identifier>"
                + "<Identifier>next</Identifier>");

        assertEquals("a<b>c <d", reader.decodeIdentifier().getValue());
        assertEquals("next", reader.decodeIdentifier().getValue());
    }

    /**
     * Another writer can indent the elements.
     */
    @Test
    public void theWhiteSpaceBetweenElementsIsNotAText() throws MALException {
        XMLStreamReader reader = reader("\n  <Name>\n    <Identifier>a</Identifier>\n  </Name>"
                + "\n  <Name>\n    <Identifier></Identifier>\n  </Name>"
                + "\n  <Name>\n    <Identifier xsi:nil=\"true\"/>\n  </Name>"
                + "\n  <Identifier>b</Identifier>\n");

        assertEquals("a", reader.decodeNullableIdentifier().getValue());
        assertEquals("", reader.decodeNullableIdentifier().getValue());
        assertNull(reader.decodeNullableIdentifier());
        assertEquals("b", reader.decodeNullableIdentifier().getValue());
    }

    /**
     * Sends a text in the fields of different types, followed by another one in
     * the lists.
     */
    private static void assertArrives(String text) throws MALException {
        Identifier identifier = new Identifier(text);
        IdentifierList identifiers = new IdentifierList();
        identifiers.add(identifier);
        identifiers.add(new Identifier("next"));
        StringList strings = new StringList();
        strings.add(text);
        strings.add("next");

        for (Element element : new Element[]{identifier, new Union(text), identifiers, strings,
            new NamedValue(identifier, new Union(text))}) {
            Element received = sendAndReceive(element);

            if (!element.equals(received)) {
                fail(element.getClass().getSimpleName() + " was sent as " + summary(element)
                        + ", and arrived as " + summary(received));
            }
        }
    }

    private static String summary(Element element) {
        String text = String.valueOf(element).replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
        return "'" + text.substring(0, Math.min(60, text.length())) + "' (" + text.length() + ")";
    }

    private static Element sendAndReceive(Element element) throws MALException {
        XMLStreamFactory factory = new XMLStreamFactory();
        ByteArrayOutputStream sent = new ByteArrayOutputStream();
        MALElementOutputStream output = factory.createOutputStream(sent);
        output.writeElement(element, null);
        output.close();

        return factory.createInputStream(new ByteArrayInputStream(sent.toByteArray()))
                .readElement(element.createElement(), null);
    }

    private static XMLStreamReader reader(String elements) {
        String document = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<malxml:Body xmlns:malxml=\"http://www.ccsds.org/schema/malxml/MAL\""
                + " xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\">" + elements + "</malxml:Body>";
        return new XMLStreamReader(new ByteArrayInputStream(document.getBytes(StandardCharsets.UTF_8)));
    }
}
