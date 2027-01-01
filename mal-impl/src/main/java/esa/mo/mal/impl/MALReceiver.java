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

import esa.mo.mal.impl.broker.MALBrokerBindingImpl;
import esa.mo.mal.impl.broker.MALBrokerHandlerImpl;
import org.ccsds.moims.mo.mal.broker.MALBrokerHandler;
import esa.mo.mal.impl.interactionpatterns.InvokeIPProviderHandler;
import esa.mo.mal.impl.interactionpatterns.ProgressIPProviderHandler;
import esa.mo.mal.impl.interactionpatterns.PubSubIPProviderHandler;
import esa.mo.mal.impl.interactionpatterns.RequestIPProviderHandler;
import esa.mo.mal.impl.interactionpatterns.SendIPProviderHandler;
import esa.mo.mal.impl.interactionpatterns.SubmitIPProviderHandler;
import esa.mo.mal.impl.transport.Endpoint;
import esa.mo.mal.impl.transport.TransportMessage;
import esa.mo.mal.impl.transport.body.UnreadableBodyException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import org.ccsds.moims.mo.mal.*;
import org.ccsds.moims.mo.mal.accesscontrol.MALAccessControl;
import org.ccsds.moims.mo.mal.consumer.MALInteractionListener;
import org.ccsds.moims.mo.mal.provider.*;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.*;

/**
 * This class is the main class for handling received messages.
 */
public class MALReceiver implements MALMessageListener {

    private final MALSender sender;
    private final MALAccessControl securityManager;
    private final InteractionConsumerMap consumersMap;
    private final Map<String, MALBrokerBindingImpl> brokers;
    private final Map<EndPointPair, Address> providerEndpointMap = new HashMap<>();
    private final InteractionPubSubMap pubSubMap;

    /**
     * Constructor
     *
     * @param sender Sender
     * @param securityManager Security manager
     * @param imap Interaction consumers
     * @param psmap Interaction PuSub map
     * @param brokers Brokers
     */
    MALReceiver(final MALSender sender,
            final MALAccessControl securityManager,
            final InteractionConsumerMap imap,
            final InteractionPubSubMap psmap,
            final Map<String, MALBrokerBindingImpl> brokers) {
        this.sender = sender;
        this.securityManager = securityManager;
        this.consumersMap = imap;
        this.pubSubMap = psmap;
        this.brokers = brokers;
    }

    @Override
    public void onInternalError(final MALEndpoint callingEndpoint, final Throwable err) {
        MALContextFactoryImpl.LOGGER.severe("MAL Receiving ERROR!");
    }

    @Override
    public void onTransmitError(final MALEndpoint callingEndpoint,
            final MALMessageHeader srcMessageHeader,
            final MOErrorException err,
            final Map qosMap) {
        MALContextFactoryImpl.LOGGER.severe("MAL Receiving Transmission ERROR!");

        consumersMap.handleError(srcMessageHeader, err, qosMap);
    }

    @Override
    public void onConnectionLost(final MALEndpoint callingEndpoint, final String remoteUriPrefix) {
        // A consumer that is gone cannot be notified, so let the brokers drop
        // the subscriptions they are still holding on its behalf. Otherwise
        // each one is only dropped after a NOTIFY has failed to reach it.
        for (MALBrokerBindingImpl binding : brokers.values()) {
            MALBrokerHandler handler = binding.getBrokerImpl().getHandler();

            if (handler instanceof MALBrokerHandlerImpl) {
                ((MALBrokerHandlerImpl) handler).removeConsumerSubscriptions(remoteUriPrefix);
            }
        }
    }

    @Override
    public void onMessages(final MALEndpoint callingEndpoint, final MALMessage[] msgList) {
        for (MALMessage msgList1 : msgList) {
            onMessage(callingEndpoint, msgList1);
        }
    }

