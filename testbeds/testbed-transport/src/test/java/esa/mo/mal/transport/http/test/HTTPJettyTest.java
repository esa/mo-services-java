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
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Tests that messages sent over the Jetty server and client are delivered. The
 * server handles each request asynchronously (Servlet 3). A request answered
 * by a later reply (RequestResponse mode) is not covered: the Jetty request
 * does not decode the URI-encoded MAL headers, so the reply does not find the
 * request's open response.
 */
public class HTTPJettyTest {

    private static final int COUNT = 50;
    private static final String PREFIX = "org.ccsds.moims.mo.mal.transport.http.";
    private static final String ENCODING_PROPERTY = "org.ccsds.moims.mo.mal.encoding.protocol.malhttp";
    private static final String XML = "esa.mo.mal.encoder.xml.XMLStreamFactory";

    @BeforeClass
    public static void setUpClass() throws Exception {
        TestArea.register();
        System.setProperty(ENCODING_PROPERTY, XML);
    }

    @Test(timeout = 60000)
    public void messagesAreDeliveredOverJetty() throws Exception {
        final ChainTransport provider = transport();
        final ChainTransport consumer = transport();
        try {
            final BlockingQueue<MALMessage> received = new LinkedBlockingQueue<MALMessage>();
            final MALEndpoint providerEndpoint = provider.createEndpoint("provider", null, null);
            providerEndpoint.setMessageListener(new Listener() {
                @Override
                public void onMessage(final MALEndpoint endpoint, final MALMessage message) {
                    received.add(message);
                }
            });
            providerEndpoint.startMessageDelivery();
            final MALEndpoint consumerEndpoint = consumer.createEndpoint("consumer", null, null);

            for (int i = 0; i < COUNT; i++) {
                consumerEndpoint.sendMessage(consumerEndpoint.createMessage(new Blob(new byte[0]),
                        providerEndpoint.getURI(), Time.now(), InteractionType.SEND,
                        MALSendOperation.SEND_STAGE, (long) i, new UShort(TestArea.AREA),
                        new UShort(TestArea.SERVICE), new UShort(TestArea.PING),
                        new UOctet((short) TestArea.AREA_VERSION), false, new NamedValueList(),
                        null, new Identifier("ping-" + i)));
            }

            final Set<String> names = new HashSet<String>();
            for (int i = 0; i < COUNT; i++) {
                final MALMessage message = received.poll(30, TimeUnit.SECONDS);
                assertNotNull("message " + i + " arrives", message);
                names.add(((Identifier) message.getBody().getBodyElement(0, null)).getValue());
            }
            for (int i = 0; i < COUNT; i++) {
                assertTrue("ping-" + i + " is delivered", names.contains("ping-" + i));
            }
        } finally {
            consumer.close();
            provider.close();
        }
    }

    private static ChainTransport transport() throws Exception {
        final Map<String, String> properties = new HashMap<String, String>();
        properties.put(PREFIX + "host", "127.0.0.1");
        properties.put(PREFIX + "port", Integer.toString(freePort()));
        properties.put(PREFIX + "bindingmode", "NoResponse");
        properties.put(PREFIX + "serverimpl", "esa.mo.mal.transport.http.api.jetty.JettyServer");
        properties.put(PREFIX + "clientimpl", "esa.mo.mal.transport.http.api.jetty.JettyClient");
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
     * A listener that handles single messages only.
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
