/* ----------------------------------------------------------------------------
 * Copyright (C) 2013      European Space Agency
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
package esa.mo.mal.impl;

import esa.mo.mal.impl.interactionpatterns.*;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.logging.Level;
import org.ccsds.moims.mo.mal.*;
import org.ccsds.moims.mo.mal.consumer.MALInteractionListener;
import org.ccsds.moims.mo.mal.provider.MALPublishInteractionListener;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.transport.*;

/**
 * The interaction map is responsible for maintaining the state of consumer
 * initiated interactions for a MAL instance. New transactions are added using
 * the creatTransaction methods. Synchronous consumer interactions are handled
 * by calling waitForResponse, and any message received is 'handled' using the
 * handleStage method.
 *
 * When a new interaction is created, an interaction handler class is created
 * which is responsible for ensuring the correct stages are received in the
 * correct order.
 */
public class InteractionConsumerMap {

    // This object will be shared across. It is thread-safe, so can be static!
    private final static InteractionTimeout INTERACTION_TIMEOUT = new InteractionTimeout();

    // Calls the listeners about the errors that arise on the consumer's side.
    // The thread that reports the error is not used for it: a listener can wait
    // for another interaction, which needs the threads of timeout and transport
    private final static ExecutorService ERROR_REPORTS = Executors.newCachedThreadPool(task -> {
        final Thread thread = new Thread(task, "MAL_Interaction_Error");
        thread.setDaemon(true);
        return thread;
    });

    private final Map<Long, Transaction> transactions = new HashMap<>();

    private final Map<Long, OperationResponseHolder> syncOpResponseMap = new HashMap<>();

    private final InteractionTimeout interactionTimeout;

    /**
     * Constructor.
     */
    public InteractionConsumerMap() {
        this(INTERACTION_TIMEOUT);
    }

    /**
     * Constructor.
     *
     * @param interactionTimeout The time limit of the interactions.
     */
    InteractionConsumerMap(final InteractionTimeout interactionTimeout) {
        this.interactionTimeout = interactionTimeout;
    }

    /**
     * Creates a new transaction.
     *
     * @param interactionType The interaction type.
     * @param syncOperation Sync Operation
     * @param listener The MAL interaction listener
     * @return The transaction id.
     * @throws MALInteractionException When the interaction type is not
     * supported.
     */
    public Long createTransaction(final InteractionType interactionType, final boolean syncOperation,
            final MALInteractionListener listener) throws MALInteractionException {
        synchronized (transactions) {
            final Long oTransId = TransactionIdCounter.nextTransactionId();

            IPConsumerHandler handler = null;
            OperationResponseHolder responseHandler = new OperationResponseHolder(listener);

            switch (interactionType.getValue()) {
                case InteractionType.SEND_VALUE:
                    // do nothing as no handler is required for SEND interaction
                    break;
                case InteractionType.SUBMIT_VALUE:
                    handler = new SubmitIPConsumerHandler(syncOperation, responseHandler);
                    break;
                case InteractionType.REQUEST_VALUE:
                    handler = new RequestIPConsumerHandler(syncOperation, responseHandler);
                    break;
                case InteractionType.INVOKE_VALUE:
                    handler = new InvokeIPConsumerHandler(syncOperation, responseHandler);
                    break;
                case InteractionType.PROGRESS_VALUE:
                    handler = new ProgressIPConsumerHandler(syncOperation, responseHandler);
                    break;
                case InteractionType.PUBSUB_VALUE:
                    handler = new PubSubIPConsumerHandler(syncOperation, responseHandler);
                    break;
                default:
                    throw new MALInteractionException(new InternalException("Pattern not supported"));
            }

            if (handler != null) {
                transactions.put(oTransId, new Transaction(handler));

                if (syncOperation) {
                    synchronized (syncOpResponseMap) {
                        syncOpResponseMap.put(oTransId, responseHandler);
                    }
                }
            }

            return oTransId;
        }
    }

    /**
     * Creates a publish-subscribe transaction
     *
     * @param syncOperation The sync operation.
     * @param listener The MAL interaction listener.
     * @return The transaction id.
     */
    public Long createPubSubTransaction(final boolean syncOperation, final MALPublishInteractionListener listener) {
        synchronized (transactions) {
            final Long oTransId = TransactionIdCounter.nextTransactionId();

            OperationResponseHolder responseHolder = new OperationResponseHolder(listener);
            transactions.put(oTransId, new Transaction(
                    new PubSubIPConsumerHandler(syncOperation, responseHolder)));

            if (syncOperation) {
                synchronized (syncOpResponseMap) {
                    syncOpResponseMap.put(oTransId, responseHolder);
                }
            }

            return oTransId;
        }
    }