    /**
     * Entry point for this class, determines what to do with the received
     * message.
     *
     * @param callingEndpoint The endpoint that received this message.
     * @param msg The message.
     */
    @Override
    public void onMessage(final MALEndpoint callingEndpoint, MALMessage msg) {
        // Taken first: the access control may return another message
        final TransportMessage received = (msg instanceof TransportMessage)
                ? (TransportMessage) msg : null;
        Address address = null;

        try {
            msg = securityManager.check(msg);

            UOctet oStage = msg.getHeader().getInteractionStage();
            short stage = (oStage != null) ? oStage.getValue() : -1;

            MALContextFactoryImpl.LOGGER.fine("MAL Receiving message");

            switch (msg.getHeader().getInteractionType().getValue()) {
                case InteractionType.SEND_VALUE:
                    address = lookupAddress(callingEndpoint, msg, received);
                    handleSend(msg, address);
                    break;
                case InteractionType.SUBMIT_VALUE:
                    switch (stage) {
                        case MALSubmitOperation._SUBMIT_STAGE:
                            address = lookupAddress(callingEndpoint, msg, received);
                            handleSubmit(msg, address);
                            break;
                        case MALSubmitOperation._SUBMIT_ACK_STAGE:
                            consumersMap.handleStage(msg);
                            break;
                        default:
                            throw new MALException("Received unexpected stage of " + stage);
                    }
                    break;
                case InteractionType.REQUEST_VALUE:
                    switch (stage) {
                        case MALRequestOperation._REQUEST_STAGE:
                            address = lookupAddress(callingEndpoint, msg, received);
                            handleRequest(msg, address);
                            break;
                        case MALRequestOperation._REQUEST_RESPONSE_STAGE:
                            consumersMap.handleStage(msg);
                            break;
                        default:
                            throw new MALException("Received unexpected stage of " + stage);
                    }
                    break;
                case InteractionType.INVOKE_VALUE:
                    switch (stage) {
                        case MALInvokeOperation._INVOKE_STAGE:
                            address = lookupAddress(callingEndpoint, msg, received);
                            handleInvoke(msg, address);
                            break;
                        case MALInvokeOperation._INVOKE_ACK_STAGE:
                        case MALInvokeOperation._INVOKE_RESPONSE_STAGE:
                            consumersMap.handleStage(msg);
                            break;
                        default:
                            throw new MALException("Received unexpected stage of " + stage);
                    }
                    break;
                case InteractionType.PROGRESS_VALUE:
                    switch (stage) {
                        case MALProgressOperation._PROGRESS_STAGE:
                            address = lookupAddress(callingEndpoint, msg, received);
                            handleProgress(msg, address);
                            break;
                        case MALProgressOperation._PROGRESS_ACK_STAGE:
                        case MALProgressOperation._PROGRESS_UPDATE_STAGE:
                        case MALProgressOperation._PROGRESS_RESPONSE_STAGE:
                            consumersMap.handleStage(msg);
                            break;
                        default:
                            throw new MALException("Received unexpected stage of " + stage);
                    }
                    break;
                case InteractionType.PUBSUB_VALUE:
                    switch (stage) {
                        case MALPubSubOperation._REGISTER_ACK_STAGE:
                        case MALPubSubOperation._PUBLISH_REGISTER_ACK_STAGE:
                        case MALPubSubOperation._DEREGISTER_ACK_STAGE:
                        case MALPubSubOperation._PUBLISH_DEREGISTER_ACK_STAGE:
                            consumersMap.handleStage(msg);
                            break;
                        case MALPubSubOperation._REGISTER_STAGE:
                            address = lookupAddress(callingEndpoint, null, received);
                            handleRegister(msg, address);
                            break;
                        case MALPubSubOperation._PUBLISH_REGISTER_STAGE:
                            address = lookupAddress(callingEndpoint, null, received);
                            handlePublishRegister(msg, address);
                            break;
                        case MALPubSubOperation._PUBLISH_STAGE:
                            // Only brokers hold a provider endpoint for the PUBLISH
                            // operation. A publish error is returned to the publisher
                            // as a PUBLISH message with the isError flag set; the
                            // publisher is not a provider, so looking up its (absent)
                            // address would only log a spurious warning. handlePublish
                            // does not use the address for error messages anyway.
                            if (!msg.getHeader().getIsErrorMessage()) {
                                address = lookupAddress(callingEndpoint, null, received);
                            }
                            handlePublish(msg, address);
                            break;
                        case MALPubSubOperation._NOTIFY_STAGE:
                            handleNotify(msg, callingEndpoint, received);
                            break;
                        case MALPubSubOperation._DEREGISTER_STAGE:
                            address = lookupAddress(callingEndpoint, null, received);
                            handleDeregister(msg, address);
                            break;
                        case MALPubSubOperation._PUBLISH_DEREGISTER_STAGE:
                            address = lookupAddress(callingEndpoint, null, received);
                            handlePublishDeregister(msg, address);
                            break;
                        default:
                            throw new MALException("Received unexpected stage of " + stage);
                    }
                    break;
                default:
                    throw new MALException("Received unexpected interaction of: "
                            + msg.getHeader().getInteractionType().toString());
            }
        } catch (MALInteractionException ex) {
            // try to determine address info if null
            if (address == null) {
                address = lookupReturnAddress(callingEndpoint, msg, received);
            }

            final UOctet rspnInteractionStage = msg.getHeader().calculateReturnStage();

            if (rspnInteractionStage == null) {
                MALContextFactoryImpl.LOGGER.log(Level.WARNING,
                        "(1) Unable to return error, already a return message!", ex);
            } else {
                sender.returnError(address,
                        msg.getHeader(),
                        rspnInteractionStage,
                        ex.getStandardError());
            }
        } catch (UnreadableBodyException ex) { // It is in the log already
            final UOctet rspnInteractionStage = msg.getHeader().calculateReturnStage();

            if (rspnInteractionStage != null) {
                if (address == null) {
                    address = lookupReturnAddress(callingEndpoint, msg, received);
                }
                sender.returnError(address, msg.getHeader(), rspnInteractionStage, ex);
            }
        } catch (MALException ex) {
            // try to determine address info if null
            if (address == null) {
                address = lookupReturnAddress(callingEndpoint, msg, received);
            }

            final UOctet rspnInteractionStage = msg.getHeader().calculateReturnStage();

            if (rspnInteractionStage == null) {
                MALContextFactoryImpl.LOGGER.log(Level.WARNING,
                        "(2) Unable to return error, already a return message!", ex);
            } else {
                MALContextFactoryImpl.LOGGER.log(Level.WARNING,
                        "(3) Attempting to return error!", ex);
                sender.returnError(address, msg.getHeader(), rspnInteractionStage, ex);
            }
        }
    }

