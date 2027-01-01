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

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.ccsds.moims.mo.mal.BadEncodingException;
import org.ccsds.moims.mo.mal.DeliveryFailedException;
import org.ccsds.moims.mo.mal.DestinationUnknownException;
import org.ccsds.moims.mo.mal.InternalException;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALRequestOperation;
import org.ccsds.moims.mo.mal.MOErrorException;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALMessageListener;
import org.ccsds.moims.mo.mal.transport.MALTransmitErrorException;
import org.junit.After;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * The send path of {@link ChainTransport}: one channel per peer, opened on first
 * use and replaced once it fails or closes; a send that returns once its frame
 * is written, or fails with the transmit error the MAL expects; and replies
 * that travel back over the duplex channel a request arrived on.
 */
public class TransportSendTest {

    private static final String PROTOCOL = "test";
    private static final String PEER = "test://peer:2";
    private static final String CONSUMER = "test://consumer:3";

    private TestBinding binding;
    private ChainTransport transport;

    @BeforeClass
    public static void registerEncoding() {
        System.setProperty(MALElementStreamFactory.FACTORY_PROP_NAME_PREFIX + "." + PROTOCOL,
                NullStreamFactory.class.getName());
    }

    @After
    public void close() throws MALException {
        if (transport != null) {
            transport.close();
        }
    }

    @Test(timeout = 10000)
    public void sendReturnsOnceTheFrameIsWrittenAndReusesTheChannel() throws Exception {
        binding = new TestBinding();
        transport = transport(binding, null);
        final MALEndpoint ep = transport.createEndpoint("ep", null, null);
        ep.sendMessage(message(ep, PEER + "/a"));
        ep.sendMessage(message(ep, PEER + "/b"));
        assertEquals("one channel per peer", 1, binding.opened.size());
        assertEquals(2, binding.opened.get(0).frames.size());
    }

    @Test(timeout = 10000)
    public void aWriteThatOutlastsTheResultTimeoutFailsTheSend() throws Exception {
        binding = new TestBinding();
        transport = transport(binding, null);
        binding.resultTimeout = 100;
        binding.next = TestChannel.Outcome.NEVER;
        final MALEndpoint ep = transport.createEndpoint("ep", null, null);
        final long start = System.nanoTime();
        assertError(DeliveryFailedException.class, () -> ep.sendMessage(message(ep, PEER + "/a")));
        final long waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue("waited " + waited + " ms", waited >= 90 && waited < 5000);
    }

    @Test(timeout = 10000)
    public void aDisabledResultTimeoutWaitsForTheWrite() throws Exception {
        binding = new TestBinding();
        transport = transport(binding, null);
        binding.resultTimeout = 0;
        binding.next = TestChannel.Outcome.NEVER;
        final MALEndpoint ep = transport.createEndpoint("ep", null, null);
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        final Thread sender = new Thread(() -> {
            try {
                ep.sendMessage(message(ep, PEER + "/a"));
            } catch (Throwable ex) {
                failure.set(ex);
            }
        });
        sender.start();
        sender.join(300);
        assertTrue("still waiting with the limit disabled", sender.isAlive());
        binding.opened.get(0).written.get(0).complete(null);
        sender.join(5000);
        assertEquals(null, failure.get());
    }

    @Test(timeout = 10000)
    public void aMessageNotAdmittedFailsAloneAndKeepsTheChannel() throws Exception {
        binding = new TestBinding();
        transport = transport(binding, null);
        final MALEndpoint ep = transport.createEndpoint("ep", null, null);
        ep.sendMessage(message(ep, PEER + "/a"));
        binding.opened.get(0).admit = false;
        assertError(DeliveryFailedException.class, () -> ep.sendMessage(message(ep, PEER + "/a")));
        binding.opened.get(0).admit = true;
        ep.sendMessage(message(ep, PEER + "/a"));
        assertEquals("a busy connection is not a broken one", 1, binding.opened.size());
    }

