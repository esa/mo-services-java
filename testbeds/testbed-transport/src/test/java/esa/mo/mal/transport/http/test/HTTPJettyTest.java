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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALRequestOperation;
import org.ccsds.moims.mo.mal.MALSendOperation;
import org.ccsds.moims.mo.mal.MOErrorException;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UInteger;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALMessageListener;
import org.ccsds.moims.mo.mal.transport.MALTransmitErrorException;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Tests the Jetty server and client: messages sent over them are delivered,
 * requests are answered (on the open HTTP response in RequestResponse mode, by
 * a request of their own in NoResponse mode), and both work with the default
 * server and client on the other side. The server handles each request
 * asynchronously (Servlet 3).
 */
public class HTTPJettyTest {

    private static final int COUNT = 50;
    private static final String PREFIX = "org.ccsds.moims.mo.mal.transport.http.";
    private static final String ENCODING_PROPERTY = "org.ccsds.moims.mo.mal.encoding.protocol.malhttp";
    private static final String XML = "esa.mo.mal.encoder.xml.XMLStreamFactory";
    private static final String JETTY = "jetty";
    private static final String JDK = "jdk";

    @BeforeClass
    public static void setUpClass() throws Exception {
        TestArea.register();
        System.setProperty(ENCODING_PROPERTY, XML);
    }

    @Test(timeout = 60000)
    public void messagesAreDeliveredOverJetty() throws Exception {
        final ChainTransport provider = transport(JETTY, "NoResponse");
        final ChainTransport consumer = transport(JETTY, "NoResponse");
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

    @Test(timeout = 60000)
    public void requestsAreAnsweredOverJettyOnTheOpenResponse() throws Exception {
        requestsAreAnswered(JETTY, JETTY, "RequestResponse", 1);
    }

    /**
     * While a provider works on an operation, the consumer can send it the next
     * requests. The timeout of the transport is only for sending them.
     */
    @Test(timeout = 60000)
    public void aRequestDoesNotWaitForTheReplyToAnotherOne() throws Exception {
        requestsAreAnswered(JDK, JDK, "RequestResponse", COUNT);
        requestsAreAnswered(JETTY, JETTY, "RequestResponse", COUNT);
    }

    @Test(timeout = 60000)
    public void requestsAreAnsweredOverJettyByARequest() throws Exception {
        requestsAreAnswered(JETTY, JETTY, "NoResponse", 1);
    }

    @Test(timeout = 60000)
    public void aJettyProviderAnswersADefaultConsumer() throws Exception {
        requestsAreAnswered(JETTY, JDK, "RequestResponse", 1);
        requestsAreAnswered(JETTY, JDK, "NoResponse", 1);
    }

    @Test(timeout = 60000)
    public void aDefaultProviderAnswersAJettyConsumer() throws Exception {
        requestsAreAnswered(JDK, JETTY, "RequestResponse", 1);
        requestsAreAnswered(JDK, JETTY, "NoResponse", 1);
    }

    /**
     * Sends requests from a consumer to a provider that answers each with its
     * name, and checks that every reply reaches the consumer with the
     * provider's URI as its source.
     *
     * @param together The requests that the provider receives before it answers
     * them.
     */
    private static void requestsAreAnswered(final String providerImpl, final String consumerImpl,
            final String mode, final int together) throws Exception {
        final ChainTransport provider = transport(providerImpl, mode);
        final ChainTransport consumer = transport(consumerImpl, mode);
        try {
            final MALEndpoint providerEndpoint = provider.createEndpoint("provider", null, null);
            providerEndpoint.setMessageListener(new Listener() {
                private final List<MALMessage> requests = new ArrayList<>();

                @Override
                public synchronized void onMessage(final MALEndpoint endpoint,
                        final MALMessage message) {
                    requests.add(message);
                    if (requests.size() == together) {
                        requests.forEach(request -> answer(endpoint, request));
                        requests.clear();
                    }
                }
            });
            providerEndpoint.startMessageDelivery();

            final BlockingQueue<MALMessage> replies = new LinkedBlockingQueue<MALMessage>();
            final MALEndpoint consumerEndpoint = consumer.createEndpoint("consumer", null, null);
            consumerEndpoint.setMessageListener(new Listener() {
                @Override
                public void onMessage(final MALEndpoint endpoint, final MALMessage message) {
                    replies.add(message);
                }
            });
            consumerEndpoint.startMessageDelivery();

            for (int i = 0; i < COUNT; i++) {
                consumerEndpoint.sendMessage(consumerEndpoint.createMessage(new Blob(new byte[0]),
                        providerEndpoint.getURI(), Time.now(), InteractionType.REQUEST,
                        MALRequestOperation.REQUEST_STAGE, (long) i, new UShort(TestArea.AREA),
                        new UShort(TestArea.SERVICE), new UShort(TestArea.REQUEST),
                        new UOctet((short) TestArea.AREA_VERSION), false, new NamedValueList(),
                        null, new Identifier("r" + i), new UInteger(i)));
            }

            final Set<String> names = new HashSet<String>();
            for (int i = 0; i < COUNT; i++) {
                final MALMessage reply = replies.poll(30, TimeUnit.SECONDS);
                assertNotNull(providerImpl + " provider, " + consumerImpl + " consumer, " + mode
                        + ": reply " + i + " arrives", reply);
                assertEquals(providerEndpoint.getURI(), reply.getHeader().getFromURI());
                assertEquals(consumerEndpoint.getURI(), reply.getHeader().getToURI());
                names.add(((Identifier) reply.getBody().getBodyElement(0, null)).getValue());
            }
            for (int i = 0; i < COUNT; i++) {
                assertTrue("the reply to r" + i + " arrives", names.contains("reply-r" + i));
            }
        } finally {
            consumer.close();
            provider.close();
        }
    }

    private static void answer(final MALEndpoint endpoint, final MALMessage request) {
        final MALMessageHeader header = request.getHeader();
        try {
            final String name = ((Identifier) request.getBody().getBodyElement(0, null)).getValue();
            endpoint.sendMessage(endpoint.createMessage(new Blob(new byte[0]),
                    header.getFromURI(), Time.now(), InteractionType.REQUEST,
                    MALRequestOperation.REQUEST_RESPONSE_STAGE, header.getTransactionId(),
                    header.getServiceArea(), header.getService(), header.getOperation(),
                    header.getAreaVersion(), false, new NamedValueList(), null,
                    new Identifier("reply-" + name)));
        } catch (MALException ex) {
            throw new IllegalStateException(ex);
        } catch (MALTransmitErrorException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static ChainTransport transport(final String impl, final String mode) throws Exception {
        final Map<String, String> properties = new HashMap<String, String>();
        properties.put(PREFIX + "host", "127.0.0.1");
        properties.put(PREFIX + "port", Integer.toString(freePort()));
        properties.put(PREFIX + "bindingmode", mode);
        properties.put(PREFIX + "timeout", "10");
        if (JETTY.equals(impl)) {
            properties.put(PREFIX + "serverimpl", "esa.mo.mal.transport.http.api.jetty.JettyServer");
            properties.put(PREFIX + "clientimpl", "esa.mo.mal.transport.http.api.jetty.JettyClient");
        }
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