    /**
     * Adds a provider endpoint to the MAL receiver.
     *
     * @param localURI Local URI
     * @param service Endpoint service
     * @param address Endpoint address
     */
    public void addProviderEndpoint(final String localURI,
            final ServiceInfo service, final Address address) {
        final EndPointPair key = new EndPointPair(localURI, service);

        if (!providerEndpointMap.containsKey(key)) {
            MALContextFactoryImpl.LOGGER.log(Level.FINE,
                    "registerProviderEndpoint for {0}", key);
            providerEndpointMap.put(key, address);
        }
    }

    /**
     * Removes a provider endpoint from the MAL receiver.
     *
     * @param localURI Local URI
     * @param service Endpoint Service
     */
    public void removeProviderEndpoint(final String localURI, final ServiceInfo service) {
        final EndPointPair key = new EndPointPair(localURI, service);

        if (providerEndpointMap.containsKey(key)) {
            MALContextFactoryImpl.LOGGER.log(Level.FINE,
                    "deregisterProviderEndpoint for {0}", key);
            providerEndpointMap.remove(key);
        }
    }

    private void handleSend(final MALMessage msg, final Address address) throws MALInteractionException {
        try {
            MALInteractionHandler handler = address.getHandler();
            MALContextFactoryImpl.LOGGER.log(Level.FINE,
                    "handleSend for type {0}", handler);
            handler.handleSend(new SendIPProviderHandler(sender, msg), msg.getBody());
        } catch (UnreadableBodyException ex) {
            // It is in the log already, and nobody waits for an answer
        } catch (MALException ex) {
            MALContextFactoryImpl.LOGGER.log(Level.WARNING,
                    "Error generated during reception of SEND pattern, dropping: {0}", ex);
        }
    }

