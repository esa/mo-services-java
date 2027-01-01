/* ----------------------------------------------------------------------------
 * Copyright (C) 2013      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO Generic Transport Framework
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

import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import org.ccsds.moims.mo.mal.InternalException;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MOErrorException;
import org.ccsds.moims.mo.mal.structures.*;
import org.ccsds.moims.mo.mal.transport.*;

/**
 * A generic implementation of the end point interface.
 */
public final class Endpoint implements MALEndpoint {

    private final ChainTransport transport;
    private final MessageFactory messages;
    private final String localName;
    private final String routingName;
    private final String localURI;
    private final NamedValueList endpointSupplements;
    private boolean active = false;
    private MALMessageListener messageListener = null;

    /**
     * Constructor.
     *
     * @param transport Parent transport.
     * @param localName Endpoint local MAL name.
     * @param routingName Endpoint local routing name.
     * @param uri The URI string for this end point.
     * @param supplements Endpoint supplements.
     * @param messages Creates the messages the endpoint sends.
     */
    Endpoint(final ChainTransport transport, final String localName,
            final String routingName, final String uri, final NamedValueList supplements,
            final MessageFactory messages) {
        this.transport = transport;
        this.messages = messages;
        this.localName = localName;
        this.routingName = routingName;
        this.localURI = uri;
        this.endpointSupplements = (supplements != null) ? supplements : new NamedValueList();
    }

    @Override
    public void startMessageDelivery() throws MALException {
        ChainTransport.LOGGER.log(Level.FINE,
                "Endpoint ({0}) Activating message delivery", localName);
        active = true;
        transport.getBinding().deliveryStarted();
    }

    @Override
    public void stopMessageDelivery() throws MALException {
        ChainTransport.LOGGER.log(Level.FINE,
                "Endpoint ({0}) Deactivating message delivery", localName);
        active = false;
    }

    @Override
    public String getLocalName() {
        return localName;
    }

    /**
     * Returns the routing name used by this endpoint.
     *
     * @return the routing name.
     */
    public String getRoutingName() {
        return routingName;
    }

    @Override
    public URI getURI() {
        return new URI(localURI);
    }

    @Override
    public MALMessage createMessage(final Blob authenticationId,
            final URI uriTo,
            final Time timestamp,
            final InteractionType interactionType,
            final UOctet interactionStage,
            final Long transactionId,
            final UShort serviceArea,
            final UShort service,
            final UShort operation,
            final UOctet serviceVersion,
            final Boolean isErrorMessage,
            final NamedValueList supplements,
            final Map qosProperties,
            final Object... body) throws IllegalArgumentException, MALException {
        MALMessageHeader header = createMessageHeader(getURI(),
                authenticationId,
                uriTo,
                timestamp,
                interactionType,
                interactionStage,
                transactionId,
                serviceArea,
                service,
                operation,
                serviceVersion,
                isErrorMessage,
                supplements,
                qosProperties);
        return messages.message(messages.header(header, qosProperties),
                transport.getStreamFactory(), qosProperties, body);
    }

    /**
     * Returns whether a received message can come from a peer that this endpoint
     * sent a message to before.
     *
     * @param message The received message.
     * @param peer The URI that the earlier message was sent to.
     * @return False if the message comes from another peer, or over a
     * connection that its sender opened. True if it comes from that peer, or if
     * the protocol does not tell the connection of a message.
     */
    public boolean mayComeFrom(final TransportMessage message, final URI peer) {
        return transport.mayComeFrom(message, peer);
    }

    @Override
    public void sendMessage(final MALMessage msg) throws MALTransmitErrorException {
        this.internalSendMessage((TransportMessage) msg);
    }

    @Override
    public void sendMessages(final MALMessage[] msgList) throws MALTransmitMultipleErrorException {
        final List<MALTransmitErrorException> exceptions = new LinkedList<>();

        for (final MALMessage msg : msgList) {
            try {
                this.internalSendMessage((TransportMessage) msg);
            } catch (MALTransmitErrorException ex) {
                exceptions.add(ex);
            } catch (RuntimeException ex) {
                exceptions.add(new MALTransmitErrorException(null,
                        new InternalException(ex.getMessage()),
                        null));
            }
        }

        if (!exceptions.isEmpty()) {
            throw new MALTransmitMultipleErrorException(exceptions.toArray(new MALTransmitErrorException[exceptions.size()]));
        }
    }

    @Override
    public void setMessageListener(final MALMessageListener list) throws MALException {
        this.messageListener = list;
    }

    /**
     * Callback method when the transport has lost the connection to a remote
     * peer, passed on to the listener so that it can release the state it holds
     * for that peer.
     *
     * @param remoteUriPrefix The prefix shared by the URIs of the lost peer.
     */
    public void connectionLost(final String remoteUriPrefix) {
        MALMessageListener listener = this.messageListener;

        if (listener != null) {
            listener.onConnectionLost(this, remoteUriPrefix);
        }
    }

