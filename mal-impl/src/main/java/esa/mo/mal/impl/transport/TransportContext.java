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

import java.util.Map;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.structures.UInteger;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALTransmitErrorException;

/**
 * What a {@link TransportBinding} and its parts (channels, endpoints, message
 * factories) are given by the transport they belong to: its configuration and
 * encodings, the entry point for received messages, and the reports of lost
 * connections.
 */
public interface TransportContext {

    /**
     * @return The properties the transport was created with; may be null.
     */
    Map getProperties();

    /**
     * @return The shape of the transport's URIs, and its own URI base once
     * initialised.
     */
    TransportAddressing getAddressing();

    /**
     * @param uriValue A URI of this transport.
     * @return The routing part of the URI: the part that names an endpoint.
     */
    String getRoutingPart(String uriValue);

    /**
     * @return The stream factory of the transport's own encoding.
     */
    MALElementStreamFactory getStreamFactory();

    /**
     * @return The encoding of outgoing message bodies, or null if the stream
     * factory has no identifier.
     */
    BodyEncoding getBodyEncoding();

    /**
     * @param encoding An encoding.
     * @return The stream factory for a body in that encoding.
     * @throws MALException If the factory cannot be created.
     */
    MALElementStreamFactory getStreamFactory(BodyEncoding encoding) throws MALException;

    /**
     * Returns the stream factory for decoding a received body, selected by the
     * encoding identifier of its header.
     *
     * @param header The header of the received message.
     * @param encodingId The encoding identifier carried by the header.
     * @return The stream factory for the body.
     * @throws MALException If the identifier names no known encoding, after a
     * BAD_ENCODING error has been returned to the sender.
     */
    default MALElementStreamFactory getStreamFactory(MALMessageHeader header, int encodingId)
            throws MALException {
        return getStreamFactory(header, null, encodingId);
    }

    /**
     * Returns the stream factory for decoding a received body, selected by the
     * encoding identifier of its header.
     *
     * @param header The header of the received message.
     * @param replyHandle What the binding needs to answer the message (see
     * {@link TransportMessage#getReplyHandle()}); may be null.
     * @param encodingId The encoding identifier carried by the header.
     * @return The stream factory for the body.
     * @throws MALException If the identifier names no known encoding, after a
     * BAD_ENCODING error has been returned to the sender.
     */
    MALElementStreamFactory getStreamFactory(MALMessageHeader header, Object replyHandle,
            int encodingId) throws MALException;

    /**
     * The entry point for received messages. If the message arrived on a
     * duplex channel that does not yet know its peer, the channel is registered
     * for replies to the message's sender; the message is then queued for
     * dispatch.
     *
     * @param source The duplex channel the message arrived on, or null if
     * replies do not travel back over the channel it arrived on.
     * @param message The received message; null is ignored.
     */
    void receive(ChainChannel source, TransportMessage message);

    /**
     * Sends a message through the transport.
     *
     * @param message The message.
     * @throws MALTransmitErrorException If the message cannot be sent.
     */
    void sendMessage(TransportMessage message) throws MALTransmitErrorException;

    /**
     * Answers a received message with an error, where its interaction expects
     * one (for example when its body cannot be decoded).
     *
     * @param header The header of the received message.
     * @param errorNumber The error number.
     * @param text The error's description.
     * @throws MALException If the error message cannot be created.
     */
    default void returnError(MALMessageHeader header, UInteger errorNumber, String text)
            throws MALException {
        returnError(header, null, errorNumber, text);
    }

    /**
     * Answers a received message with an error, where its interaction expects
     * one.
     *
     * @param header The header of the received message.
     * @param replyHandle What the binding needs to answer the message (see
     * {@link TransportMessage#getReplyHandle()}); may be null.
     * @param errorNumber The error number.
     * @param text The error's description.
     * @throws MALException If the error message cannot be created.
     */
    void returnError(MALMessageHeader header, Object replyHandle, UInteger errorNumber,
            String text) throws MALException;

    /**
     * Tells the sender of a message that no answer will come, when this turns
     * out after the message was sent. With reliability on, the message is sent
     * again instead, and its sender is told when all attempts have failed.
     *
     * @param header The header of the message sent.
     * @param errorNumber The error number.
     * @param text The error's description.
     */
    void transmitError(MALMessageHeader header, UInteger errorNumber, String text);

    /**
     * Reports that the connection to a peer closed: its channel is dropped,
     * and the MAL is told the peer is lost unless another open channel to it
     * exists.
     *
     * @param remoteRootURI The root URI of the peer, or null to take it from
     * the channel.
     * @param channel The channel that closed, or null if not known.
     */
    void closeConnection(String remoteRootURI, ChainChannel channel);

    /**
     * Reports a communication error with a peer, handled as a closed
     * connection.
     *
     * @param remoteRootURI The root URI of the peer, or null to take it from
     * the channel.
     * @param channel The channel that failed, or null if not known.
     */
    void communicationError(String remoteRootURI, ChainChannel channel);
}