    private void handleSubmit(final MALMessage msg,
            final Address address) throws MALInteractionException {
        SubmitIPProviderHandler interaction = new SubmitIPProviderHandler(sender, address, msg);

        try {
            try {
                MALInteractionHandler handler = address.getHandler();
                MALContextFactoryImpl.LOGGER.log(Level.FINE,
                        "handleSubmit for {0} type {1}",
                        new Object[]{msg.getHeader().getTransactionId(), handler}
                );
                handler.handleSubmit(interaction, msg.getBody());
            } catch (MALInteractionException ex) {
                interaction.sendError(ex.getStandardError());
            }
        } catch (MALException ex) {
            sender.returnError(address,
                    msg.getHeader(),
                    MALSubmitOperation.SUBMIT_ACK_STAGE,
                    ex);
        }
    }

    private void handleRequest(final MALMessage msg,
            final Address address) throws MALInteractionException {
        RequestIPProviderHandler interaction = new RequestIPProviderHandler(sender, address, msg);

        try {
            try {
                MALInteractionHandler handler = address.getHandler();
                MALContextFactoryImpl.LOGGER.log(Level.FINE,
                        "handleRequest for {0} type {1}",
                        new Object[]{msg.getHeader().getTransactionId(), handler}
                );
                handler.handleRequest(interaction, msg.getBody());
            } catch (MALInteractionException ex) {
                interaction.sendError(ex.getStandardError());
            }
        } catch (MALException ex) {
            sender.returnError(address,
                    msg.getHeader(),
                    MALRequestOperation.REQUEST_RESPONSE_STAGE,
                    ex);
        }
    }

    private void handleInvoke(final MALMessage msg,
            final Address address) throws MALInteractionException {
        InvokeIPProviderHandler interaction = new InvokeIPProviderHandler(sender, address, msg);

        try {
            try {
                MALInteractionHandler handler = address.getHandler();
                MALContextFactoryImpl.LOGGER.log(Level.FINE,
                        "handleInvoke for {0} type {1}",
                        new Object[]{msg.getHeader().getTransactionId(), handler}
                );
                handler.handleInvoke(interaction, msg.getBody());
            } catch (MALInteractionException ex) {
                interaction.sendError(ex.getStandardError());
            } catch (RuntimeException ex) {
                MALContextFactoryImpl.LOGGER.log(Level.SEVERE,
                        "Unexpected RuntimeException in handleInvoke", ex);
                interaction.sendError(new InternalException(ex.getLocalizedMessage()));
            }
        } catch (MALException ex) {
            try {
                interaction.sendError(new InternalException(ex.getLocalizedMessage()));
            } catch (MALException noex) {
                // this exception cannot actually be thrown in this
                // implementation, therefore we can safely ignore it
            }
        }
    }

    private void handleProgress(final MALMessage msg,
            final Address address) throws MALInteractionException {
        ProgressIPProviderHandler interaction = new ProgressIPProviderHandler(sender, address, msg);

        try {
            try {
                MALInteractionHandler handler = address.getHandler();
                MALContextFactoryImpl.LOGGER.log(Level.FINE,
                        "handleProgresss for {0} type {1}",
                        new Object[]{msg.getHeader().getTransactionId(), handler}
                );
                handler.handleProgress(interaction, msg.getBody());
            } catch (MALInteractionException ex) {
                interaction.sendError(ex.getStandardError());
            } catch (RuntimeException ex) {
                MALContextFactoryImpl.LOGGER.log(Level.SEVERE,
                        "Unexpected RuntimeException in handleProgress", ex);
                interaction.sendError(new InternalException(ex.getLocalizedMessage()));
            }
        } catch (MALException ex) {
            try {
                interaction.sendError(new InternalException(ex.getLocalizedMessage()));
            } catch (MALException noex) {
                // this exception cannot actually be thrown in this
                // implementation, therefore we can safely ignore it
            }
        }
    }

