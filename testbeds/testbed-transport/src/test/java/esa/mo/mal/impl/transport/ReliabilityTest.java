/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO MAL Java Implementation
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
package esa.mo.mal.impl.transport;

import esa.mo.mal.impl.transport.chain.ChainSettings;
import esa.mo.testbed.transport.emulation.LinkFaults;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.ccsds.moims.mo.mal.DeliveryFailedException;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALRequestOperation;
import org.ccsds.moims.mo.mal.MALSendOperation;
import org.ccsds.moims.mo.mal.MOErrorException;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValue;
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
import org.ccsds.moims.mo.mal.transport.chain.OrderSeq;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import org.junit.After;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Tests guaranteed delivery end to end: a consumer and a provider transport,
 * each with a fault injector under the frames it sends, so that a test can lose
 * the consumer's messages, the provider's acknowledgements, or both.
 */
public class ReliabilityTest {

    private static final long RTO = 100;
    private static final int ATTEMPTS = 4;
    private static final long WAIT_SECONDS = 20;
    /**
     * The settings of the tests with random losses: the attempts follow at a
     * steady pace. With the default backoff, a few losses in a row take longer
     * than {@link #WAIT_SECONDS}.
     */
    private static final String[] STEADY_PACE = {ChainSettings.MAX_ATTEMPTS, "100",
        ChainSettings.BACKOFF, "1"};
    /**
     * The transaction of every ping: the MAL dispatches the messages of
     * different transactions in parallel, so only the messages of one
     * transaction are delivered to the endpoint in the order received.
     */
    private static final Long TRANSACTION = 1L;

    private final LinkFaults consumerFaults = new LinkFaults();
    private final LinkFaults providerFaults = new LinkFaults();
    private final List<ChainTransport> transports = new ArrayList<>();

    @BeforeClass
    public static void setUpClass() throws Exception {
        TestArea.register();
        System.setProperty(MALElementStreamFactory.FACTORY_PROP_NAME_PREFIX + "."
                + FaultyLoopbackBinding.PROTOCOL,
                "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory");
    }

    @After
    public void tearDown() throws Exception {
        for (final ChainTransport transport : transports) {
            transport.close();
        }
    }

    @Test(timeout = 60000)
    public void messagesAreDeliveredOnceAndWithoutTheReliabilitySupplements() throws Exception {
        final Pair pair = pair(false);
        final List<String> sent = sendPings(pair, 100);
        final List<MALMessage> received = pair.received(sent.size());
        assertEquals(sent.size(), received.size());
        assertEquals(new HashSet<>(sent), names(received, new HashSet<>()));
        for (final MALMessage message : received) {
            final NamedValueList supplements = message.getHeader().getSupplements();
            assertNull(OrderSeq.read(supplements));
            assertFalse(has(supplements, Reliability.FLOW_ID));
        }
        assertNoMore(pair);
        assertEquals(0, pair.consumer.reliability().failures());
    }

    @Test(timeout = 60000)
    public void aLostMessageIsSentAgain() throws Exception {
        final Pair pair = pair(false);
        consumerFaults.dropNext(1);
        final List<String> sent = sendPings(pair, 1);
        assertEquals(sent, names(pair.received(1), new ArrayList<>()));
        assertTrue(pair.consumer.reliability().retransmissions() >= 1);
        assertEquals(1, consumerFaults.dropped());
        assertNoMore(pair);
    }

    @Test(timeout = 60000)
    public void aLostAcknowledgementMakesADuplicateThatIsDropped() throws Exception {
        final Pair pair = pair(false);
        providerFaults.dropNext(1);
        final List<String> sent = sendPings(pair, 1);
        assertEquals(sent, names(pair.received(1), new ArrayList<>()));
        waitUntil(() -> pair.provider.reliability().duplicates() >= 1);
        waitUntil(() -> unacknowledged(pair.consumer) == 0);
        assertNoMore(pair);
        assertEquals(0, pair.consumer.reliability().failures());
    }

