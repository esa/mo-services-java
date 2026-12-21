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

        if (InteractionStages.isReply(message.getHeader())) {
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
     * Stops taking and dispatching messages.
     */
    void shutdown() {
        receiver.shutdown();
        dispatchers.shutdown();
        replyDispatchers.shutdown();
    }
}