    private void handleRegister(final MALMessage msg, final Address address)
            throws MALInteractionException, MALException {
        // find relevant broker
        final MALBrokerBindingImpl brokerHandler = brokers.get(msg.getHeader().getTo().getValue());

        if (null != brokerHandler) {
            if (msg.getBody() instanceof MALRegisterBody) {
                // update register list
                final MALInteraction interaction = new PubSubIPProviderHandler(sender, address, msg);
                final MALRegisterBody registerBody = (MALRegisterBody) msg.getBody();
                brokerHandler.getBrokerImpl().getHandler().handleRegister(
                        interaction, registerBody);

                // because we don't pass this upwards, we have to generate the ack
                sender.returnResponse(address,
                        msg.getHeader(),
                        MALPubSubOperation.REGISTER_ACK_STAGE,
                        interaction.getOperation(),
                        interaction.getQoSProperties(),
                        (Object[]) null);
            } else {
                sender.returnError(address,
                        msg.getHeader(),
                        MALPubSubOperation.REGISTER_ACK_STAGE,
                        new BadEncodingException("Body of register message must be of type Subscription"));
            }
        } else {
            sender.returnError(address,
                    msg.getHeader(),
                    MALPubSubOperation.REGISTER_ACK_STAGE,
                    new DestinationUnknownException("Broker unknown at this address"));
        }
    }

    private void handlePublishRegister(final MALMessage msg,
            final Address address) throws MALInteractionException, MALException {
        // find relevant broker
        final MALBrokerBindingImpl brokerHandler = brokers.get(msg.getHeader().getTo().getValue());

        if (brokerHandler != null) {
            if (isRefusedPublisher(brokerHandler, msg, address)) {
                return;
            }
            if (msg.getBody() instanceof MALPublishRegisterBody) {
                // update register list
                final MALInteraction interaction = new PubSubIPProviderHandler(sender, address, msg);
                brokerHandler.getBrokerImpl().getHandler().handlePublishRegister(interaction, (MALPublishRegisterBody) msg.getBody());

                // because we don't pass this upwards, we have to generate the ack
                sender.returnResponse(address,
                        msg.getHeader(),
                        MALPubSubOperation.PUBLISH_REGISTER_ACK_STAGE,
                        interaction.getOperation(),
                        interaction.getQoSProperties(),
                        (Object[]) null
                );
            } else {
                sender.returnError(address,
                        msg.getHeader(),
                        MALPubSubOperation.PUBLISH_REGISTER_ACK_STAGE,
                        new BadEncodingException("Body of publish register message must be of type MALPublishRegisterBody"));
            }
        } else {
            sender.returnError(address,
                    msg.getHeader(),
                    MALPubSubOperation.PUBLISH_REGISTER_ACK_STAGE,
                    new DestinationUnknownException("Broker unknown at this address"));
        }
    }

