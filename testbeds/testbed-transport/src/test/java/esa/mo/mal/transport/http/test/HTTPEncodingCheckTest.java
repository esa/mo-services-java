/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO HTTP Transport Framework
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
package esa.mo.mal.transport.http.test;

import esa.mo.mal.impl.transport.ChainTransport;
import esa.mo.mal.transport.http.HTTPBinding;
import java.util.HashMap;
import java.util.Map;
import org.ccsds.moims.mo.mal.MALException;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import org.junit.Test;

/**
 * Tests that the NoEncoding binding mode, which carries the MAL header in the
 * message body only, rejects an encoding that does not write the header when
 * the transport is initialised.
 */
public class HTTPEncodingCheckTest {

    private static final String ENCODING_PROPERTY = "org.ccsds.moims.mo.mal.encoding.protocol.malhttp";
    private static final String XML = "esa.mo.mal.encoder.xml.XMLStreamFactory";
    private static final String[] HEADER_ENCODINGS = {
        "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory",
        "esa.mo.mal.encoder.binary.variable.VariableBinaryStreamFactory",
        "esa.mo.mal.encoder.binary.split.SplitBinaryStreamFactory"};

    @Test
    public void noEncodingWithAnEncodingThatOmitsTheHeaderIsRejected() throws Exception {
        try {
            create("NoEncoding", XML).close();
            fail("the XML encoding writes no MAL header, so NoEncoding must be rejected");
        } catch (MALException ex) {
            assertTrue(ex.getMessage(), ex.getMessage().contains(XML));
        }
    }

    @Test
    public void noEncodingWithAnEncodingThatWritesTheHeaderIsAccepted() throws Exception {
        for (final String encoding : HEADER_ENCODINGS) {
            create("NoEncoding", encoding).close();
        }
    }

    @Test
    public void theHeaderModesAcceptAnEncodingThatOmitsTheHeader() throws Exception {
        create("NoResponse", XML).close();
        create("RequestResponse", XML).close();
    }

    private static ChainTransport create(final String bindingMode, final String encoding)
            throws MALException {
        // The transport takes its encoding from this property when created.
        final String previous = System.setProperty(ENCODING_PROPERTY, encoding);
        try {
            final Map<String, String> properties = new HashMap<String, String>();
            properties.put("org.ccsds.moims.mo.mal.transport.http.host", "127.0.0.1");
            properties.put("org.ccsds.moims.mo.mal.transport.http.bindingmode", bindingMode);
            final ChainTransport transport = new ChainTransport("malhttp",
                    new HTTPBinding('/', false, properties), properties);
            // The binding checks the encoding when it is opened.
            transport.init();
            return transport;
        } finally {
            if (previous == null) {
                System.clearProperty(ENCODING_PROPERTY);
            } else {
                System.setProperty(ENCODING_PROPERTY, previous);
            }
        }
    }
}