    @Test(timeout = 60000)
    public void aDuplicatedFrameIsDeliveredOnce() throws Exception {
        final Pair pair = pair(false);
        consumerFaults.duplicateNext(3);
        final List<String> sent = sendPings(pair, 5);
        assertEquals(new HashSet<>(sent),
                names(pair.received(5), new HashSet<>()));
        waitUntil(() -> pair.provider.reliability().duplicates() >= 3);
        assertNoMore(pair);
    }

    @Test(timeout = 60000)
    public void withOrderingTheMessagesAfterALossWaitForItsRetransmission() throws Exception {
        final Pair pair = pair(true);
        final List<String> sent = new ArrayList<>();
        sent.addAll(sendPings(pair, 2, 0));
        consumerFaults.dropNext(1);
        sent.addAll(sendPings(pair, 8, 2));
        assertEquals(sent, names(pair.received(10), new ArrayList<>()));
        assertTrue(pair.consumer.reliability().retransmissions() >= 1);
    }

    @Test(timeout = 60000)
    public void withOrderingAFrameOvertakenOnTheLinkIsDeliveredInOrder() throws Exception {
        final Pair pair = pair(true);
        consumerFaults.holdNext(1);
        final List<String> sent = sendPings(pair, 5);
        assertEquals(sent, names(pair.received(5), new ArrayList<>()));
    }

    @Test(timeout = 120000)
    public void randomLossInBothDirectionsLosesNothingAndKeepsTheOrder() throws Exception {
        final Pair pair = pair(true, STEADY_PACE);
        consumerFaults.lossRate(0.2, 1);
        providerFaults.lossRate(0.2, 2);
        final List<String> sent = sendPings(pair, 200);
        assertEquals(sent, names(pair.received(200), new ArrayList<>()));
        waitUntil(() -> unacknowledged(pair.consumer) == 0);
        assertNoMore(pair);
        assertEquals(0, pair.consumer.reliability().failures());
        assertTrue(consumerFaults.dropped() > 0 && providerFaults.dropped() > 0);
    }

