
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
package esa.mo.mal.impl.broker;

import esa.mo.mal.impl.MALContextImpl;
import esa.mo.mal.impl.ServiceComponentImpl;
import esa.mo.mal.impl.transport.ChainChannel;
import esa.mo.mal.impl.transport.ChainTransport;
import esa.mo.mal.impl.transport.TransportMessage;
import java.util.Map;
import java.util.logging.Level;
import org.ccsds.moims.mo.mal.*;
import org.ccsds.moims.mo.mal.broker.MALBrokerBinding;
import org.ccsds.moims.mo.mal.structures.*;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALTransmitErrorListener;

/**
 * Implementation of MALBrokerBinding for MAL level brokers.
 */
public class MALBrokerBindingImpl extends ServiceComponentImpl implements MALBrokerBinding {

    private final MALBrokerImpl brokerImpl;
    private MALTransmitErrorListener listener;
    /**
     * The provider that owns the broker, or null if the broker is shared.
     */
    private volatile URI owner;

    /**
     * Constructor.
     *
     * @param parent MAL Broker implementation.
     * @param impl MAL Context Implementation.
     * @param localName Local name.
     * @param protocol Used protocol.
     * @param authenticationId The authentication ID.
     * @param expectedQos The expected QoS level.
     * @param priorityLevelNumber The priority level.
     * @param supplements MAL Supplements.
     * @param qosProperties QoS Properties.
     * @throws MALException If the MAL endpoint is closed.
     */
    MALBrokerBindingImpl(final MALBrokerImpl parent,
            final MALContextImpl impl,
            final String localName,
            final String protocol,
            final Blob authenticationId,
            final QoSLevel[] expectedQos,
            final UInteger priorityLevelNumber,
            final NamedValueList supplements,
            final Map qosProperties) throws MALException {
        super(
                impl,
                localName,
                protocol,
                null,
                authenticationId,
                expectedQos,
                priorityLevelNumber,
                supplements,
                qosProperties,
                null);

        this.brokerImpl = parent;
        this.endpoint.startMessageDelivery();

        MALBrokerImpl.LOGGER.log(Level.FINE,
                "Creating internal MAL Broker for localName: {0} on protocol: {1} with URI: {2}",
                new Object[]{localName, protocol, this.localUri});
    }

    /**
     * Constructor.
     *
     * @param parent Broker implementation.
     * @param impl Context implementation.
     * @param endPoint MAL Endpoint.
     * @param authenticationId Authentication ID.
     * @param expectedQos Expected QoS level.
     * @param priorityLevelNumber Priority level.
     * @param supplements MAL Supplements.
     * @param qosProperties QoS priorities.
     * @throws MALException on error.
     */
    MALBrokerBindingImpl(final MALBrokerImpl parent,
            final MALContextImpl impl,
            final MALEndpoint endPoint,
            final Blob authenticationId,
            final QoSLevel[] expectedQos,
            final UInteger priorityLevelNumber,
            final NamedValueList supplements,
            final Map qosProperties) throws MALException {
        super(
                impl,
                endPoint,
                null,
                authenticationId,
                expectedQos,
                priorityLevelNumber,
                supplements,
                qosProperties,
                null);

        this.brokerImpl = parent;

        MALBrokerImpl.LOGGER.log(Level.INFO,
                "Creating internal MAL Broker for localName: {0} with URI: {1}",
                new Object[]{localName, this.localUri});
    }

    /**
     * Adds the binding implementation to this broker.
     */
    void init() {
        this.brokerImpl.addBinding(this);
    }

    /**
     * Makes this the broker of one provider: no other may publish on it.
     *
     * @param provider The URI of the provider.
     */
    public void setOwner(final URI provider) {
        this.owner = provider;
    }

    /**
     * Returns whether a message states the provider that owns this broker as
     * its sender.
     *
     * @param header The header of the message.
     * @return True if the broker is not shared, and the message states the
     * address of its provider.
     */
    public boolean isFromOwner(final MALMessageHeader header) {
        final URI provider = owner;
        return provider != null && provider.getValue().equals(header.getFrom().getValue());
    }

    /**
     * Returns whether the sender of a message may publish on this broker. A
     * shared broker is open to all publishers. The broker of a provider is only
     * open to that provider, whose messages do not arrive over a link.
     *
     * @param header The header of the message.
     * @param received The message as the transport received it, or null if it
     * is not known.
     * @return True if the sender may publish.
     */
    public boolean mayPublish(final MALMessageHeader header, final TransportMessage received) {
        if (owner == null) {
            return true;
        }
        final boolean checkDelivery = transport instanceof ChainTransport
                && ((ChainTransport) transport).isInProcessSupported();
        return isFromOwner(header) && (!checkDelivery || (received != null && received.isInProcess()));
    }

