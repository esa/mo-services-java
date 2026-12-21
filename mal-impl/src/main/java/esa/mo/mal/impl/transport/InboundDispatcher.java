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

import esa.mo.mal.impl.transport.util.TransportThreadFactory;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.logging.Level;
import org.ccsds.moims.mo.mal.MALInvokeOperation;
import org.ccsds.moims.mo.mal.MALProgressOperation;
import org.ccsds.moims.mo.mal.MALPubSubOperation;
import org.ccsds.moims.mo.mal.MALRequestOperation;
import org.ccsds.moims.mo.mal.MALSubmitOperation;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;

/**
 * Hands received messages to the MAL: one thread takes them in the order they
 * were received and queues each by transaction, and a pool dispatches the
 * queues, so that the messages of one transaction are dispatched in the order
 * received while different transactions are dispatched in parallel.
 * <p>
 * The replies to the interactions that this process initiated, as a consumer,
 * a subscriber or a publisher, are dispatched by a pool of their own. A
 * provider handler that makes a synchronous call holds its dispatcher thread
 * until the reply arrives: if the replies needed a thread of the same pool,
 * handlers that held every thread would wait for replies that could never be
 * dispatched.
 */
final class InboundDispatcher {

    private final Consumer<TransportMessage> dispatch;
    private final ExecutorService receiver;
    private final ExecutorService dispatchers;
    private final ExecutorService replyDispatchers;
    private final Map<Long, IncomingMessageDispatcher> transactionQueues = new HashMap<>();
    private final Map<Long, IncomingMessageDispatcher> replyQueues = new HashMap<>();

    /**
     * @param properties The transport's properties, which size the dispatcher
     * pools; may be null.
     * @param dispatch Dispatches one message to its endpoint.
     */
    InboundDispatcher(final Map properties, final Consumer<TransportMessage> dispatch) {
        this.dispatch = dispatch;
        this.receiver = Executors.newSingleThreadExecutor(
                new TransportThreadFactory("Transport_Decoder"));
        this.dispatchers = TransportThreadFactory.createDispatcherExecutor(properties,
                "Transport_Dispatcher");
        this.replyDispatchers = TransportThreadFactory.createDispatcherExecutor(properties,
                "Transport_Reply_Dispatcher");
    }

    /**
     * Takes a received message on the receiving thread, in the order
     * received: runs the given registration first, then queues the message.
     *
     * @param message The received message.
     * @param registration Run before the message is queued; may be null.
     */
    void receive(final TransportMessage message, final Runnable registration) {
        receiver.submit(() -> {
            ChainTransport.LOGGER.log(Level.FINE, "Receiving message : {0}",
                    message.getHeader().getTransactionId());
            if (registration != null) {
                registration.run();
            }
            queue(message);
        });
    }

    /**
     * Runs a task on the receiving thread, in order with the messages taken
     * by {@link #receive}.
     *
     * @param task The task.
     */
    void run(final Runnable task) {
        receiver.submit(task);
    }

    /**
     * Queues a message for dispatch behind the earlier messages of its
     * transaction.
     *
     * @param message The message.
     */
    void queue(final TransportMessage message) {
        final Long transactionId = message.getHeader().getTransactionId();
        ChainTransport.LOGGER.log(Level.FINE, "Queuing message : {0}", transactionId);

        if (isReply(message.getHeader())) {
            queue(message, replyQueues, replyDispatchers);
        } else {
            queue(message, transactionQueues, dispatchers);
        }
    }

    private void queue(final TransportMessage message,
            final Map<Long, IncomingMessageDispatcher> queues, final ExecutorService pool) {
        final Long transactionId = message.getHeader().getTransactionId();

        synchronized (queues) {
            final IncomingMessageDispatcher queue = queues.get(transactionId);
            if (queue == null) {
                final IncomingMessageDispatcher created = new IncomingMessageDispatcher(dispatch,
                        message);
                queues.put(transactionId, created);
                pool.submit(created);
            } else if (queue.addMessage(message)) {
                // The queue had finished: it runs again.
                pool.submit(queue);
            }

            final Iterator<IncomingMessageDispatcher> all = queues.values().iterator();
            while (all.hasNext()) {
                if (all.next().isFinished()) {
                    all.remove();
                }
            }
        }
    }

    /**
     * Whether a message replies to an interaction that this process initiated,
     * as a consumer, a subscriber or a publisher. The MAL hands a reply to the
     * consumer side that waits for it, never to a provider handler.
     *
     * @param header The header of the message.
     * @return true for a reply; false for a message that initiates an
     * interaction, which a provider or a broker handles.
     */
    static boolean isReply(final MALMessageHeader header) {
        final UOctet oStage = header.getInteractionStage();
        if (oStage == null) {
            return false; // A SEND has no stage and no reply
        }

        final short stage = oStage.getValue();
        switch (header.getInteractionType().getValue()) {
            case InteractionType.SUBMIT_VALUE:
                return stage == MALSubmitOperation._SUBMIT_ACK_STAGE;
            case InteractionType.REQUEST_VALUE:
                return stage == MALRequestOperation._REQUEST_RESPONSE_STAGE;
            case InteractionType.INVOKE_VALUE:
                return stage == MALInvokeOperation._INVOKE_ACK_STAGE
                        || stage == MALInvokeOperation._INVOKE_RESPONSE_STAGE;
            case InteractionType.PROGRESS_VALUE:
                return stage == MALProgressOperation._PROGRESS_ACK_STAGE
                        || stage == MALProgressOperation._PROGRESS_UPDATE_STAGE
                        || stage == MALProgressOperation._PROGRESS_RESPONSE_STAGE;
            case InteractionType.PUBSUB_VALUE:
                switch (stage) {
                    case MALPubSubOperation._REGISTER_ACK_STAGE:
                    case MALPubSubOperation._PUBLISH_REGISTER_ACK_STAGE:
                    case MALPubSubOperation._DEREGISTER_ACK_STAGE:
                    case MALPubSubOperation._PUBLISH_DEREGISTER_ACK_STAGE:
                    case MALPubSubOperation._NOTIFY_STAGE:
                        return true;
                    case MALPubSubOperation._PUBLISH_STAGE:
                        // A broker returns its error to the publisher in this stage
                        return Boolean.TRUE.equals(header.getIsErrorMessage());
                    default:
                        return false;
                }
            default:
                return false;
        }
    }

    /**
     * Stops taking and dispatching messages.
     */
    void shutdown() {
        receiver.shutdown();
        dispatchers.shutdown();
        replyDispatchers.shutdown();
    }
}
