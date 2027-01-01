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
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.QoSLevel;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALTransmitErrorException;

/**
 * What a protocol supplies to a {@link ChainTransport}: the shape of its URIs,
 * its address, its channels to peers (usually a
 * {@link esa.mo.mal.impl.transport.chain.Chain} over a
 * {@link org.ccsds.moims.mo.mal.transport.chain.LinkDriver}, as in
 * {@link PeerChannels}), its encoding of messages, and the messages its
 * endpoints create. The transport does everything else: endpoints, sending and
 * its errors, the channel kept per peer, dispatch of received messages and the
 * error replies to messages that cannot be delivered.
 *
 * <p>
 * The transport calls {@link #open}, then {@link #address}, then
 * {@link #start} when it is initialised, and {@link #close} when it is closed.
 */
public interface TransportBinding {

    /**
     * @return The delimiter between the protocol and the rest of a URI.
     */
    default String protocolDelimiter() {
        return "://";
    }

    /**
     * @return The delimiter between the address and the routing part of a
     * URI.
     */
    char serviceDelimiter();

    /**
     * @return The delimiter of a routed URI.
     */
    default char routingDelimiter() {
        return '@';
    }

    /**
     * @return True if the naming convention supports routing.
     */
    boolean supportsRouting();

    /**
     * Prepares the binding (for example, opens the socket it listens on), so
     * that its address is known. Received messages are not expected yet.
     *
     * @param context The transport the binding is part of.
     * @throws MALException If the binding cannot be opened.
     */
    void open(TransportContext context) throws MALException;

    /**
     * @return The part of the transport's URIs specific to this instance (for
     * example host and port), once opened.
     * @throws MALException If it cannot be determined.
     */
    String address() throws MALException;

    /**
     * Starts receiving, once the transport knows its URI base.
     *
     * @throws MALException If the binding cannot start receiving.
     */
    default void start() throws MALException {
    }

    /**
     * Called each time an endpoint of the transport starts message delivery,
     * once the endpoint accepts messages. A binding that holds messages until
     * a receiver exists (for example in files) may defer reading them until
     * then.
     *
     * @throws MALException If the binding cannot start reading.
     */
    default void deliveryStarted() throws MALException {
    }

    /**
     * Opens a channel to a peer.
     *
     * @param header The header of the message that needs the channel.
     * @param remoteRootURI The root URI of the peer.
     * @return The open channel.
     * @throws MALException If the peer cannot be reached; the send fails with
     * DESTINATION_UNKNOWN.
     * @throws MALTransmitErrorException To fail the send with a specific error.
     */
    ChainChannel connect(MALMessageHeader header, String remoteRootURI)
            throws MALException, MALTransmitErrorException;

    /**
     * Encodes a message into the bytes the binding sends. Called by the
     * channel's chain, once the message is admitted and has passed the stages
     * above encoding.
     *
     * @param destinationRootURI The root URI of the destination.
     * @param destinationURI The complete destination URI.
     * @param targetURI The root URI of the peer the message is sent to.
     * @param message The message.
     * @return The encoded message.
     * @throws Exception If the message cannot be encoded; a
     * {@link MALTransmitErrorException} names the error the send fails with.
     */
    byte[] encode(String destinationRootURI, String destinationURI, String targetURI,
            TransportMessage message) throws Exception;

    /**
     * Stops receiving and closes the binding's channels.
     *
     * @throws MALException On error.
     */
    void close() throws MALException;

    /**
     * @return The chain settings of the binding's channels, which also
     * select the transport's reliability; null if the binding has none.
     */
    default ChainSettings chainSettings() {
        return null;
    }

    /**
     * @param context The transport the endpoint belongs to.
     * @param localName The endpoint's local name.
     * @param routingName The endpoint's routing name.
     * @param properties The endpoint's properties, the transport's merged with
     * its own.
     * @return The factory of the endpoint's messages.
     */
    default MessageFactory messageFactory(final TransportContext context, final String localName,
            final String routingName, final Map properties) {
        return MessageFactory.STANDARD;
    }

    /**
     * @param message A message to send.
     * @return The URI whose root selects the channel the message is sent over;
     * by default its destination.
     */
    default URI route(final TransportMessage message) {
        return resolve(new URI(message.getHeader().getTo().getValue()));
    }

    /**
     * @param destination The address of a peer.
     * @return The address that the binding connects to for that peer; by
     * default the same one.
     */
    default URI resolve(final URI destination) {
        return destination;
    }

    /**
     * @param localName The local name an endpoint is created with; may be null
     * or empty.
     * @param properties The endpoint's properties.
     * @return The endpoint's routing name: by default the local name, or a
     * random number if none is given.
     */
    default String localName(final String localName, final Map properties) {
        if (localName == null || localName.isEmpty()) {
            return String.valueOf(ThreadLocalRandom.current().nextInt(Integer.MAX_VALUE));
        }
        return localName;
    }

    /**
     * @param addressing The transport's addressing.
     * @param uriValue A URI of this transport.
     * @return The routing part of the URI.
     */
    default String routingPart(final TransportAddressing addressing, final String uriValue) {
        return addressing.getRoutingPart(uriValue);
    }

    /**
     * @param deliveryTimeoutMillis The transport's delivery timeout.
     * @return How long a send waits for its frame to be written; zero or
     * negative waits indefinitely. By default the delivery timeout.
     */
    default long resultTimeoutMillis(final long deliveryTimeoutMillis) {
        return deliveryTimeoutMillis;
    }

    /**
     * @param type An interaction type.
     * @return True if the binding supports it; by default all but PUBSUB.
     */
    default boolean isSupportedInteractionType(final InteractionType type) {
        return InteractionType.PUBSUB.getValue() != type.getValue();
    }

    /**
     * @param qos A QoS level.
     * @return True if the binding supports it; by default all.
     */
    default boolean isSupportedQoSLevel(final QoSLevel qos) {
        return true;
    }
}
