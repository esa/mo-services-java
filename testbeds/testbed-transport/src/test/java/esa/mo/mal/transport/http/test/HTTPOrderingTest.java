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
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.ccsds.moims.mo.mal.MALSendOperation;
import org.ccsds.moims.mo.mal.MOErrorException;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALMessageListener;
import org.ccsds.moims.mo.mal.transport.chain.OrderSeq;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Tests that, with ordering on at both ends, the messages of one flow are
 * delivered in send order over HTTP, in every binding mode. Each message is
 * its own HTTP request, on its own connection, and the server reads requests
 * on parallel threads, so they can arrive out of order; the receiver's inbound
 * chain restores the order. The MAL dispatches the messages of different
 * transactions in parallel, so the messages share one transaction.
 */
public class HTTPOrderingTest {

    private static final int COUNT = 300;
    private static final String PREFIX = "org.ccsds.moims.mo.mal.transport.http.";
    private static final String ENCODING_PROPERTY = "org.ccsds.moims.mo.mal.encoding.protocol.malhttp";
    private static final String XML = "esa.mo.mal.encoder.xml.XMLStreamFactory";
    /**
     * The NoEncoding mode sends the whole message in the body, so it needs an
     * encoding that writes the MAL header; the XML encoding leaves the header
     * to the HTTP headers.
     */
    private static final String BINARY = "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory";

    @BeforeClass
    public static void setUpClass() throws Exception {
        TestArea.register();
    }

    @Test(timeout = 120000)
    public void aFlowIsDeliveredInOrderWithoutHttpHeaderEncoding() throws Exception {
        assertFlowOrder("NoEncoding", BINARY);
    }

    @Test(timeout = 120000)
    public void aFlowIsDeliveredInOrderWithHttpRequestsOnly() throws Exception {
        assertFlowOrder("NoResponse", XML);
    }

    @Test(timeout = 120000)
    public void aFlowIsDeliveredInOrderWithHttpRequestsAndResponses() throws Exception {
        assertFlowOrder("RequestResponse", XML);
    }

    private static void assertFlowOrder(final String bindingMode, final String encoding)
            throws Exception {
        // Each transport takes its encoding from this property when created.
        final String previous = System.setProperty(ENCODING_PROPERTY, encoding);
        final ChainTransport provider;
        final ChainTransport consumer;
        try {
            provider = transport(bindingMode);
            consumer = transport(bindingMode);
        } finally {
            if (previous == null) {
                System.clearProperty(ENCODING_PROPERTY);
            } else {
                System.setProperty(ENCODING_PROPERTY, previous);
            }
        }
        try {
            final List<Integer> received = new CopyOnWriteArrayList<Integer>();
            final List<Boolean> sequenceVisible = new CopyOnWriteArrayList<Boolean>();
            final CountDownLatch all = new CountDownLatch(COUNT);
            final MALEndpoint providerEndpoint = provider.createEndpoint("provider", null, null);
            providerEndpoint.setMessageListener(new Listener() {
                @Override
                public void onMessage(final MALEndpoint endpoint, final MALMessage message) {
                    try {
                        final Identifier name = (Identifier) message.getBody().getBodyElement(0, null);
                        received.add(Integer.valueOf(name.getValue()));
                        sequenceVisible.add(OrderSeq.isPresent(message.getHeader().getSupplements()));
                    } catch (Exception ex) {
                        throw new IllegalStateException(ex);
                    }
                    all.countDown();
                }
            });
            providerEndpoint.startMessageDelivery();
            final MALEndpoint consumerEndpoint = consumer.createEndpoint("consumer", null, null);

            for (int i = 0; i < COUNT; i++) {
                consumerEndpoint.sendMessage(consumerEndpoint.createMessage(new Blob(new byte[0]),
                        providerEndpoint.getURI(), Time.now(), InteractionType.SEND,
                        MALSendOperation.SEND_STAGE, 1L, new UShort(TestArea.AREA),
                        new UShort(TestArea.SERVICE), new UShort(TestArea.PING),
                        new UOctet((short) TestArea.AREA_VERSION), false, new NamedValueList(),
                        null, new Identifier(Integer.toString(i))));
            }

            assertTrue("every message is delivered", all.await(60, TimeUnit.SECONDS));
            final List<Integer> expected = new ArrayList<Integer>();
            for (int i = 0; i < COUNT; i++) {
                expected.add(i);
            }
            assertEquals(expected, received);
            assertFalse("the order sequence is not delivered",
                    sequenceVisible.contains(Boolean.TRUE));
        } finally {
            consumer.close();
            provider.close();
        }
    }

    private static ChainTransport transport(final String bindingMode) throws Exception {
        final Map<String, String> properties = new HashMap<String, String>();
        properties.put(PREFIX + "host", "127.0.0.1");
        properties.put(PREFIX + "port", Integer.toString(freePort()));
        properties.put(PREFIX + "bindingmode", bindingMode);
        properties.put(PREFIX + "ordering", "true");
        final ChainTransport transport = new ChainTransport("malhttp",
                new HTTPBinding('/', false, properties), properties);
        transport.init();
        return transport;
    }

    private static int freePort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    /**
     * A listener that records nothing but the messages its subclass handles.
     */
    private abstract static class Listener implements MALMessageListener {

        @Override
        public void onMessages(final MALEndpoint endpoint, final MALMessage[] messages) {
            for (final MALMessage message : messages) {
                onMessage(endpoint, message);
            }
        }

        @Override
        public void onInternalError(final MALEndpoint endpoint, final Throwable cause) {
            // not expected
        }

        @Override
        public void onTransmitError(final MALEndpoint endpoint, final MALMessageHeader header,
                final MOErrorException error, final Map qosMap) {
            // not expected
        }
    }
}
