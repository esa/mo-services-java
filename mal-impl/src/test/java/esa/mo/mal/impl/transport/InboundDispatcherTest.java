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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import esa.mo.mal.impl.transport.body.LazyMessageBody;
import esa.mo.mal.impl.transport.util.TransportThreadFactory;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.ccsds.moims.mo.mal.MALProgressOperation;
import org.ccsds.moims.mo.mal.MALPubSubOperation;
import org.ccsds.moims.mo.mal.MALRequestOperation;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.junit.Test;

/**
 * Tests how the {@link InboundDispatcher} hands the received messages to the
 * MAL.
 */
public class InboundDispatcherTest {

    private static final long WAIT_SECONDS = 2;

    /**
     * A provider handler that makes a synchronous call blocks its dispatcher
     * thread until the reply to that call is dispatched. The reply must not
     * need a dispatcher thread that such handlers hold: with every thread
     * blocked like this, the replies were never dispatched and the MAL
     * deadlocked.
     */
    @Test
    public void aReplyIsDispatchedWhileEveryDispatcherThreadWaitsForOne() throws Exception {
        final CountDownLatch replyDispatched = new CountDownLatch(1);
        final CountDownLatch requestHandled = new CountDownLatch(1);
        final boolean[] replyArrivedInTime = {false};

        final Consumer<TransportMessage> mal = message -> {
            if (isRequest(message)) {
                // The provider handler calls another service and waits for its reply
                try {
                    replyArrivedInTime[0] = replyDispatched.await(WAIT_SECONDS, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                requestHandled.countDown();
            } else {
                replyDispatched.countDown();
            }
        };

        final InboundDispatcher inbound = new InboundDispatcher(dispatcherThreads(1), mal);
        try {
            inbound.receive(message(InteractionType.REQUEST, MALRequestOperation.REQUEST_STAGE, 1), null);
            inbound.receive(message(InteractionType.REQUEST, MALRequestOperation.REQUEST_RESPONSE_STAGE, 2),
                    null);

            assertTrue("The request was not handled", requestHandled.await(2 * WAIT_SECONDS, TimeUnit.SECONDS));
            assertTrue("The reply was not dispatched while the request handler waited for it",
                    replyArrivedInTime[0]);
        } finally {
            inbound.shutdown();
        }
    }

    /**
     * The messages of one transaction are dispatched one after the other, in
     * the order received.
     */
    @Test
    public void theRepliesOfOneTransactionAreDispatchedInOrder() throws Exception {
        final List<Integer> stages = Collections.synchronizedList(new ArrayList<>());
        final CountDownLatch allDispatched = new CountDownLatch(3);

        final Consumer<TransportMessage> mal = message -> {
            stages.add((int) message.getHeader().getInteractionStage().getValue());
            allDispatched.countDown();
        };

        final InboundDispatcher inbound = new InboundDispatcher(new HashMap<>(), mal);
        try {
            inbound.receive(message(InteractionType.PROGRESS, MALProgressOperation.PROGRESS_ACK_STAGE, 7), null);
            inbound.receive(message(InteractionType.PROGRESS, MALProgressOperation.PROGRESS_UPDATE_STAGE, 7), null);
            inbound.receive(message(InteractionType.PROGRESS, MALProgressOperation.PROGRESS_RESPONSE_STAGE, 7),
                    null);

            assertTrue("Not every reply was dispatched", allDispatched.await(WAIT_SECONDS, TimeUnit.SECONDS));
            assertEquals(List.of((int) MALProgressOperation._PROGRESS_ACK_STAGE,
                    (int) MALProgressOperation._PROGRESS_UPDATE_STAGE,
                    (int) MALProgressOperation._PROGRESS_RESPONSE_STAGE), stages);
        } finally {
            inbound.shutdown();
        }
    }

    /**
     * A provider deregisters in another transaction than it publishes. The
     * deregistration must not overtake the updates published before it, as the
     * broker refuses the updates of a provider that is not registered.
     */
    @Test
    public void aDeregistrationWaitsForTheEarlierUpdatesOfItsProvider() throws Exception {
        final List<Integer> handled = Collections.synchronizedList(new ArrayList<>());
        final CountDownLatch requestDispatched = new CountDownLatch(1);
        final CountDownLatch bothHandled = new CountDownLatch(2);

        final Consumer<TransportMessage> mal = message -> {
            if (message.getHeader().getInteractionType().getValue() == InteractionType.REQUEST_VALUE) {
                requestDispatched.countDown();
                return;
            }

            final int stage = message.getHeader().getInteractionStage().getValue();
            if (stage == MALPubSubOperation._PUBLISH_STAGE) {
                // The other thread dispatches the later messages in the meantime
                try {
                    requestDispatched.await(WAIT_SECONDS, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
            handled.add(stage);
            bothHandled.countDown();
        };

        final InboundDispatcher inbound = new InboundDispatcher(dispatcherThreads(2), mal);
        try {
            inbound.receive(message(InteractionType.PUBSUB, MALPubSubOperation.PUBLISH_STAGE, 1), null);
            inbound.receive(message(InteractionType.PUBSUB, MALPubSubOperation.PUBLISH_DEREGISTER_STAGE, 2),
                    null);
            inbound.receive(message(InteractionType.REQUEST, MALRequestOperation.REQUEST_STAGE, 3), null);

            assertTrue("Not every message was dispatched",
                    bothHandled.await(2 * WAIT_SECONDS, TimeUnit.SECONDS));
            assertEquals(List.of((int) MALPubSubOperation._PUBLISH_STAGE,
                    (int) MALPubSubOperation._PUBLISH_DEREGISTER_STAGE), handled);
        } finally {
            inbound.shutdown();
        }
    }

    /**
     * The messages that start an interaction go to the providers and brokers;
     * the others reply to an interaction that this process started.
     */
    @Test
    public void repliesAreToldApartFromTheMessagesThatStartAnInteraction() {
        assertFalse(InteractionStages.isReply(
                message(InteractionType.SEND, null, 1).getHeader()));
        assertFalse(InteractionStages.isReply(
                message(InteractionType.REQUEST, MALRequestOperation.REQUEST_STAGE, 1).getHeader()));
        assertFalse(InteractionStages.isReply(
                message(InteractionType.PROGRESS, MALProgressOperation.PROGRESS_STAGE, 1).getHeader()));
        assertFalse(InteractionStages.isReply(
                message(InteractionType.PUBSUB, MALPubSubOperation.REGISTER_STAGE, 1).getHeader()));
        assertFalse(InteractionStages.isReply(
                message(InteractionType.PUBSUB, MALPubSubOperation.PUBLISH_STAGE, 1).getHeader()));

        assertTrue(InteractionStages.isReply(
                message(InteractionType.REQUEST, MALRequestOperation.REQUEST_RESPONSE_STAGE, 1).getHeader()));
        assertTrue(InteractionStages.isReply(
                message(InteractionType.PROGRESS, MALProgressOperation.PROGRESS_UPDATE_STAGE, 1).getHeader()));
        assertTrue(InteractionStages.isReply(
                message(InteractionType.PUBSUB, MALPubSubOperation.NOTIFY_STAGE, 1).getHeader()));

        // A broker returns its error to the publisher in the PUBLISH stage
        assertTrue(InteractionStages.isReply(
                header(InteractionType.PUBSUB, MALPubSubOperation.PUBLISH_STAGE, 1, true)));
    }

    /**
     * A publisher registers, publishes and deregisters. An error in the PUBLISH
     * stage comes from its broker.
     */
    @Test
    public void theMessagesOfAPublisherAreToldApart() {
        assertTrue(InteractionStages.isFromPublisher(
                message(InteractionType.PUBSUB, MALPubSubOperation.PUBLISH_REGISTER_STAGE, 1).getHeader()));
        assertTrue(InteractionStages.isFromPublisher(
                message(InteractionType.PUBSUB, MALPubSubOperation.PUBLISH_STAGE, 1).getHeader()));
        assertTrue(InteractionStages.isFromPublisher(
                message(InteractionType.PUBSUB, MALPubSubOperation.PUBLISH_DEREGISTER_STAGE, 1).getHeader()));

        assertFalse(InteractionStages.isFromPublisher(
                header(InteractionType.PUBSUB, MALPubSubOperation.PUBLISH_STAGE, 1, true)));
        assertFalse(InteractionStages.isFromPublisher(
                message(InteractionType.PUBSUB, MALPubSubOperation.REGISTER_STAGE, 1).getHeader()));
        assertFalse(InteractionStages.isFromPublisher(
                message(InteractionType.PUBSUB, null, 1).getHeader()));
        assertFalse(InteractionStages.isFromPublisher(
                message(InteractionType.SEND, null, 1).getHeader()));
    }

    private static boolean isRequest(final TransportMessage message) {
        return message.getHeader().getInteractionStage().getValue() == MALRequestOperation._REQUEST_STAGE;
    }

    private static Map<String, String> dispatcherThreads(final int threads) {
        final Map<String, String> properties = new HashMap<>();
        properties.put(TransportThreadFactory.INPUT_PROCESSORS_PROPERTY, String.valueOf(threads));
        return properties;
    }

    private static TransportMessage message(final InteractionType type, final UOctet stage,
            final long transactionId) {
        return new TransportMessage(header(type, stage, transactionId, false),
                (LazyMessageBody) null, null, null);
    }

    private static MALMessageHeader header(final InteractionType type, final UOctet stage,
            final long transactionId, final boolean isError) {
        return new MALMessageHeader(
                new Identifier("maltcp://consumer"),
                new Blob(new byte[0]),
                new Identifier("maltcp://provider"),
                Time.now(),
                type,
                stage,
                transactionId,
                new UShort(1),
                new UShort(1),
                new UShort(1),
                new UOctet((short) 1),
                isError,
                new NamedValueList());
    }
}