    private void handlePublish(final MALMessage msg,
            final Address address) throws MALInteractionException {
        if (msg.getHeader().getIsErrorMessage()) {
            if (msg.getBody() instanceof MALErrorBody) {
                try {
                    MALPublishInteractionListener listener
                            = pubSubMap.getPublishListener(msg.getHeader().getTo());

                    if (listener != null) {
                        listener.publishErrorReceived(msg.getHeader(), new ResolvedErrorBody(msg.getHeader(), (MALErrorBody) msg.getBody()), msg.getQoSProperties());
                    } else {
                        MALContextFactoryImpl.LOGGER.log(Level.WARNING,
                                "Unknown publisher for PUBLISH error: {0}",
                                msg.getHeader().getTo());
                        pubSubMap.listPublishListeners();
                    }
                } catch (UnreadableBodyException ex) {
                    // It is in the log already
                } catch (MALException ex) {
                    MALContextFactoryImpl.LOGGER.log(Level.WARNING,
                            "Exception thrown processing publish error: {0}", ex);
                }
            }
        } else {
            // find relevant broker
            final MALBrokerBindingImpl brokerHandler = brokers.get(msg.getHeader().getTo().getValue());

            if (null != brokerHandler) {
                if (isRefusedPublisher(brokerHandler, msg, address)) {
                    return;
                }
                if (msg.getBody() instanceof MALPublishBody) {
                    try {
                        final MALInteraction interaction = new PubSubIPProviderHandler(sender, address, msg);
                        brokerHandler.getBrokerImpl().getHandler().handlePublish(interaction, (MALPublishBody) msg.getBody());
                    } catch (MALInteractionException ex) {
                        sender.returnError(address,
                                msg.getHeader(),
                                MALPubSubOperation.PUBLISH_STAGE,
                                ex.getStandardError());
                    } catch (MALException ex) {
                        sender.returnError(address,
                                msg.getHeader(),
                                MALPubSubOperation.PUBLISH_STAGE,
                                ex);
                    }
                } else {
                    MALContextFactoryImpl.LOGGER.log(Level.WARNING,
                            "Unexpected body type for PUBLISH: {0}",
                            msg.getHeader().getTo());
                    sender.returnError(address,
                            msg.getHeader(),
                            MALPubSubOperation.PUBLISH_STAGE,
                            new BadEncodingException("Body of publish message must be of type MALPublishBody"));
                }
            } else {
                sender.returnError(address,
                        msg.getHeader(),
                        MALPubSubOperation.PUBLISH_STAGE,
                        new DestinationUnknownException("Broker unknown at this address"));
            }
        }
    }

    /**
     * Refuses a message of a publisher that may not publish on the broker, such
     * as a peer that states the address of the provider of the broker.
     *
     * @return True if the message was refused, and answered where possible.
     */
    private boolean isRefusedPublisher(final MALBrokerBindingImpl broker, final MALMessage msg,
            final Address address) {
        final MALMessageHeader header = msg.getHeader();
        final TransportMessage received = (address == null) ? null : address.getReceived();

        if (broker.mayPublish(header, received)) {
            return false;
        }

        MALContextFactoryImpl.LOGGER.log(Level.WARNING,
                "Refused a message that is not from the provider of the broker {0}. It states the sender: {1}",
                new Object[]{header.getTo(), header.getFrom()});

        // Without a way back to the sender, the answer goes to the address that
        // it states: to the provider, which did not send the message
        final boolean answersTheSender = received != null
                && (received.getConnection() != null || received.getReplyHandle() != null);

        if (answersTheSender || !broker.isFromOwner(header)) {
            sender.returnError(address, header, header.calculateReturnStage(),
                    new AuthorisationFailException("Only the provider of this broker may publish on it"));
        }

        return true;
    }

    private void handleNotify(final MALMessage msg, final MALEndpoint callingEndpoint,
            final TransportMessage received) throws MALInteractionException, MALException {
        final MALMessageHeader hdr = msg.getHeader();

        if (hdr.getIsErrorMessage()) {
            final String consumer = hdr.getTo().getValue();

            if (!pubSubMap.hasSubscribers(consumer)) {
                MALContextFactoryImpl.LOGGER.log(Level.WARNING,
                        "Unknown notify consumer requested: {0}", hdr.getTo());
                return;
            }

            final MALErrorBody err = new ResolvedErrorBody(msg.getHeader(), (MALErrorBody) msg.getBody());
            final List<MALInteractionListener> listeners = pubSubMap.removeSubscribers(consumer,
                    broker -> mayComeFrom(callingEndpoint, received, broker));

            if (listeners.isEmpty()) {
                logNotFromBroker(hdr);
            }

            for (MALInteractionListener listener : listeners) {
                try {
                    listener.notifyErrorReceived(hdr, err, msg.getQoSProperties());
                } catch (UnreadableBodyException ex) {
                    // It is in the log already
                } catch (MALException ex) {
                    MALContextFactoryImpl.LOGGER.log(Level.WARNING,
                            "Exception thrown processing notify error: {0}", ex);
                }
            }
        } else {
            final MALNotifyBody notifyBody = (MALNotifyBody) msg.getBody();
            final InteractionPubSubMap.Subscriber subscriber
                    = pubSubMap.getSubscriber(hdr.getTo(), notifyBody.getSubscriptionId());

            if (subscriber == null) {
                MALContextFactoryImpl.LOGGER.log(Level.WARNING,
                        "Unknown notify consumer requested:\n >> uri: {0}\n >> subscriptionId: {1}",
                        new Object[]{hdr.getTo(), notifyBody.getSubscriptionId()});
                pubSubMap.listPublishListeners();
            } else if (!mayComeFrom(callingEndpoint, received, subscriber.broker())) {
                logNotFromBroker(hdr);
            } else {
                try {
                    // Supply the selectedKeys so the consumer can interpret a
                    // trimmed NOTIFY key value list (see CCSDS 521.0-B-3, 3.6.6.5).
                    subscriber.listener().notifyReceived(hdr, notifyBody,
                            subscriber.selectedKeys(), msg.getQoSProperties());
                } catch (MALException ex) {
                    MALContextFactoryImpl.LOGGER.log(Level.WARNING,
                            "Error generated during handling of NOTIFY message, dropping: {0}", ex);
                }
            }
        }
    }

