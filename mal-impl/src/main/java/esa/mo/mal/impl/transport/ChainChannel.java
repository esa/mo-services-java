/* ----------------------------------------------------------------------------
 * Copyright (C) 2014      European Space Agency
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

import java.util.concurrent.CompletableFuture;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.transport.MALMessage;

/**
 * One connection to a peer, carried by a transport chain, as the
 * {@link ChainTransport} sees it. Each binding provides it over its chain
 * (see {@link PeerChannels} and {@link DuplexChannels}).
 *
 * <p>
 * A channel that also receives (a duplex connection, such as a TCP connection)
 * learns the root URI of its peer from the first message received on it, so
 * that replies to that peer travel back over the same connection.
 */
public interface ChainChannel {

    /**
     * Sends a message that the chain encodes, with the given encoding, in its
     * {@link CodecStage} (below any stage that works on the message, such as
     * ordering). Blocks while the connection's egress is full (for at most the
     * transport's admission timeout); admission precedes encoding.
     *
     * @param message The message; also the exchange's body.
     * @param encoding Encodes the message with the transport's encoder.
     * @return Completed once the frame is written, exceptionally if it was not.
     * @throws MALException If the message could not be admitted or encoded.
     */
    CompletableFuture<Void> send(MALMessage message, CodecStage.Encoding encoding)
            throws MALException;

    /**
     * @return True once the connection is closed or has failed.
     */
    boolean isClosed();

    /**
     * Closes the connection. Idempotent.
     */
    void close();

    /**
     * @return The root URI of the peer, or null while it is not known (a
     * connection accepted from a peer that has not yet sent a message).
     */
    String getRemoteURI();

    /**
     * @return The root URI that this transport opened the connection to, or
     * null if the peer opened it. Unlike the address that a peer states, it
     * tells which peer is at the other end.
     */
    default String getOpenedTo() {
        return null;
    }

    /**
     * Records the root URI of the peer, learnt from a received message.
     *
     * @param remoteURI The peer's root URI.
     */
    void setRemoteURI(String remoteURI);
}
