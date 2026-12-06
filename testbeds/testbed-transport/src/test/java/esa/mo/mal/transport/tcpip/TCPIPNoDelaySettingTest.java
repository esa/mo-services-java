/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * The TCP_NODELAY setting: off unless set, and applied to both ends of a
 * connection when set.
 */
public class TCPIPNoDelaySettingTest {

    /**
     * The transport takes its encoding from this property when created.
     */
    @BeforeClass
    public static void selectEncoding() {
        System.setProperty("org.ccsds.moims.mo.mal.encoding.protocol.maltcp",
                "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory");
    }

    @Test
    public void thePropertyDefaultsToOff() throws Exception {
        final Map<String, String> props = new HashMap<>();
        assertFalse(TCPIPTransport.booleanProperty(null, TCPIPTransport.PROPERTY_TCP_NO_DELAY, false));
        assertFalse(TCPIPTransport.booleanProperty(props, TCPIPTransport.PROPERTY_TCP_NO_DELAY, false));
        props.put(TCPIPTransport.PROPERTY_TCP_NO_DELAY, " ");
        assertFalse(TCPIPTransport.booleanProperty(props, TCPIPTransport.PROPERTY_TCP_NO_DELAY, false));
        props.put(TCPIPTransport.PROPERTY_TCP_NO_DELAY, "TRUE");
        assertTrue(TCPIPTransport.booleanProperty(props, TCPIPTransport.PROPERTY_TCP_NO_DELAY, false));
        props.put(TCPIPTransport.PROPERTY_TCP_NO_DELAY, "false");
        assertFalse(TCPIPTransport.booleanProperty(props, TCPIPTransport.PROPERTY_TCP_NO_DELAY, false));
        props.put(TCPIPTransport.PROPERTY_TCP_NO_DELAY, "yes");
        try {
            TCPIPTransport.booleanProperty(props, TCPIPTransport.PROPERTY_TCP_NO_DELAY, false);
            fail("an invalid value is rejected");
        } catch (MALException expected) {
            assertTrue(expected.getMessage().contains("tcpnodelay"));
        }
    }

    @Test
    public void theTransportReadsTheProperty() throws Exception {
        final Map<String, String> props = new HashMap<>();
        assertFalse(new TCPIPTransport("maltcp", '/', true, props).tcpNoDelay());
        props.put(TCPIPTransport.PROPERTY_TCP_NO_DELAY, "true");
        assertTrue(new TCPIPTransport("maltcp", '/', true, props).tcpNoDelay());
    }

    @Test(timeout = 30000)
    public void theDriverAppliesTheSettingToBothEnds() throws Exception {
        for (final boolean noDelay : new boolean[]{false, true}) {
            final BlockingQueue<TCPIPLink> accepted = new ArrayBlockingQueue<>(1);
            final TCPIPLinkDriver server = TCPIPLinkDriver.server(new InetSocketAddress("127.0.0.1", 0))
                    .withTcpNoDelay(noDelay);
            final TCPIPLinkDriver client = TCPIPLinkDriver.client().withTcpNoDelay(noDelay);
            try {
                server.listen((source, frame) -> accepted.offer((TCPIPLink) source));
                client.listen((source, frame) -> {
                });
                final TCPIPLink link = (TCPIPLink) client.connect(
                        new URI("maltcp://127.0.0.1:" + server.localPort()),
                        Collections.<String, Object>emptyMap());
                link.send(ByteBuffer.wrap(new byte[]{0, 0, 0, 5, 1}));
                final TCPIPLink inbound = accepted.poll(10, TimeUnit.SECONDS);
                assertEquals("client end", noDelay, link.socket().getTcpNoDelay());
                assertEquals("server end", noDelay, inbound.socket().getTcpNoDelay());
            } finally {
                client.close();
                server.close();
            }
        }
    }
}