    @Test(timeout = 10000)
    public void anEncodingFailureIsAnInternalErrorUnlessTheTransportNamesOne() throws Exception {
        binding = new TestBinding();
        transport = transport(binding, null);
        final MALEndpoint ep = transport.createEndpoint("ep", null, null);
        binding.encodeFailure = new IllegalStateException("cannot encode");
        assertError(InternalException.class, () -> ep.sendMessage(message(ep, PEER + "/a")));
        binding.encodeFailure = new MALTransmitErrorException(null,
                new BadEncodingException(null), null);
        assertError(BadEncodingException.class, () -> ep.sendMessage(message(ep, PEER + "/a")));
    }

    @Test(timeout = 10000)
    public void aFailedWriteOnALiveChannelReplacesItAndReportsThePeerLost() throws Exception {
        binding = new TestBinding();
        transport = transport(binding, null);
        final MALEndpoint ep = transport.createEndpoint("ep", null, null);
        final List<String> lost = new CopyOnWriteArrayList<String>();
        final CountDownLatch lostLatch = new CountDownLatch(1);
        ep.setMessageListener(new Listener() {
            @Override
            public void onConnectionLost(final MALEndpoint endpoint, final String prefix) {
                lost.add(prefix);
                lostLatch.countDown();
            }
        });
        binding.next = TestChannel.Outcome.FAIL;
        assertError(DeliveryFailedException.class, () -> ep.sendMessage(message(ep, PEER + "/a")));
        assertTrue("peer reported lost", lostLatch.await(5, TimeUnit.SECONDS));
        assertEquals(PEER + "/", lost.get(0));
        waitUntil(() -> binding.opened.get(0).isClosed());

        binding.next = TestChannel.Outcome.WRITTEN;
        ep.sendMessage(message(ep, PEER + "/a"));
        assertEquals("a new channel replaces the failed one", 2, binding.opened.size());
    }

    @Test(timeout = 10000)
    public void aClosedChannelIsReplacedOnTheNextSend() throws Exception {
        binding = new TestBinding();
        transport = transport(binding, null);
        final MALEndpoint ep = transport.createEndpoint("ep", null, null);
        ep.sendMessage(message(ep, PEER + "/a"));
        binding.opened.get(0).close();
        ep.sendMessage(message(ep, PEER + "/a"));
        assertEquals(2, binding.opened.size());
        assertEquals(1, binding.opened.get(1).frames.size());
    }

    @Test(timeout = 10000)
    public void aLostConsumerIsNotReconnectedWhenThatIsDisabled() throws Exception {
        binding = new TestBinding();
        transport = transport(binding, ChainTransport.CONNECT_WHEN_CONSUMER_OFFLINE_PROPERTY);
        final MALEndpoint ep = transport.createEndpoint("ep", null, null);
        ep.sendMessage(reply(ep, PEER + "/a"));
        transport.closeConnection(PEER, null);
        assertError(DestinationUnknownException.class,
                () -> ep.sendMessage(reply(ep, PEER + "/a")));
        assertEquals(1, binding.opened.size());
    }

    @Test(timeout = 10000)
    public void aLostProviderIsReconnectedEvenWhenThatIsDisabled() throws Exception {
        binding = new TestBinding();
        transport = transport(binding, ChainTransport.CONNECT_WHEN_CONSUMER_OFFLINE_PROPERTY);
        final MALEndpoint ep = transport.createEndpoint("ep", null, null);
        ep.sendMessage(message(ep, PEER + "/a"));
        transport.closeConnection(PEER, null);
        ep.sendMessage(message(ep, PEER + "/a"));
        assertEquals(2, binding.opened.size());
    }

