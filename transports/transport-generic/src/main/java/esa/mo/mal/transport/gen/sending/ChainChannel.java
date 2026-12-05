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
package esa.mo.mal.transport.gen.sending;

import java.util.concurrent.CompletableFuture;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.transport.MALMessage;

/**
 * One outgoing connection carried by a transport chain, as the generic
 * transport's senders see it. A transport running in chain mode implements it
 * over its chain; {@link ChainMessageSender} sends through it.
 */
public interface ChainChannel {

    /**
     * Sends an already-encoded message, blocking while the connection's egress
     * is full (for at most the transport's admission timeout).
     *
     * @param holder The encoded message.
     * @return Completed once the frame is written, exceptionally if it was not.
     * @throws MALException If the message could not be admitted.
     */
    CompletableFuture<Void> send(OutgoingMessageHolder<byte[]> holder) throws MALException;

    /**
     * Sends a message that the chain encodes, with the given encoding, in its
     * {@link EncodeStage} (below any stage that works on the message, such as
     * ordering). Blocks while the connection's egress is full (for at most the
     * transport's admission timeout); admission precedes encoding.
     *
     * @param message The message; also the exchange's body.
     * @param encoding Encodes the message with the transport's encoder.
     * @return Completed once the frame is written, exceptionally if it was not.
     * @throws MALException If the message could not be admitted or encoded.
     */
    CompletableFuture<Void> send(MALMessage message, EncodeStage.Encoding encoding)
            throws MALException;

    /**
     * @return True once the connection is closed or has failed.
     */
    boolean isClosed();

    /**
     * Closes the connection. Idempotent.
     */
    void close();
}