    /**
     * Returns whether a message can come from the broker of a subscription,
     * whatever address the message states as its sender.
     */
    private static boolean mayComeFrom(final MALEndpoint callingEndpoint, final TransportMessage received,
            final URI broker) {
        return received == null || !(callingEndpoint instanceof Endpoint)
                || ((Endpoint) callingEndpoint).mayComeFrom(received, broker);
    }

    private static void logNotFromBroker(final MALMessageHeader header) {
        MALContextFactoryImpl.LOGGER.log(Level.WARNING,
                "Ignored an update for {0} that did not arrive over the connection to its broker. "
                + "It states the sender: {1}", new Object[]{header.getTo(), header.getFrom()});
    }

    private void handleDeregister(final MALMessage msg,
            final Address address) throws MALInteractionException {
        // find relevant broker
        String uri = msg.getHeader().getTo().getValue();
        final MALBrokerBindingImpl brokerHandler = brokers.get(uri);

        if (null != brokerHandler) {
            try {
                // update register list
                final MALInteraction interaction = new PubSubIPProviderHandler(sender, address, msg);
                final MALDeregisterBody deregisterBody = (MALDeregisterBody) msg.getBody();
                brokerHandler.getBrokerImpl().getHandler().handleDeregister(interaction, deregisterBody);

                // because we don't pass this upwards, we have to generate the ack
                sender.returnResponse(address,
                        msg.getHeader(),
                        MALPubSubOperation.DEREGISTER_ACK_STAGE,
                        interaction.getOperation(),
                        interaction.getQoSProperties(),
                        (Object[]) null);
            } catch (MALException ex) {
                sender.returnError(address,
                        msg.getHeader(),
                        MALPubSubOperation.DEREGISTER_ACK_STAGE, ex);
            }
        } else {
            sender.returnError(address,
                    msg.getHeader(),
                    MALPubSubOperation.DEREGISTER_ACK_STAGE,
                    new DestinationUnknownException("Broker unknown at this address"));
        }
    }

    private void handlePublishDeregister(final MALMessage msg,
            final Address address) throws MALInteractionException, MALException {
        // find relevant broker
        final MALBrokerBindingImpl brokerHandler = brokers.get(msg.getHeader().getTo().getValue());

        if (null != brokerHandler) {
            if (isRefusedPublisher(brokerHandler, msg, address)) {
                return;
            }
            // update register list
            final MALInteraction interaction = new PubSubIPProviderHandler(sender, address, msg);
            brokerHandler.getBrokerImpl().getHandler().handlePublishDeregister(interaction);

            // because we don't pass this upwards, we have to generate the ack
            sender.returnResponse(address,
                    msg.getHeader(),
                    MALPubSubOperation.PUBLISH_DEREGISTER_ACK_STAGE,
                    interaction.getOperation(),
                    interaction.getQoSProperties(),
                    (Object[]) null
            );
        } else {
            sender.returnError(address,
                    msg.getHeader(),
                    MALPubSubOperation.PUBLISH_DEREGISTER_ACK_STAGE,
                    new DestinationUnknownException("Broker unknown at this address"));
        }
    }