    @Test(timeout = 10000)
    public void repliesTravelBackOverTheChannelTheRequestArrivedOn() throws Exception {
        binding = new TestBinding();
        transport = transport(binding, null);
        final MALEndpoint ep = transport.createEndpoint("ep", null, null);
        final CountDownLatch received = new CountDownLatch(1);
        ep.setMessageListener(new Listener() {
            @Override
            public void onMessage(final MALEndpoint endpoint, final MALMessage msg) {
                received.countDown();
            }
        });
        ep.startMessageDelivery();
        final TestChannel accepted = new TestChannel(TestChannel.Outcome.WRITTEN);
        transport.receive(accepted, request(transport, CONSUMER + "/c", ep.getURI()));
        assertTrue(received.await(5, TimeUnit.SECONDS));
        assertEquals(CONSUMER, accepted.getRemoteURI());

        ep.sendMessage(reply(ep, CONSUMER + "/c"));
        assertEquals("no outgoing connection opened", 0, binding.opened.size());
        assertEquals(1, accepted.frames.size());
    }

    /**
     * The address on an accepted connection is only what its peer states, so a
     * message that starts an interaction is sent to the address itself.
     */
    @Test(timeout = 10000)
    public void anInteractionIsNotStartedOverAnAcceptedConnection() throws Exception {
        binding = new TestBinding();
        transport = transport(binding, null);
        final MALEndpoint ep = transport.createEndpoint("ep", null, null);
        final TestChannel accepted = accept(ep);

        ep.sendMessage(message(ep, CONSUMER + "/c"));

        assertEquals("connections opened", 1, binding.opened.size());
        assertEquals(1, binding.opened.get(0).frames.size());
        assertEquals(0, accepted.frames.size());
    }

    /**
     * Each of two peers that state the same address gets its own answers.
     */
    @Test(timeout = 10000)
    public void anAnswerGoesOverTheConnectionOfItsMessage() throws Exception {
        binding = new TestBinding();
        transport = transport(binding, null);
        final MALEndpoint ep = transport.createEndpoint("ep", null, null);
        final TestChannel first = accept(ep);
        final TestChannel second = accept(ep);

        ep.sendMessage(answer(ep, CONSUMER + "/c", second));

        assertEquals(0, first.frames.size());
        assertEquals(1, second.frames.size());
        assertEquals(0, binding.opened.size());
    }

    /**
     * Once the connection closed, the answer goes to the address itself and not
     * to the other peer that states it.
     */
    @Test(timeout = 10000)
    public void anAnswerWithoutItsConnectionIsNotSentToAnotherPeer() throws Exception {
        binding = new TestBinding();
        transport = transport(binding, null);
        final MALEndpoint ep = transport.createEndpoint("ep", null, null);
        final TestChannel other = accept(ep);
        final TestChannel own = accept(ep);
        own.closed = true;

        ep.sendMessage(answer(ep, CONSUMER + "/c", own));

        assertEquals(0, other.frames.size());
        assertEquals("connections opened", 1, binding.opened.size());
    }

    @Test(timeout = 10000)
    public void anAnswerWithoutItsConnectionFailsWhenReconnectingIsDisabled() throws Exception {
        binding = new TestBinding();
        transport = transport(binding, ChainTransport.CONNECT_WHEN_CONSUMER_OFFLINE_PROPERTY);
        final MALEndpoint ep = transport.createEndpoint("ep", null, null);
        final TestChannel other = accept(ep);
        final TestChannel own = accept(ep);
        own.closed = true;

        assertError(DestinationUnknownException.class,
                () -> ep.sendMessage(answer(ep, CONSUMER + "/c", own)));

        assertEquals(0, other.frames.size());
        assertEquals("connections opened", 0, binding.opened.size());
    }

    /**
     * A peer that states the address of a local endpoint gets its answer; the
     * endpoint does not.
     */
    @Test(timeout = 10000)
    public void anAnswerToAPeerIsNotDeliveredToALocalEndpoint() throws Exception {
        binding = new TestBinding();
        transport = transport(binding, null);
        final MALEndpoint ep = transport.createEndpoint("ep", null, null);
        final TestChannel peer = new TestChannel(TestChannel.Outcome.WRITTEN);

        ep.sendMessage(answer(ep, ep.getURI().getValue(), peer));

        assertEquals(1, peer.frames.size());
    }