    /**
     * Callback method when a message is received for this endpoint.
     *
     * @param msg The received message.
     * @throws MALException on an error.
     */
    public void receiveMessage(final MALMessage msg) throws MALException {
        if (active && (messageListener != null)) {
            messageListener.onMessage(this, msg);
        } else {
            ChainTransport.LOGGER.log(Level.WARNING,
                    "GENEndpoint ({0}) Discarding message active({1}) listener({2}) {3}",
                    new Object[]{localName, active, messageListener, msg.toString()});
        }
    }

    /**
     * Reports to the listener that a message sent from this endpoint was not
     * delivered, after its send returned.
     *
     * @param header The header of the message.
     * @param error The error.
     */
    void transmitError(final MALMessageHeader header, final MOErrorException error) {
        final MALMessageListener listener = this.messageListener;
        if (listener != null) {
            listener.onTransmitError(this, header, error, null);
        }
    }

    /**
     * @return The supplements added to every message of this endpoint.
     */
    public NamedValueList getEndpointSupplements() {
        return endpointSupplements;
    }

    /**
     * Returns the supplements for one outgoing message: a new list holding the
     * endpoint's supplements, with the message's own supplements added, or
     * replacing an endpoint entry of the same name.
     *
     * <p>
     * Each message gets its own list. Building every header on the endpoint's
     * single list (as before) dropped the supplements passed for the message,
     * and made a supplement written for one message (such as its priority) a
     * change to every message of the endpoint.
     *
     * @param messageSupplements The supplements given for the message; may be
     * null.
     * @return A new list for the message's header. Never null.
     */
    private NamedValueList messageSupplements(final NamedValueList messageSupplements) {
        final NamedValueList merged = new NamedValueList();
        merged.addAll(endpointSupplements);
        if (messageSupplements != null) {
            for (final NamedValue entry : messageSupplements) {
                final int existing = indexOfName(merged, (entry != null) ? entry.getName() : null);
                if (existing >= 0) {
                    merged.set(existing, entry);
                } else {
                    merged.add(entry);
                }
            }
        }
        return merged;
    }

    private static int indexOfName(final NamedValueList list, final Identifier name) {
        if (name == null) {
            return -1;
        }
        for (int i = 0; i < list.size(); i++) {
            final NamedValue entry = list.get(i);
            if (entry != null && name.equals(entry.getName())) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Callback method when multiple messages are received for this endpoint.
     *
     * @param msgs The received messages.
     * @throws MALException on an error.
     */
    public void receiveMessages(final TransportMessage[] msgs) throws MALException {
        if (active && (messageListener != null)) {
            messageListener.onMessages(this, msgs);
        } else {
            ChainTransport.LOGGER.log(Level.WARNING,
                    "GENEndpoint ({0}) Discarding messages active({1}) listener({2})",
                    new Object[]{localName, active, messageListener});
        }
    }

    @Override
    public void close() throws MALException {
        // does nothing
    }

    /**
     * Used to send a message from this end point.
     *
     * @param msg the message to send.
     * @throws MALTransmitErrorException On a transmit error.
     */
    private void internalSendMessage(final TransportMessage msg) throws MALTransmitErrorException {
        transport.sendMessage(msg);
    }

    /**
     * Internal method for creating the correct message header type. Expected to
     * be overridden in derived classes.
     *
     * @param uriFrom URI of the message source
     * @param authenticationId Authentication identifier of the message
     * @param uriTo URI of the message destination
     * @param timestamp Timestamp of the message
     * @param interactionType Interaction type of the operation
     * @param interactionStage Interaction stage of the interaction
     * @param transactionId Transaction identifier of the interaction, may be
     * null.
     * @param serviceArea Area number of the service
     * @param service Service number
     * @param operation Operation number
     * @param serviceVersion Service version number
     * @param isErrorMessage Flag indicating if the message conveys an error
     * @param supplements The header supplements
     * @param qosProperties QoS properties of the message, may be null.
     * @return the new message header.
     */
    public MALMessageHeader createMessageHeader(final URI uriFrom,
            final Blob authenticationId,
            final URI uriTo,
            final Time timestamp,
            final InteractionType interactionType,
            final UOctet interactionStage,
            final Long transactionId,
            final UShort serviceArea,
            final UShort service,
            final UShort operation,
            final UOctet serviceVersion,
            final Boolean isErrorMessage,
            final NamedValueList supplements,
            final Map qosProperties) {
        return new MALMessageHeader(
                new Identifier(uriFrom.getValue()),
                authenticationId,
                new Identifier(uriTo.getValue()),
                timestamp,
                interactionType,
                interactionStage,
                transactionId,
                serviceArea,
                service,
                operation,
                serviceVersion,
                isErrorMessage,
                messageSupplements(supplements));
    }
}
