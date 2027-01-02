/* ----------------------------------------------------------------------------
 * Copyright (C) 2027      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : ESA MO Transport Bridge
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
package esa.mo.mal.transport.bridge;

import esa.mo.mal.impl.transport.ErrorReplyBuilder;
import esa.mo.mal.impl.transport.TransportContext;
import esa.mo.mal.impl.transport.TransportMessage;
import esa.mo.mal.impl.transport.body.LazyMessageBody;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.DestinationUnknownException;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALHelper;
import org.ccsds.moims.mo.mal.MOErrorException;
import org.ccsds.moims.mo.mal.NotFoundException;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.NamedValue;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UInteger;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.structures.Union;
import org.ccsds.moims.mo.mal.transport.MALEncodedBody;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageBody;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALMessageListener;
import org.ccsds.moims.mo.mal.transport.MALTransmitErrorException;
import org.ccsds.moims.mo.mal.transport.MALTransport;

/**
 * Forwards MAL messages between two transports, in both directions. It has one
 * endpoint on each transport.
 *
 * <p>
 * A message for a peer on the other transport is sent to the address
 * {@code <URI of the bridge>@<URI of the peer>}, see {@link #wrap}. The bridge
 * removes its own URI from the destination, and puts the URI of its other
 * endpoint in front of the source, so that the answers come back through it. An
 * address can hold several bridges in a row: each one removes its own URI.
 *
 * <p>
 * The bridge does not know the services. It copies the encoded body if both
 * transports use the same encoding. If not, it decodes the body and encodes it
 * again: then the area of the service must be registered in its process. This
 * is also the case for the split binary encoding.
 *
 * <p>
 * If a message cannot be forwarded, and its interaction allows an error as the
 * answer, the sender receives one.
 */
public final class TransportBridge {

    /**
     * The name of the endpoint of the bridge on each transport.
     */
    public static final String ENDPOINT_NAME = "BRIDGE";

    private static final Logger LOGGER = Logger.getLogger(TransportBridge.class.getName());
    private static final char ROUTING_DELIMITER = '@';
    /**
     * The supplements that order and acknowledge the messages of one
     * connection. They have no meaning on the next one.
     */
    private static final Set<String> CONNECTION_SUPPLEMENTS
            = Set.of("orderSeq", "flowId", "ackSeq", "ackMask");

    private final MALTransport transportA;
    private final MALTransport transportB;
    private final MALEndpoint endpointA;
    private final MALEndpoint endpointB;

    /**
     * Creates the endpoints of the bridge. It forwards messages after
     * {@link #start}.
     *
     * @param transportA One transport.
     * @param transportB The other transport.
     * @throws MALException If an endpoint cannot be created, or if the
     * addresses of a transport cannot hold the address of another peer (only
     * those of the TCP/IP and RMI transports can).
     */
    public TransportBridge(final MALTransport transportA, final MALTransport transportB)
            throws MALException {
        if (transportA == transportB) {
            throw new MALException("A bridge needs two transports");
        }
        this.transportA = transportA;
        this.transportB = transportB;
        this.endpointA = createEndpoint(transportA);
        try {
            this.endpointB = createEndpoint(transportB);
        } catch (MALException ex) {
            transportA.deleteEndpoint(ENDPOINT_NAME);
            throw ex;
        }
    }

    private static MALEndpoint createEndpoint(final MALTransport transport) throws MALException {
        final MALEndpoint endpoint = transport.createEndpoint(ENDPOINT_NAME, null, new NamedValueList());
        final URI uri = endpoint.getURI();
        if (transport.getEndpoint(wrap(uri, uri)) != endpoint) {
            transport.deleteEndpoint(ENDPOINT_NAME);
            throw new MALException("This transport cannot be bridged, because its addresses "
                    + "cannot hold the address of another peer: " + uri);
        }
        return endpoint;
    }

    /**
     * Returns the address that leads to a peer through a bridge.
     *
     * @param bridge The URI of the bridge on the transport of the sender.
     * @param peer The URI of the peer on the other transport, which can lead
     * through another bridge.
     * @return The URI to send the messages to.
     */
    public static URI wrap(final URI bridge, final URI peer) {
        return new URI(bridge.getValue() + ROUTING_DELIMITER + peer.getValue());
    }

    /**
     * Returns the URI of the bridge on the first transport.
     *
     * @return The URI.
     */
    public URI getURIA() {
        return endpointA.getURI();
    }

    /**
     * Returns the URI of the bridge on the second transport.
     *
     * @return The URI.
     */
    public URI getURIB() {
        return endpointB.getURI();
    }