    /**
     * @return A connection of a peer that states the address of the consumer.
     */
    private TestChannel accept(final MALEndpoint ep) throws Exception {
        final TestChannel accepted = new TestChannel(TestChannel.Outcome.WRITTEN);
        transport.receive(accepted, request(transport, CONSUMER + "/c", ep.getURI()));
        waitUntil(() -> accepted.getRemoteURI() != null);
        return accepted;
    }

    private static MALMessage answer(final MALEndpoint ep, final String to,
            final ChainChannel connection) throws MALException {
        final MALMessage answer = reply(ep, to);
        ((TransportMessage) answer).setConnection(connection);
        return answer;
    }

    @Test(timeout = 10000)
    public void closingASupersededChannelKeepsThePeer() throws Exception {
        binding = new TestBinding();
        transport = transport(binding, null);
        final MALEndpoint ep = transport.createEndpoint("ep", null, null);
        final List<String> lost = new CopyOnWriteArrayList<String>();
        ep.setMessageListener(new Listener() {
            @Override
            public void onConnectionLost(final MALEndpoint endpoint, final String prefix) {
                lost.add(prefix);
            }
        });
        ep.startMessageDelivery();
        final TestChannel first = new TestChannel(TestChannel.Outcome.WRITTEN);
        transport.receive(first, request(transport, CONSUMER + "/c", ep.getURI()));
        waitUntil(() -> first.getRemoteURI() != null);
        first.closed = true; // the consumer reconnected before the first close was reported
        final TestChannel second = new TestChannel(TestChannel.Outcome.WRITTEN);
        transport.receive(second, request(transport, CONSUMER + "/c", ep.getURI()));
        waitUntil(() -> second.getRemoteURI() != null);

        transport.closeConnection(null, first);
        assertEquals("the consumer is still connected", "[]", lost.toString());
        ep.sendMessage(reply(ep, CONSUMER + "/c"));
        assertEquals(1, second.frames.size());
    }

    private static ChainTransport transport(final TestBinding binding,
            final String disabledProperty) throws MALException {
        final Map<String, String> properties = new HashMap<String, String>();
        if (disabledProperty != null) {
            properties.put(disabledProperty, "false");
        }
        final ChainTransport transport = new ChainTransport(PROTOCOL, binding, properties);
        transport.init();
        return transport;
    }

    private static MALMessage message(final MALEndpoint ep, final String to) throws MALException {
        return ep.createMessage(new Blob(new byte[0]), new URI(to), Time.now(),
                InteractionType.SEND, null, 1L, new UShort(1), new UShort(1), new UShort(1),
                new UOctet((short) 1), false, new NamedValueList(), null);
    }

    /**
     * @return A response to a request that the peer, a consumer, sent.
     */
    private static MALMessage reply(final MALEndpoint ep, final String to) throws MALException {
        return ep.createMessage(new Blob(new byte[0]), new URI(to), Time.now(),
                InteractionType.REQUEST, MALRequestOperation.REQUEST_RESPONSE_STAGE, 1L,
                new UShort(1), new UShort(1), new UShort(1),
                new UOctet((short) 1), false, new NamedValueList(), null);
    }

    private static TransportMessage request(final ChainTransport transport, final String from,
            final URI to) {
        final MALMessageHeader header = new MALMessageHeader(
                new org.ccsds.moims.mo.mal.structures.Identifier(from), new Blob(new byte[0]),
                new org.ccsds.moims.mo.mal.structures.Identifier(to.getValue()), Time.now(),
                InteractionType.SEND, null, 7L, new UShort(1), new UShort(1), new UShort(1),
                new UOctet((short) 1), false, new NamedValueList());
        return new TransportMessage(header,
                esa.mo.mal.impl.transport.body.LazyMessageBody.createMessageBody(header,
                        transport.getStreamFactory(), new Object[0]),
                transport.getStreamFactory(), null);
    }

