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

import java.net.ServerSocket;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALRequestOperation;
import org.ccsds.moims.mo.mal.MOErrorException;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UInteger;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALMessageListener;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Real MAL endpoints over two real {@link TCPIPTransport}s in one JVM, with the
 * consumer and the provider each in the existing (socket plumbing) mode or the
 * chain mode — the in-process counterpart of the containerised old/new test.
 *
 * <p>
 * For every combination: concurrent REQUESTs from several consumer threads all
 * receive the provider's reply over the connection they arrived on, and closing
 * the consumer is reported to the provider's endpoint as a lost connection (the
 * path a broker relies on to drop a lost consumer's subscriptions).
 */
public class TCPIPTransportChainModeTest {

    private static final String ENCODING_PROPERTY = "org.ccsds.moims.mo.mal.encoding.protocol.maltcp";
    private static final String FIXED_BINARY = "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory";
    private static final int REQUESTS = 100;
    private static final int THREADS = 4;

    private final List<String> errors = new CopyOnWriteArrayList<String>();

    @BeforeClass
    public static void registerTestArea() throws MALException {
        TestArea.register();
        // The body encoding is selected through a system property, as in a
        // deployment (MALElementStreamFactory.newFactory).
        System.setProperty(ENCODING_PROPERTY, FIXED_BINARY);
    }

    @Test(timeout = 60000)
    public void chainConsumerWithChainProvider() throws Exception {
        exchange(true, true);
    }

    @Test(timeout = 60000)
    public void existingConsumerWithChainProvider() throws Exception {
        exchange(false, true);
    }

    @Test(timeout = 60000)
    public void chainConsumerWithExistingProvider() throws Exception {
        exchange(true, false);
    }

    /**
     * The provider restarts on the same address: once the consumer has seen the
     * connection close, its next request reconnects and is answered, instead of
     * failing on the dead channel.
     */
    @Test(timeout = 60000)
    public void consumerReconnectsAfterProviderRestart() throws Exception {
        final int port = freePort();
        final TCPIPTransport consumer = transport(true, -1);
        TCPIPTransport provider = transport(true, port);
        try {
            final CountDownLatch[] reply = {new CountDownLatch(1)};
            final MALEndpoint consumerEp = consumer.createEndpoint("consumer", null, null);
            consumerEp.setMessageListener(new Listener() {
                @Override
                public void onMessage(final MALEndpoint ep, final MALMessage msg) {
                    reply[0].countDown();
                }
            });
            consumerEp.startMessageDelivery();

            URI providerUri = echoProvider(provider).getURI();
            sendRequest(consumerEp, providerUri, 1);
            assertTrue("first reply", reply[0].await(20, TimeUnit.SECONDS));

            provider.close();
            waitUntil(() -> consumer.chainConnectionCount() == 0);

            provider = transport(true, port);
            providerUri = echoProvider(provider).getURI();
            reply[0] = new CountDownLatch(1);
            sendRequest(consumerEp, providerUri, 2);
            assertTrue("reply after the provider restarted", reply[0].await(20, TimeUnit.SECONDS));
            assertEquals("no transmit or internal errors", "[]", errors.toString());
        } finally {
            consumer.close();
            provider.close();
        }
    }

    private MALEndpoint echoProvider(final TCPIPTransport provider) throws MALException {
        final MALEndpoint ep = provider.createEndpoint("provider", null, null);
        ep.setMessageListener(new Listener() {
            @Override
            public void onMessage(final MALEndpoint e, final MALMessage msg) {
                try {
                    e.sendMessage(e.createMessage(new Blob(), msg.getHeader().getFromURI(),
                            new Time(System.currentTimeMillis()), InteractionType.REQUEST,
                            MALRequestOperation.REQUEST_RESPONSE_STAGE,
                            msg.getHeader().getTransactionId(), new UShort(TestArea.AREA),
                            new UShort(TestArea.SERVICE), new UShort(TestArea.REQUEST),
                            new UOctet(TestArea.AREA_VERSION), false, new NamedValueList(), null,
                            new Identifier("r")));
                } catch (Exception ex) {
                    throw new RuntimeException(ex);
                }
            }
        });
        ep.startMessageDelivery();
        return ep;
    }

    private static void sendRequest(final MALEndpoint consumerEp, final URI to, final int value)
            throws Exception {
        consumerEp.sendMessage(consumerEp.createMessage(new Blob(), to,
                new Time(System.currentTimeMillis()), InteractionType.REQUEST,
                MALRequestOperation.REQUEST_STAGE, (long) value, new UShort(TestArea.AREA),
                new UShort(TestArea.SERVICE), new UShort(TestArea.REQUEST),
                new UOctet(TestArea.AREA_VERSION), false, new NamedValueList(), null,
                new Identifier("q"), new UInteger(value)));
    }

    private interface Condition {

        boolean holds();
    }