    /**
     * Starts forwarding messages.
     *
     * @throws MALException If the delivery of messages cannot be started.
     */
    public void start() throws MALException {
        endpointA.setMessageListener(new Forwarder(endpointA, transportB, endpointB));
        endpointB.setMessageListener(new Forwarder(endpointB, transportA, endpointA));
        endpointA.startMessageDelivery();
        endpointB.startMessageDelivery();
        LOGGER.log(Level.INFO, "Forwarding messages between {0} and {1}",
                new Object[]{endpointA.getURI(), endpointB.getURI()});
    }

    /**
     * Stops forwarding messages, and removes the endpoints of the bridge. The
     * transports stay open.
     *
     * @throws MALException If an endpoint cannot be removed.
     */
    public void close() throws MALException {
        endpointA.stopMessageDelivery();
        endpointB.stopMessageDelivery();
        transportA.deleteEndpoint(ENDPOINT_NAME);
        transportB.deleteEndpoint(ENDPOINT_NAME);
    }

    /**
     * Forwards the messages that one endpoint of the bridge receives to the
     * other transport.
     */
    private static final class Forwarder implements MALMessageListener {

        private final MALEndpoint source;
        private final MALTransport destinationTransport;
        private final MALEndpoint destination;

        Forwarder(final MALEndpoint source, final MALTransport destinationTransport,
                final MALEndpoint destination) {
            this.source = source;
            this.destinationTransport = destinationTransport;
            this.destination = destination;
        }

        @Override
        public void onMessage(final MALEndpoint callingEndpoint, final MALMessage message) {
            final MALMessageHeader header = message.getHeader();
            try {
                destination.sendMessage(copy(message));
                LOGGER.log(Level.FINE, "Forwarded a message from {0} to {1}",
                        new Object[]{header.getFrom(), header.getTo()});
            } catch (MALTransmitErrorException ex) {
                notForwarded(message, ex.getStandardError().getErrorNumber(), ex);
            } catch (MALException ex) {
                notForwarded(message, MALHelper.DELIVERY_FAILED_ERROR_NUMBER, ex);
            }
        }

        @Override
        public void onMessages(final MALEndpoint callingEndpoint, final MALMessage[] messages) {
            for (final MALMessage message : messages) {
                onMessage(callingEndpoint, message);
            }
        }

        @Override
        public void onInternalError(final MALEndpoint callingEndpoint, final Throwable cause) {
            LOGGER.log(Level.WARNING, "Internal error on the endpoint " + source.getURI(), cause);
        }

        /**
         * A message that the other forwarder sent from this endpoint was not
         * delivered: its sender is on the other transport.
         */
        @Override
        public void onTransmitError(final MALEndpoint callingEndpoint, final MALMessageHeader header,
                final MOErrorException error, final Map qosMap) {
            LOGGER.log(Level.WARNING, "The message to {0} was not delivered: {1}",
                    new Object[]{header.getTo(), error});
            final String ownPart = source.getURI().getValue() + ROUTING_DELIMITER;
            final String from = header.getFrom().getValue();
            if (from.startsWith(ownPart)) {
                returnError(destination, header, new URI(from.substring(ownPart.length())),
                        wrap(destination.getURI(), new URI(header.getTo().getValue())),
                        error.getErrorNumber(), error.toString(), null);
            }
        }

        private MALMessage copy(final MALMessage message)
                throws MALException, MALTransmitErrorException {
            final MALMessageHeader header = message.getHeader();
            final MALMessage copy = destination.createMessage(authenticationId(header),
                    nextAddress(header), header.getTimestamp(), header.getInteractionType(),
                    header.getInteractionStage(), header.getTransactionId(),
                    header.getServiceArea(), header.getService(), header.getOperation(),
                    header.getAreaVersion(), header.getIsErrorMessage(),
                    endToEnd(header.getSupplements()), null, body(message));
            setFrom(copy, wrap(destination.getURI(), new URI(header.getFrom().getValue())));
            return copy;
        }

        /**
         * Returns the authentication identifier of a message. The TCP/IP
         * transport leaves an empty one out of the header, and the received
         * header has one without a value then, which cannot be encoded.
         */
        private static Blob authenticationId(final MALMessageHeader header) {
            final Blob received = header.getAuthenticationId();
            return (received == null || received.getLength() == 0) ? new Blob(new byte[0]) : received;
        }