    private static void assertError(final Class<? extends MOErrorException> expected,
            final Send send) throws Exception {
        try {
            send.run();
            fail("expected " + expected.getSimpleName());
        } catch (MALTransmitErrorException ex) {
            assertSame(expected, ex.getStandardError().getClass());
        }
    }

    private static void waitUntil(final Condition condition) throws InterruptedException {
        final long deadline = System.currentTimeMillis() + 5000;
        while (!condition.holds()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("condition not reached in time");
            }
            Thread.sleep(10);
        }
    }

    private interface Send {

        void run() throws Exception;
    }

    private interface Condition {

        boolean holds();
    }

    /**
     * A binding whose channels are {@link TestChannel}s.
     */
    private static final class TestBinding implements TransportBinding {

        final List<TestChannel> opened = new CopyOnWriteArrayList<TestChannel>();
        volatile TestChannel.Outcome next = TestChannel.Outcome.WRITTEN;
        volatile long resultTimeout = 5000;
        volatile Exception encodeFailure;

        @Override
        public char serviceDelimiter() {
            return '/';
        }

        @Override
        public boolean supportsRouting() {
            return false;
        }

        @Override
        public void open(final TransportContext context) {
            // nothing to open
        }

        @Override
        public String address() {
            return "local:1";
        }

        @Override
        public ChainChannel connect(final MALMessageHeader header, final String remoteRootURI) {
            final TestChannel channel = new TestChannel(next);
            channel.setRemoteURI(remoteRootURI);
            opened.add(channel);
            return channel;
        }

        @Override
        public byte[] encode(final String destinationRootURI, final String destinationURI,
                final String targetURI, final TransportMessage message) throws Exception {
            if (encodeFailure != null) {
                throw encodeFailure;
            }
            return destinationURI.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }

        @Override
        public void close() {
            // nothing to close
        }

        @Override
        public long resultTimeoutMillis(final long deliveryTimeoutMillis) {
            return resultTimeout;
        }
    }

    /**
     * A channel that encodes on the sender's thread, as a chain without a
     * worker pool does, and completes each write as configured.
     */
    private static final class TestChannel implements ChainChannel {

        enum Outcome {
            WRITTEN, FAIL, NEVER
        }

        final List<byte[]> frames = new CopyOnWriteArrayList<byte[]>();
        final List<CompletableFuture<Void>> written = new CopyOnWriteArrayList<CompletableFuture<Void>>();
        private final Outcome outcome;
        volatile boolean admit = true;
        volatile boolean closed;
        private volatile String remoteURI;

        TestChannel(final Outcome outcome) {
            this.outcome = outcome;
        }

        @Override
        public CompletableFuture<Void> send(final MALMessage message,
                final CodecStage.Encoding encoding) throws MALException {
            if (!admit) {
                throw new MALException("egress full");
            }
            frames.add(encoding.encode());
            final CompletableFuture<Void> future = new CompletableFuture<Void>();
            written.add(future);
            if (outcome == Outcome.WRITTEN) {
                future.complete(null);
            } else if (outcome == Outcome.FAIL) {
                future.completeExceptionally(new java.io.IOException("connection reset"));
            }
            return future;
        }

        @Override
        public boolean isClosed() {
            return closed;
        }

        @Override
        public void close() {
            closed = true;
        }

        @Override
        public String getRemoteURI() {
            return remoteURI;
        }

        @Override
        public void setRemoteURI(final String uri) {
            this.remoteURI = uri;
        }
    }

    /**
     * A listener that ignores everything not overridden.
     */
    private static class Listener implements MALMessageListener {

        @Override
        public void onMessage(final MALEndpoint endpoint, final MALMessage msg) {
        }

        @Override
        public void onMessages(final MALEndpoint endpoint, final MALMessage[] msgList) {
        }

        @Override
        public void onInternalError(final MALEndpoint endpoint, final Throwable err) {
        }

        @Override
        public void onTransmitError(final MALEndpoint endpoint, final MALMessageHeader header,
                final MOErrorException err, final Map qosMap) {
        }
    }
}