    @Test(timeout = 60000)
    public void requestsAndRepliesSurviveLossInBothDirections() throws Exception {
        final Pair pair = pair(true, STEADY_PACE);
        pair.answerRequests();
        consumerFaults.lossRate(0.3, 3);
        providerFaults.lossRate(0.3, 4);
        final BlockingQueue<MALMessage> replies = new LinkedBlockingQueue<>();
        pair.consumerEndpoint.setMessageListener(new Listener() {
            @Override
            public void onMessage(final MALEndpoint endpoint, final MALMessage message) {
                replies.add(message);
            }
        });
        pair.consumerEndpoint.startMessageDelivery();
        for (int i = 0; i < 20; i++) {
            pair.consumerEndpoint.sendMessage(pair.consumerEndpoint.createMessage(
                    new Blob(new byte[0]), pair.providerEndpoint.getURI(), Time.now(),
                    InteractionType.REQUEST, MALRequestOperation.REQUEST_STAGE, (long) i,
                    new UShort(TestArea.AREA), new UShort(TestArea.SERVICE),
                    new UShort(TestArea.REQUEST), new UOctet((short) TestArea.AREA_VERSION),
                    false, new NamedValueList(), null, new Identifier("r" + i), new UInteger(i)));
        }
        // Each request is a transaction of its own, dispatched in parallel, so
        // the replies come in any order.
        final List<String> names = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            final MALMessage reply = replies.poll(WAIT_SECONDS, TimeUnit.SECONDS);
            assertNotNull("reply " + i, reply);
            names.add(((Identifier) reply.getBody().getBodyElement(0, null)).getValue());
        }
        for (int i = 0; i < 20; i++) {
            assertTrue("reply-r" + i + " arrives", names.contains("reply-r" + i));
        }
        assertEquals(20, new HashSet<>(names).size());
    }

    @Test(timeout = 60000)
    public void theSenderGivesUpAndReportsTheMessageAsNotDelivered() throws Exception {
        final Pair pair = pair(false);
        final AtomicReference<MOErrorException> error = new AtomicReference<>();
        final CountDownLatch reported = new CountDownLatch(1);
        pair.consumerEndpoint.setMessageListener(new Listener() {
            @Override
            public void onTransmitError(final MALEndpoint endpoint, final MALMessageHeader header,
                    final MOErrorException cause, final Map qosMap) {
                error.set(cause);
                reported.countDown();
            }
        });
        consumerFaults.down(true);
        final long start = System.nanoTime();
        sendPings(pair, 1);
        assertTrue(reported.await(WAIT_SECONDS, TimeUnit.SECONDS));
        final long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        final ChainSettings settings = pair.consumer.getBinding().chainSettings();
        assertTrue("gave up after " + elapsedMillis + " ms",
                elapsedMillis >= settings.retransmissionSpanMillis());
        assertTrue(error.get() instanceof DeliveryFailedException);
        assertEquals(ATTEMPTS, consumerFaults.sent());
        assertEquals(1, pair.consumer.reliability().failures());
        assertTrue(pair.received.isEmpty());
    }

    @Test(timeout = 60000)
    public void aFullWindowMakesTheSenderWaitForAcknowledgements() throws Exception {
        final Pair pair = pair(false, ChainSettings.WINDOW, "4");
        providerFaults.down(true);
        sendPings(pair, 4);
        final CountDownLatch fifthSent = new CountDownLatch(1);
        final Thread sender = new Thread(() -> {
            try {
                sendPings(pair, 1, 4);
                fifthSent.countDown();
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        });
        sender.start();
        assertFalse("the fifth send waits", fifthSent.await(300, TimeUnit.MILLISECONDS));
        providerFaults.down(false);
        assertTrue("the fifth send proceeds", fifthSent.await(WAIT_SECONDS, TimeUnit.SECONDS));
        assertEquals(5, names(pair.received(5), new HashSet<>()).size());
        assertEquals(0, pair.consumer.reliability().failures());
    }

    @Test(timeout = 60000)
    public void aLinkOutageShorterThanTheRetransmissionsLosesNothing() throws Exception {
        final Pair pair = pair(true);
        consumerFaults.down(true);
        final Thread restore = new Thread(() -> {
            try {
                Thread.sleep(RTO * 3);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            consumerFaults.down(false);
        });
        restore.start();
        final List<String> sent = sendPings(pair, 10);
        assertEquals(sent, names(pair.received(10), new ArrayList<>()));
        assertEquals(0, pair.consumer.reliability().failures());
    }

    // ---------------------------------------------------------------- helpers

    private Pair pair(final boolean ordering, final String... settings) throws Exception {
        final Map<String, String> properties = new HashMap<>();
        properties.put(FaultyLoopbackBinding.PREFIX + ChainSettings.RELIABILITY, "true");
        properties.put(FaultyLoopbackBinding.PREFIX + ChainSettings.RTO, Long.toString(RTO));
        properties.put(FaultyLoopbackBinding.PREFIX + ChainSettings.MAX_ATTEMPTS,
                Integer.toString(ATTEMPTS));
        properties.put(FaultyLoopbackBinding.PREFIX + ChainSettings.ORDERING,
                Boolean.toString(ordering));
        for (int i = 0; i + 1 < settings.length; i += 2) {
            properties.put(FaultyLoopbackBinding.PREFIX + settings[i], settings[i + 1]);
        }
        final ChainTransport provider = transport(providerFaults, properties);
        final ChainTransport consumer = transport(consumerFaults, properties);
        return new Pair(consumer, provider);
    }

    private ChainTransport transport(final LinkFaults faults, final Map<String, String> properties)
            throws Exception {
        final ChainTransport transport = new ChainTransport(FaultyLoopbackBinding.PROTOCOL,
                new FaultyLoopbackBinding(faults, properties), properties);
        transport.init();
        transports.add(transport);
        assertNotNull("reliability is on", transport.reliability());
        return transport;
    }

    private static List<String> sendPings(final Pair pair, final int count) throws Exception {
        return sendPings(pair, count, 0);
    }

    private static List<String> sendPings(final Pair pair, final int count, final int first)
            throws Exception {
        final List<String> names = new ArrayList<>();
        for (int i = first; i < first + count; i++) {
            final String name = "ping-" + i;
            pair.consumerEndpoint.sendMessage(pair.consumerEndpoint.createMessage(
                    new Blob(new byte[0]), pair.providerEndpoint.getURI(), Time.now(),
                    InteractionType.SEND, MALSendOperation.SEND_STAGE, TRANSACTION,
                    new UShort(TestArea.AREA), new UShort(TestArea.SERVICE),
                    new UShort(TestArea.PING), new UOctet((short) TestArea.AREA_VERSION), false,
                    new NamedValueList(), null, new Identifier(name)));
            names.add(name);
        }
        return names;
    }

    private static <C extends Collection<String>> C names(final List<MALMessage> messages,
            final C names) throws MALException {
        for (final MALMessage message : messages) {
            names.add(((Identifier) message.getBody().getBodyElement(0, null)).getValue());
        }
        return names;
    }

    private static boolean has(final NamedValueList supplements, final Identifier key) {
        for (final NamedValue entry : supplements) {
            if (entry != null && key.equals(entry.getName())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks that nothing more arrives once the retransmissions are over.
     */
    private static void assertNoMore(final Pair pair) throws Exception {
        Thread.sleep(RTO * 3);
        assertTrue("no further delivery: " + pair.received, pair.received.isEmpty());
    }

    private static int unacknowledged(final ChainTransport transport) {
        return transport.reliability().unacknowledged();
    }

    private static void waitUntil(final Condition condition) throws InterruptedException {
        final long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(WAIT_SECONDS);
        while (!condition.holds()) {
            assertTrue("condition not met in time", System.currentTimeMillis() < deadline);
            Thread.sleep(10);
        }
    }

    @FunctionalInterface
    private interface Condition {

        boolean holds();
    }

    /**
     * A consumer and a provider, the provider recording what it receives.
     */
    private static final class Pair {

        private final ChainTransport consumer;
        private final ChainTransport provider;
        private final MALEndpoint consumerEndpoint;
        private final MALEndpoint providerEndpoint;
        private final BlockingQueue<MALMessage> received = new LinkedBlockingQueue<>();
        private final List<MALMessage> requests = new CopyOnWriteArrayList<>();

        Pair(final ChainTransport consumer, final ChainTransport provider) throws Exception {
            this.consumer = consumer;
            this.provider = provider;
            this.providerEndpoint = provider.createEndpoint("provider", null, null);
            this.consumerEndpoint = consumer.createEndpoint("consumer", null, null);
            providerEndpoint.setMessageListener(new Listener() {
                @Override
                public void onMessage(final MALEndpoint endpoint, final MALMessage message) {
                    received.add(message);
                }
            });
            providerEndpoint.startMessageDelivery();
        }

        /**
         * @return The next messages received, in the order received.
         */
        List<MALMessage> received(final int count) throws InterruptedException {
            final List<MALMessage> messages = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                final MALMessage message = received.poll(WAIT_SECONDS, TimeUnit.SECONDS);
                assertNotNull("message " + i + " of " + count + " arrives", message);
                messages.add(message);
            }
            return Collections.unmodifiableList(messages);
        }

        /**
         * Makes the provider answer each request with a reply naming it.
         */
        void answerRequests() throws MALException {
            providerEndpoint.setMessageListener(new Listener() {
                @Override
                public void onMessage(final MALEndpoint endpoint, final MALMessage message) {
                    requests.add(message);
                    final MALMessageHeader header = message.getHeader();
                    try {
                        final String name = ((Identifier) message.getBody()
                                .getBodyElement(0, null)).getValue();
                        endpoint.sendMessage(endpoint.createMessage(new Blob(new byte[0]),
                                header.getFromURI(), Time.now(), InteractionType.REQUEST,
                                MALRequestOperation.REQUEST_RESPONSE_STAGE,
                                header.getTransactionId(), header.getServiceArea(),
                                header.getService(), header.getOperation(),
                                header.getAreaVersion(), false, new NamedValueList(), null,
                                new Identifier("reply-" + name)));
                    } catch (MALException | MALTransmitErrorException ex) {
                        throw new IllegalStateException(ex);
                    }
                }
            });
        }
    }

    /**
     * A listener that handles single messages only.
     */
    private abstract static class Listener implements MALMessageListener {

        @Override
        public void onMessage(final MALEndpoint endpoint, final MALMessage message) {
            // not expected
        }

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

        @Override
        public void onConnectionLost(final MALEndpoint endpoint, final String remoteUriPrefix) {
            // not expected
        }
    }
}