        /**
         * Returns the destination of a message without the part of this bridge.
         */
        private URI nextAddress(final MALMessageHeader header) throws MALTransmitErrorException {
            final String to = header.getTo().getValue();
            final int delimiter = to.indexOf(ROUTING_DELIMITER);
            final String next = to.substring(delimiter + 1);
            final String own = destination.getURI().getValue();
            final String scheme = own.substring(0, own.indexOf(':') + 1);
            if (delimiter < 0 || !next.startsWith(scheme)) {
                throw new MALTransmitErrorException(header, new DestinationUnknownException(
                        "The bridge leads to addresses that start with " + scheme
                        + " and cannot forward a message to: " + to), null);
            }
            return new URI(next);
        }

        /**
         * Returns the parts of the body to send: the encoded body if the other
         * transport uses the same encoding, or else the decoded parts.
         */
        private Object[] body(final MALMessage message) throws MALException {
            final MALMessageBody body = message.getBody();
            if (body instanceof LazyMessageBody && destinationTransport instanceof TransportContext) {
                final MALEncodedBody encoded = ((LazyMessageBody) body).takeEncodedBody(
                        ((TransportContext) destinationTransport).getStreamFactory());
                if (encoded != null) {
                    return new Object[]{encoded};
                }
            }

            final MALMessageHeader header = message.getHeader();
            if (!header.getIsErrorMessage()) {
                // Without the operation, the body would be read as an empty one
                try {
                    header.getMALOperation();
                } catch (NotFoundException ex) {
                    throw new MALException("The bridge must know the service to forward this message, "
                            + "because it cannot copy the encoded body (area "
                            + header.getServiceArea() + ", service " + header.getService()
                            + ", operation " + header.getOperation() + ")", ex);
                }
            }
            final Object[] parts = new Object[body.getElementCount()];
            for (int i = 0; i < parts.length; i++) {
                parts[i] = body.getBodyElement(i, null);
            }
            return parts;
        }

        private static NamedValueList endToEnd(final NamedValueList supplements) {
            final NamedValueList kept = new NamedValueList();
            if (supplements != null) {
                for (final NamedValue entry : supplements) {
                    if (entry == null || entry.getName() == null
                            || !CONNECTION_SUPPLEMENTS.contains(entry.getName().getValue())) {
                        kept.add(entry);
                    }
                }
            }
            return kept;
        }

        private void notForwarded(final MALMessage message, final UInteger errorNumber,
                final Exception cause) {
            final MALMessageHeader header = message.getHeader();
            LOGGER.log(Level.WARNING, "Could not forward the message from " + header.getFrom()
                    + " to " + header.getTo(), cause);
            returnError(source, header, new URI(header.getFrom().getValue()),
                    new URI(header.getTo().getValue()), errorNumber,
                    "The bridge could not forward the message: " + cause.getMessage(), message);
        }

        /**
         * Returns an error to the sender of a message, if its interaction
         * allows one.
         *
         * @param sender The endpoint to send the error from.
         * @param header The header of the message.
         * @param to The URI of the sender of the message.
         * @param from The URI that the sender sent the message to.
         * @param answered The message, or null if only its header is known.
         */
        private static void returnError(final MALEndpoint sender, final MALMessageHeader header,
                final URI to, final URI from, final UInteger errorNumber, final String text,
                final MALMessage answered) {
            if (header.getInteractionStage() == null || header.getIsErrorMessage()
                    || !ErrorReplyBuilder.isErrorExpected(header.getInteractionType(),
                            header.getInteractionStage().getValue())) {
                return;
            }
            try {
                final MALMessage error = sender.createMessage(authenticationId(header), to,
                        Time.now(), header.getInteractionType(), header.calculateReturnStage(),
                        header.getTransactionId(), header.getServiceArea(), header.getService(),
                        header.getOperation(), header.getAreaVersion(), true,
                        endToEnd(header.getSupplements()), null, errorNumber, new Union(text));
                setFrom(error, from);
                if (error instanceof TransportMessage && answered instanceof TransportMessage) {
                    ((TransportMessage) error).setAnswerTo((TransportMessage) answered);
                }
                sender.sendMessage(error);
            } catch (MALTransmitErrorException ex) {
                LOGGER.log(Level.WARNING, "Could not return an error to " + to, ex);
            } catch (MALException ex) {
                LOGGER.log(Level.WARNING, "Could not return an error to " + to, ex);
            }
        }

        /**
         * Sets the source of a message, which an endpoint sets to its own URI.
         */
        @SuppressWarnings("deprecation")
        private static void setFrom(final MALMessage message, final URI from) {
            message.getHeader().setFrom(new Identifier(from.getValue()));
        }
    }
}