    /**
     * Looks up the address to return an error from, for a message that was
     * refused before it was handled, such as by the access control. A message
     * to a broker is looked up as when it is handled: broker endpoints are
     * registered without a service.
     *
     * @param callingEndpoint The endpoint that received the message.
     * @param msg The message.
     * @param received The message as the transport received it, or null.
     * @return The address, or null if none is found.
     */
    private Address lookupReturnAddress(final MALEndpoint callingEndpoint, final MALMessage msg,
            final TransportMessage received) {
        final MALMessageHeader header = msg.getHeader();
        if (header.getInteractionType() != null
                && header.getInteractionType().getValue() == InteractionType.PUBSUB_VALUE
                && header.getInteractionStage() != null) {
            switch (header.getInteractionStage().getValue()) {
                case MALPubSubOperation._REGISTER_STAGE:
                case MALPubSubOperation._PUBLISH_REGISTER_STAGE:
                case MALPubSubOperation._PUBLISH_STAGE:
                case MALPubSubOperation._DEREGISTER_STAGE:
                case MALPubSubOperation._PUBLISH_DEREGISTER_STAGE:
                    return lookupAddress(callingEndpoint, null, received);
                default:
                    break;
            }
        }
        return lookupAddress(callingEndpoint, msg, received);
    }

    private Address lookupAddress(final MALEndpoint callingEndpoint, final MALMessage msg,
            final TransportMessage received) {
        final EndPointPair key = new EndPointPair(callingEndpoint.getURI().getValue(), msg);
        Address addr = providerEndpointMap.get(key);

        if (addr == null) {
            MALContextFactoryImpl.LOGGER.log(Level.WARNING,
                    "lookupAddress failed to find local endpoint for:\n  >> {0}"
                    + "\nAvailable options: \n{1}\n",
                    new Object[]{key, providerEndpointMap.toString()}
            );
        }

        return (addr == null) ? null : addr.answering(received);
    }

    private static class EndPointPair implements Comparable {

        private static final int HASH_VALUE = 71;
        private final String first;
        private final Long second;

        protected EndPointPair(final String localURI, final ServiceInfo service) {
            first = localURI;
            if (service != null) {
                second = (((long) service.getAreaNumber().getValue()) << 32) + ((long) service.getServiceNumber().getValue());
            } else {
                second = null;
            }
        }

        protected EndPointPair(final String localURI, final MALMessage msg) {
            first = localURI;

            if (msg != null) {
                second = (((long) msg.getHeader().getServiceArea().getValue()) << 32) + ((long) msg.getHeader().getService().getValue());
            } else {
                second = null;
            }
        }

        @Override
        public int compareTo(final Object other) {
            final EndPointPair otherPair = (EndPointPair) other;

            final int irv = this.first.compareTo(otherPair.first);

            if (irv == 0) {
                if (null != this.second) {
                    if (otherPair.second == null) {
                        return -1;
                    } else {
                        return this.second.compareTo(otherPair.second);
                    }
                } else {
                    return (otherPair.second == null) ? 0 : -1;
                }
            }

            return irv;
        }

        @Override
        public boolean equals(final Object obj) {
            if (obj == null) {
                return false;
            }
            if (this.getClass() != obj.getClass()) {
                return false;
            }
            final EndPointPair other = (EndPointPair) obj;
            if (this.first == null ? other.first != null : !this.first.equals(other.first)) {
                return false;
            }
            return !(this.second == null ? other.second != null : !this.second.equals(other.second));
        }

        @Override
        public int hashCode() {
            int hash = 5;
            hash = HASH_VALUE * hash + (this.first != null ? this.first.hashCode() : 0);
            hash = HASH_VALUE * hash + (this.second != null ? this.second.hashCode() : 0);
            return hash;
        }

        @Override
        public String toString() {
            return "\nEndPointPair{" + "first=" + first + ", second=" + second + '}';
        }
    }
}