    /**
     * Continues a transaction.
     *
     * @param interactionType Interaction type.
     * @param lastInteractionStage The last interaction state.
     * @param oTransId The transaction id.
     * @param listener The MAL interaction listener.
     * @throws MALException When the transaction is already in use.
     * @throws MALInteractionException When the interaction type is not
     * supported.
     */
    public void continueTransaction(final InteractionType interactionType,
            final UOctet lastInteractionStage, final Long oTransId,
            final MALInteractionListener listener) throws MALException, MALInteractionException {
        synchronized (transactions) {
            if (transactions.containsKey(oTransId)) {
                throw new MALException("Transaction Id already in use and cannot be continued");
            }

            IPConsumerHandler handler = null;
            OperationResponseHolder responseHolder = new OperationResponseHolder(listener);

            switch (interactionType.getValue()) {
                case InteractionType.SUBMIT_VALUE:
                    handler = new SubmitIPConsumerHandler(responseHolder);
                    break;
                case InteractionType.REQUEST_VALUE:
                    handler = new RequestIPConsumerHandler(responseHolder);
                    break;
                case InteractionType.INVOKE_VALUE:
                    handler = new InvokeIPConsumerHandler(false, responseHolder);
                    break;
                case InteractionType.PROGRESS_VALUE:
                    handler = new ProgressIPConsumerHandler(false, responseHolder);
                    break;
                case InteractionType.PUBSUB_VALUE:
                    handler = new PubSubIPConsumerHandler(responseHolder);
                    break;
                default:
                    throw new MALInteractionException(new InternalException("Pattern not supported"));
            }

            transactions.put(oTransId, new Transaction(handler));
        }
    }

    /**
     * Starts the time limit of the provider's answer, once the message that
     * initiates a transaction was sent.
     *
     * @param request The header of the message.
     */
    void awaitAnswer(final MALMessageHeader request) {
        synchronized (transactions) {
            final Transaction transaction = transactions.get(request.getTransactionId());
            if (transaction != null) {
                transaction.request = request;
                startTimeLimit(transaction);
            }
        }
    }

    /**
     * Forgets a transaction whose first message was not sent: no answer will
     * come that would end it.
     *
     * @param id The transaction id.
     */
    void forget(final Long id) {
        remove(id);
        synchronized (syncOpResponseMap) {
            syncOpResponseMap.remove(id);
        }
    }

    /**
     * Waits for a response message.
     *
     * @param id The transaction id.
     * @return MAL response message.
     * @throws MALInteractionException When something goes wrong.
     */
    public MALMessage waitForResponse(final Long id) throws MALInteractionException {
        OperationResponseHolder holder;

        synchronized (syncOpResponseMap) {
            holder = syncOpResponseMap.get(id);
        }

        if (holder == null) {
            MALContextFactoryImpl.LOGGER.log(Level.WARNING,
                    "No key found in service maps to wait for response! {0}", id);
            return null;
        }

        // Wait until ready...
        holder.waitForResponseSignal();

        // delete entry from synchronous Operation Responses map
        synchronized (syncOpResponseMap) {
            MALContextFactoryImpl.LOGGER.log(Level.FINE,
                    "Removing handler from sync service map: {0}", id);
            syncOpResponseMap.remove(id);
        }

        return holder.getResult(); // must have value now
    }