    private static void waitUntil(final Condition condition) throws InterruptedException {
        final long deadline = System.currentTimeMillis() + 20000;
        while (!condition.holds()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("condition not reached in time");
            }
            Thread.sleep(10);
        }
    }

    private void exchange(final boolean consumerChain, final boolean providerChain)
            throws Exception {
        final TCPIPTransport provider = transport(providerChain, freePort());
        final TCPIPTransport consumer = transport(consumerChain, -1);
        final ExecutorService senders = Executors.newFixedThreadPool(THREADS);
        try {
            final List<String> lost = new CopyOnWriteArrayList<String>();
            final CountDownLatch lostLatch = new CountDownLatch(1);
            final MALEndpoint providerEp = provider.createEndpoint("provider", null, null);
            providerEp.setMessageListener(new Listener() {
                @Override
                public void onMessage(final MALEndpoint ep, final MALMessage msg) {
                    try {
                        final UInteger value = (UInteger) msg.getBody().getBodyElement(1, null);
                        final MALMessage reply = ep.createMessage(new Blob(),
                                msg.getHeader().getFromURI(), new Time(System.currentTimeMillis()),
                                InteractionType.REQUEST, MALRequestOperation.REQUEST_RESPONSE_STAGE,
                                msg.getHeader().getTransactionId(), new UShort(TestArea.AREA),
                                new UShort(TestArea.SERVICE), new UShort(TestArea.REQUEST),
                                new UOctet(TestArea.AREA_VERSION), false, new NamedValueList(),
                                null, new Identifier("reply-" + value.getValue()));
                        ep.sendMessage(reply);
                    } catch (Exception ex) {
                        throw new RuntimeException(ex);
                    }
                }

                @Override
                public void onConnectionLost(final MALEndpoint ep, final String prefix) {
                    lost.add(prefix);
                    lostLatch.countDown();
                }
            });
            providerEp.startMessageDelivery();

            final Set<String> replies = ConcurrentHashMap.newKeySet();
            final CountDownLatch done = new CountDownLatch(REQUESTS);
            final MALEndpoint consumerEp = consumer.createEndpoint("consumer", null, null);
            consumerEp.setMessageListener(new Listener() {
                @Override
                public void onMessage(final MALEndpoint ep, final MALMessage msg) {
                    try {
                        replies.add(((Identifier) msg.getBody().getBodyElement(0, null)).getValue());
                        done.countDown();
                    } catch (MALException ex) {
                        throw new RuntimeException(ex);
                    }
                }
            });
            consumerEp.startMessageDelivery();

            final URI providerUri = providerEp.getURI();
            final List<Future<?>> sent = new CopyOnWriteArrayList<Future<?>>();
            for (int i = 0; i < REQUESTS; i++) {
                final int value = i;
                sent.add(senders.submit(() -> {
                    final MALMessage request = consumerEp.createMessage(new Blob(), providerUri,
                            new Time(System.currentTimeMillis()), InteractionType.REQUEST,
                            MALRequestOperation.REQUEST_STAGE, (long) value,
                            new UShort(TestArea.AREA), new UShort(TestArea.SERVICE),
                            new UShort(TestArea.REQUEST), new UOctet(TestArea.AREA_VERSION), false,
                            new NamedValueList(), null, new Identifier("q"), new UInteger(value));
                    consumerEp.sendMessage(request);
                    return null;
                }));
            }
            for (final Future<?> f : sent) {
                f.get(30, TimeUnit.SECONDS); // surfaces any transmit error
            }
            assertTrue("missing replies: got " + replies.size(),
                    done.await(30, TimeUnit.SECONDS));
            for (int i = 0; i < REQUESTS; i++) {
                assertTrue("no reply for " + i, replies.contains("reply-" + i));
            }
            assertEquals("no transmit or internal errors", "[]", errors.toString());
            // The chain-mode side really carried the traffic over one chain
            // connection; the other side used none.
            assertEquals("consumer chain connections", consumerChain ? 1 : 0,
                    consumer.chainConnectionCount());
            assertEquals("provider chain connections", providerChain ? 1 : 0,
                    provider.chainConnectionCount());

            // Closing the consumer must reach the provider's endpoint as a lost
            // connection, naming the consumer's root URI.
            final String consumerRoot = rootOf(consumerEp.getURI().getValue());
            consumer.close();
            assertTrue("provider not told the consumer was lost",
                    lostLatch.await(20, TimeUnit.SECONDS));
            assertEquals(consumerRoot + "/", lost.get(0));
        } finally {
            senders.shutdownNow();
            try {
                consumer.close();
            } catch (MALException ignored) {
                // already closed
            }
            provider.close();
        }
    }

    private static TCPIPTransport transport(final boolean chain, final int serverPort)
            throws MALException {
        final Map<String, String> props = new HashMap<String, String>();
        if (serverPort > 0) {
            props.put("org.ccsds.moims.mo.mal.transport.tcpip.host", "127.0.0.1");
            props.put("org.ccsds.moims.mo.mal.transport.tcpip.port", Integer.toString(serverPort));
        }
        if (chain) {
            props.put(TCPIPTransport.PROPERTY_CHAIN, "true");
        }
        final TCPIPTransport transport = new TCPIPTransport("maltcp", '/', true, props);
        transport.init();
        return transport;
    }

    private static int freePort() throws Exception {
        try (ServerSocket probe = new ServerSocket(0)) {
            return probe.getLocalPort();
        }
    }

    private static String rootOf(final String uri) {
        final int slash = uri.indexOf('/', "maltcp://".length());
        return (slash < 0) ? uri : uri.substring(0, slash);
    }

    /**
     * A listener that records transmit and internal errors (any is a test
     * failure) and leaves the other callbacks to the test.
     */
    private abstract class Listener implements MALMessageListener {

        @Override
        public void onMessages(final MALEndpoint ep, final MALMessage[] msgs) {
            for (final MALMessage m : msgs) {
                onMessage(ep, m);
            }
        }

        @Override
        public void onInternalError(final MALEndpoint ep, final Throwable err) {
            errors.add("internal error: " + err);
        }

        @Override
        public void onTransmitError(final MALEndpoint ep, final MALMessageHeader header,
                final MOErrorException error, final Map qosMap) {
            errors.add("transmit error: " + error);
        }
    }
}
