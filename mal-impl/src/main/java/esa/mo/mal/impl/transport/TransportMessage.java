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

import static esa.mo.mal.impl.transport.ChainTransport.LOGGER;
import esa.mo.mal.impl.transport.body.LazyMessageBody;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.util.Map;
import java.util.logging.Level;
import org.ccsds.moims.mo.mal.BadEncodingException;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALInteractionException;
import org.ccsds.moims.mo.mal.encoding.MALElementOutputStream;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.encoding.MALEncodingContext;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageBody;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALTransmitErrorException;

/**
 * A generic implementation of the message interface.
 */
public class TransportMessage implements MALMessage, java.io.Serializable {

    private static final long serialVersionUID = 222222222222222L;
    /**
     * The message header.
     */
    protected MALMessageHeader header;
    /**
     * The message body, decoded when first read.
     */
    protected LazyMessageBody body;
    /**
     * The QoS properties of the message; may be null.
     */
    protected Map qosProperties;
    /**
     * The stream factory of the message's encoding.
     */
    protected MALElementStreamFactory encFactory;
    /**
     * The connection that the message arrived on or, for an answer, the one
     * that the answered message arrived on.
     */
    private transient ChainChannel connection;
    /**
     * What the binding needs to answer the message, if anything.
     */
    private transient Object replyHandle;
    /**
     * Whether the transport delivered the message without a link.
     */
    private transient boolean inProcess;

    /**
     * @param header The message header.
     * @param body The message body.
     * @param encFactory The stream factory of the message's encoding.
     * @param qosProperties The QoS properties of the message; may be null.
     */
    public TransportMessage(MALMessageHeader header, LazyMessageBody body,
            MALElementStreamFactory encFactory, Map qosProperties) {
        this.header = header;
        this.body = body;
        this.encFactory = encFactory;
        this.qosProperties = qosProperties;
    }

    /**
     * Constructor.
     *
     * @param header The message header to use.
     * @param qosProperties The QoS properties for this message.
     * @param encFactory The stream factory to use for decoding.
     * @param body the body of the message.
     * @throws org.ccsds.moims.mo.mal.MALInteractionException If the operation
     * is unknown.
     */
    @Deprecated
    public TransportMessage(
            final MALMessageHeader header,
            final Map qosProperties,
            final MALElementStreamFactory encFactory,
            final Object... body) throws MALInteractionException {
        this.header = header;
        this.body = LazyMessageBody.createMessageBody(header, encFactory, body);
        this.encFactory = encFactory;
        this.qosProperties = qosProperties;
    }

    @Override
    public MALMessageHeader getHeader() {
        return header;
    }

    @Override
    public MALMessageBody getBody() {
        return body;
    }

    @Override
    public Map getQoSProperties() {
        return qosProperties;
    }

    /**
     * @return For a received message, the connection it arrived on. For a
     * message to send, the connection to send it over. Null if there is none:
     * the message is then sent by its destination address.
     */
    public ChainChannel getConnection() {
        return connection;
    }

    /**
     * Sets the connection of the message. An answer is sent over the connection
     * that the answered message arrived on, because the address in the header
     * is only what the sender states.
     *
     * @param connection The connection; may be null.
     */
    public void setConnection(final ChainChannel connection) {
        this.connection = connection;
    }

    /**
     * @return For a received message, what its binding needs to answer it, such
     * as the HTTP response that is still open. For an answer, that of the
     * answered message. Null if there is none.
     */
    public Object getReplyHandle() {
        return replyHandle;
    }

    /**
     * Sets what the binding needs to answer the message. Only the binding knows
     * what it is; the MAL passes it from a received message to its answers.
     *
     * @param replyHandle The handle; may be null.
     */
    public void setReplyHandle(final Object replyHandle) {
        this.replyHandle = replyHandle;
    }

    /**
     * Makes this message an answer to a received one: it is sent the way that
     * leads to the sender of that message.
     *
     * @param received The answered message.
     */
    public void setAnswerTo(final TransportMessage received) {
        this.connection = received.connection;
        this.replyHandle = received.replyHandle;
    }

    /**
     * @return True if an endpoint of the same transport sent the message, and
     * the transport delivered it without a link. Then the address of its sender
     * is not only what a peer states.
     */
    public boolean isInProcess() {
        return inProcess;
    }

    /**
     * Marks the message as delivered without a link.
     */
    void setInProcess() {
        this.inProcess = true;
    }

    /**
     * Encodes the contents of the message into the provided stream
     *
     * @param streamFactory The stream factory to use for encoder creation.
     * @param enc The output stream to use for encoding.
     * @param outStream the stream to write to.
     * @param writeHeader True if the header should be written to the output
     * stream.
     * @throws MALException On encoding error.
     */
    public void encodeMessage(final MALElementStreamFactory streamFactory,
            final MALElementOutputStream enc,
            final OutputStream outStream,
            final boolean writeHeader) throws MALException {
        try {
            MALEncodingContext ctx = new MALEncodingContext(header);

            // If we have a header encode it
            if (writeHeader && (header != null)) {
                enc.writeHeader(header);
            }

            // Now encode the body:
            body.encodeMessageBody(streamFactory, enc, outStream, ctx);
        } catch (IllegalArgumentException ex1) {
            throw new MALException("Internal error encoding header of message", ex1);
        } catch (MALException ex2) {
            throw new MALException("Internal error encoding message for"
                    + " message with header:\n" + header.toString(), ex2);
        }
    }

    /**
     * Encodes the message.
     *
     * @return The message holder for the outgoing message.
     * @throws MALTransmitErrorException if an error.
     */
    public byte[] internalEncodeByteMessage() throws MALTransmitErrorException {
        // encode the message
        try {
            final ByteArrayOutputStream baos = new ByteArrayOutputStream();
            final MALElementOutputStream enc = encFactory.createOutputStream(baos);
            this.encodeMessage(encFactory, enc, baos, true);
            byte[] data = baos.toByteArray();

            // Message is encoded:
            LOGGER.log(Level.FINE, "Encoded message: {0}", new PacketToString(data));
            return data;
        } catch (MALException ex) {
            LOGGER.log(Level.SEVERE, "Could not encode message!", ex);
            throw new MALTransmitErrorException(this.getHeader(),
                    new BadEncodingException(null), null);
        }
    }

}