    /**
     * Handles a MAL stage. The messages of a transaction are handled one at a
     * time, and independently of the other transactions, so that a listener can
     * start another interaction and wait for it.
     *
     * @param msg The MAL message.
     * @throws MALInteractionException When the message could not be handled.
     * @throws MALException When no handler was found for the transaction id.
     */
    public void handleStage(final MALMessage msg) throws MALInteractionException, MALException {
        final Long id = msg.getHeader().getTransactionId();
        final Transaction transaction;

        synchronized (transactions) {
            transaction = transactions.get(id);
        }

        if (transaction != null) {
            final IPConsumerHandler handler = transaction.handler;

            synchronized (handler) {
                if (!handler.finished()) {
                    setHandling(transaction, true);
                    try {
                        handler.handleStage(msg);
                    } finally {
                        if (handler.finished()) {
                            // delete entry from trans map
                            MALContextFactoryImpl.LOGGER.log(Level.FINE, "The transaction is "
                                    + "finished! Removing handler with transactionId: {0}", id);
                            remove(id);
                        }
                        setHandling(transaction, false);
                    }
                    return;
                }
            }
        }

        String txt = "The transaction handler could not be found for transactionId: "
                + id + "\nMessage header: " + msg.getHeader()
                + "\n This error usually happens because the interaction has already "
                + "ended, for example by the interaction timeout, or because the "
                + "messages are being received out-of-order in the MAL layer. "
                + "In the second case, the problem is typically in the transport "
                + "layer and usually is related with threading.";

        MALContextFactoryImpl.LOGGER.log(Level.WARNING, txt);
        throw new MALException(txt);
    }

    /**
     * Handles a MAL message error. The consumer is told about it from another
     * thread.
     *
     * @param hdr MAL message header.
     * @param err MAL error exception
     * @param qosMap QoS level.
     */
    public void handleError(final MALMessageHeader hdr, final MOErrorException err, final Map qosMap) {
        final Long id = hdr.getTransactionId();
        // delete entry from trans map
        final Transaction transaction = remove(id);

        if (transaction == null) {
            MALContextFactoryImpl.LOGGER.log(Level.WARNING,
                    "No key found in service maps to get listener! {0} {1}",
                    new Object[]{id, hdr}
            );
            return;
        }

        MALContextFactoryImpl.LOGGER.log(Level.FINE,
                "Removing handler from service maps: {0}", id);
        reportError(transaction, hdr, err, qosMap);
    }

    private void reportError(final Transaction transaction, final MALMessageHeader hdr,
            final MOErrorException err, final Map qosMap) {
        final IPConsumerHandler handler = transaction.handler;

        ERROR_REPORTS.execute(() -> {
            synchronized (handler) {
                try {
                    // The last message can have arrived in the meantime
                    if (!handler.finished()) {
                        handler.handleError(hdr, err, qosMap);
                    }
                } catch (RuntimeException ex) {
                    MALContextFactoryImpl.LOGGER.log(Level.SEVERE,
                            "MAL error handler threw an exception!", ex);
                }
            }
        });
    }

    /**
     * Removes a transaction and ends its time limit.
     *
     * @param id The transaction id.
     * @return The transaction, or null if it is not known.
     */
    private Transaction remove(final Long id) {
        synchronized (transactions) {
            final Transaction transaction = transactions.remove(id);
            if (transaction != null) {
                transaction.endTimeLimit();
            }
            return transaction;
        }
    }

    /**
     * Sets if a message of the transaction is being handled. The time limit is
     * for the provider, so it does not run while the consumer is busy.
     */
    private void setHandling(final Transaction transaction, final boolean isHandling) {
        synchronized (transactions) {
            transaction.isHandling = isHandling;
            startTimeLimit(transaction);
        }
    }

    /**
     * Starts the time limit of the next message of a transaction, if one is
     * awaited. Called with {@link #transactions} locked.
     */
    private void startTimeLimit(final Transaction transaction) {
        transaction.endTimeLimit();
        final MALMessageHeader request = transaction.request;

        if (request != null && !transaction.isHandling
                && transactions.get(request.getTransactionId()) == transaction) {
            final int limit = transaction.limit;
            transaction.timeLimit = interactionTimeout.start(() -> endByTimeout(transaction, limit));
        }
    }

    private void endByTimeout(final Transaction transaction, final int limit) {
        final MALMessageHeader request;

        synchronized (transactions) {
            if (transaction.limit != limit) {
                return; // A message arrived at the last moment
            }
            request = transaction.request;
            remove(request.getTransactionId());
        }

        reportError(transaction, request, interactionTimeout.createError(), null);
    }

    /**
     * A transaction, and how long it waits for the next message.
     */
    private static final class Transaction {

        private final IPConsumerHandler handler;
        // Null until it was sent
        private MALMessageHeader request;
        private boolean isHandling;
        // Null if none is running
        private Future<?> timeLimit;
        // Counts the time limits, to know the one that is running
        private int limit;

        Transaction(final IPConsumerHandler handler) {
            this.handler = handler;
        }

        void endTimeLimit() {
            limit++;
            if (timeLimit != null) {
                timeLimit.cancel(false);
                timeLimit = null;
            }
        }
    }
}