    @Override
    public MALMessage sendNotify(final UShort area,
            final UShort service,
            final UShort operation,
            final UOctet version,
            final URI subscriber,
            final Long transactionId,
            final IdentifierList domainId,
            final Map notifyQosProps,
            final Identifier subscriptionId,
            final NamedValueList supplements,
            final UpdateHeader updateHeader,
            final Object... updateObjects)
            throws IllegalArgumentException, MALInteractionException, MALException {
        return sendNotify(null, area, service, operation, version, subscriber, transactionId,
                notifyQosProps, subscriptionId, supplements, updateHeader, updateObjects);
    }

    /**
     * Sends a NOTIFY over the connection of the subscriber.
     *
     * @param connection The connection that the subscription arrived on, or
     * null to send by the address of the subscriber.
     */
    MALMessage sendNotify(final ChainChannel connection,
            final UShort area,
            final UShort service,
            final UShort operation,
            final UOctet version,
            final URI subscriber,
            final Long transactionId,
            final Map notifyQosProps,
            final Identifier subscriptionId,
            final NamedValueList supplements,
            final UpdateHeader updateHeader,
            final Object... updateObjects) throws MALInteractionException, MALException {
        final Object[] body = new Object[2 + updateObjects.length];
        body[0] = subscriptionId;
        body[1] = updateHeader;
        int i = 2;
        for (Object object : updateObjects) {
            body[i] = object;
            i++;
        }

        final MALMessage msg = endpoint.createMessage(authenticationId,
                subscriber,
                Time.now(),
                InteractionType.PUBSUB,
                MALPubSubOperation.NOTIFY_STAGE,
                transactionId,
                area,
                service,
                operation,
                version,
                Boolean.FALSE,
                supplements,
                notifyQosProps,
                body);

        super.sendHandler.getSecurityManager().check(msg);
        if (msg instanceof TransportMessage) {
            ((TransportMessage) msg).setConnection(connection);
        }
        endpoint.sendMessage(msg);
        return msg;
    }

    @Override
    public MALMessage sendNotifyError(final UShort area,
            final UShort service,
            final UShort operation,
            final UOctet version,
            final URI subscriber,
            final Long transactionId,
            final IdentifierList domainId,
            final Identifier networkZone,
            final SessionType sessionType,
            final Identifier sessionName,
            final QoSLevel notifyQos,
            final Map notifyQosProps,
            final UInteger notifyPriority,
            final MOErrorException error,
            final NamedValueList supplements)
            throws IllegalArgumentException, MALInteractionException, MALException {
        final MALMessage msg = endpoint.createMessage(authenticationId,
                subscriber,
                Time.now(),
                InteractionType.PUBSUB,
                MALPubSubOperation.NOTIFY_STAGE,
                transactionId,
                area,
                service,
                operation,
                version,
                Boolean.TRUE,
                supplements,
                notifyQosProps,
                error.getErrorNumber(), error.getExtraInformation());

        sendHandler.getSecurityManager().check(msg);
        endpoint.sendMessage(msg);
        return msg;
    }

    @Override
    public MALMessage sendPublishError(final UShort area,
            final UShort service,
            final UShort operation,
            final UOctet version,
            final URI publisher,
            final Long transactionId,
            final IdentifierList domainId,
            final Identifier networkZone,
            final SessionType sessionType,
            final Identifier sessionName,
            final QoSLevel qos,
            final Map qosProps,
            final UInteger priority,
            final MOErrorException error,
            final NamedValueList supplements)
            throws IllegalArgumentException, MALInteractionException, MALException {
        final MALMessage msg = endpoint.createMessage(authenticationId,
                publisher,
                Time.now(),
                InteractionType.PUBSUB,
                MALPubSubOperation.PUBLISH_STAGE,
                transactionId,
                area,
                service,
                operation,
                version,
                Boolean.TRUE,
                supplements,
                qosProps,
                error.getErrorNumber(),
                error.getExtraInformation());

        sendHandler.getSecurityManager().check(msg);
        endpoint.sendMessage(msg);
        return msg;
    }

    @Override
    public void setTransmitErrorListener(final MALTransmitErrorListener plistener) throws MALException {
        listener = plistener;
    }

    @Override
    public MALTransmitErrorListener getTransmitErrorListener() throws MALException {
        return listener;
    }

    /**
     * Returns the reference to the top level broker object.
     *
     * @return The parent broker.
     */
    public MALBrokerImpl getBrokerImpl() {
        return brokerImpl;
    }
}
