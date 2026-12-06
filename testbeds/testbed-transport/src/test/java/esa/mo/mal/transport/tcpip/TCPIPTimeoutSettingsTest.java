/* ----------------------------------------------------------------------------
 * Copyright (C) 2014      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO TCP/IP Transport Framework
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
package esa.mo.mal.transport.tcpip;

import java.util.HashMap;
import java.util.Map;
import org.ccsds.moims.mo.mal.MALException;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * The send timeouts are settings, each of which can be disabled: the result
 * timeout (how long a send waits for its write) and the admission timeout (how
 * long a send waits for capacity). How a send uses them is tested with the
 * transport base class, in mal-impl.
 */
public class TCPIPTimeoutSettingsTest {

    /**
     * The transport takes its encoding from this property when created.
     */
    @BeforeClass
    public static void selectEncoding() {
        System.setProperty("org.ccsds.moims.mo.mal.encoding.protocol.maltcp",
                "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory");
    }

    @Test
    public void resultTimeoutPropertyIsParsed() throws Exception {
        assertEquals("the transport's long-standing default", 10000,
                transport(TCPIPTransport.PROPERTY_RESULT_TIMEOUT, null).resultTimeoutMillis());
        assertEquals(2500, transport(TCPIPTransport.PROPERTY_RESULT_TIMEOUT, "2500")
                .resultTimeoutMillis());
        assertEquals("zero disables", -1, transport(TCPIPTransport.PROPERTY_RESULT_TIMEOUT, "0")
                .resultTimeoutMillis());
        assertEquals("negative disables", -1, transport(TCPIPTransport.PROPERTY_RESULT_TIMEOUT, "-5")
                .resultTimeoutMillis());
        try {
            transport(TCPIPTransport.PROPERTY_RESULT_TIMEOUT, "soon");
            fail("a non-numeric timeout must be rejected");
        } catch (MALException expected) {
            assertTrue(expected.getMessage().contains("resulttimeout"));
        }
    }

    @Test
    public void timeoutPropertiesAreParsed() throws Exception {
        assertEquals(10000, transport(TCPIPTransport.PROPERTY_ADMISSION_TIMEOUT, null)
                .admissionTimeoutMillis());
        assertEquals(2500, transport(TCPIPTransport.PROPERTY_ADMISSION_TIMEOUT, "2500")
                .admissionTimeoutMillis());
        assertEquals("zero disables", -1, transport(TCPIPTransport.PROPERTY_ADMISSION_TIMEOUT, "0")
                .admissionTimeoutMillis());
        assertEquals("negative disables", -1, transport(TCPIPTransport.PROPERTY_ADMISSION_TIMEOUT, "-5")
                .admissionTimeoutMillis());
        try {
            transport(TCPIPTransport.PROPERTY_ADMISSION_TIMEOUT, "soon");
            fail("a non-numeric timeout must be rejected");
        } catch (MALException expected) {
            assertTrue(expected.getMessage().contains("admissiontimeout"));
        }
    }

    private static TCPIPTransport transport(final String property, final String value)
            throws MALException {
        final Map<String, String> props = new HashMap<String, String>();
        if (value != null) {
            props.put(property, value);
        }
        return new TCPIPTransport("maltcp", '/', true, props);
    }
}
