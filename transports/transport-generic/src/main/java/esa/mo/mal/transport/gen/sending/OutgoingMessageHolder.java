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

import static esa.mo.mal.transport.gen.Transport.LOGGER;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.logging.Level;
import java.util.concurrent.TimeUnit;
import org.ccsds.moims.mo.mal.transport.MALMessage;

/**
 * This class holds the message to be sent in encoded format and a reply queue
 * that the internal sender of the message can listen to in order to be informed
 * if the message was successfully sent or not.
 *
 * @param <O> The type of the encoded message.
 */
public class OutgoingMessageHolder<O> {

    /**
     * The reply queue
     */
    private final BlockingQueue<Boolean> replyQueue;

    /**
     * How long to wait for confirmation of delivery, in nanoseconds; ignored
     * when {@link #waitIndefinitely} is set.
     */
    private final long timeoutNanos;
    /**
     * True to wait for confirmation of delivery without a time limit.
     */
    private final boolean waitIndefinitely;
    /**
     * The complete destination URI
     */
    private final String destinationURI;
    /**
     * The message handle for multi-send messages, may be NULL
     */
    private final Object multiSendHandle;
    /**
     * True if this is the last message in the multi-send for the supplied
     * handle
     */
    private final boolean lastForHandle;
    /**
     * The encoded message
     */
    @Deprecated
    private final MALMessage originalMessage;
    /**
     * The encoded message
     */
    private final O encodedMessage;

    /**
     * Will construct a new object and create a new internal reply queue.
     *
     * @param timeout The timeout in seconds to wait for confirmation of
     * delivery.
     * @param destinationRootURI The destination root URI, holds the connection
     * level URI.
     * @param destinationURI The complete destination URI.
     * @param multiSendHandle The message handle for multi-send messages, may be
     * NULL.
     * @param lastForHandle True if this is the last message in the multi-send
     * for the supplied handle.
     * @param originalMessage The un-encoded message to be sent
     * @param encodedMessage The encoded message to be sent
     */
    public OutgoingMessageHolder(final int timeout,
            final String destinationRootURI,
            final String destinationURI,
            final Object multiSendHandle,
            final boolean lastForHandle,
            final MALMessage originalMessage,
            O encodedMessage) {
        this(TimeUnit.SECONDS.toNanos(timeout), false, destinationURI, multiSendHandle,
                lastForHandle, originalMessage, encodedMessage);
    }

    /**
     * Will construct a new object and create a new internal reply queue.
     *
     * @param timeout How long to wait for confirmation of delivery; zero or
     * negative to wait without a time limit.
     * @param unit The unit of {@code timeout}.
     * @param destinationRootURI The destination root URI, holds the connection
     * level URI.
     * @param destinationURI The complete destination URI.
     * @param multiSendHandle The message handle for multi-send messages, may be
     * NULL.
     * @param lastForHandle True if this is the last message in the multi-send
     * for the supplied handle.
     * @param originalMessage The un-encoded message to be sent
     * @param encodedMessage The encoded message to be sent
     */
    public OutgoingMessageHolder(final long timeout,
            final TimeUnit unit,
            final String destinationRootURI,
            final String destinationURI,
            final Object multiSendHandle,
            final boolean lastForHandle,
            final MALMessage originalMessage,
            O encodedMessage) {
        this(unit.toNanos(Math.max(timeout, 0)), timeout <= 0, destinationURI, multiSendHandle,
                lastForHandle, originalMessage, encodedMessage);
    }

    private OutgoingMessageHolder(final long timeoutNanos,
            final boolean waitIndefinitely,
            final String destinationURI,
            final Object multiSendHandle,
            final boolean lastForHandle,
            final MALMessage originalMessage,
            O encodedMessage) {
        replyQueue = new LinkedBlockingQueue<>();
        this.timeoutNanos = timeoutNanos;
        this.waitIndefinitely = waitIndefinitely;
        this.destinationURI = destinationURI;
        this.multiSendHandle = multiSendHandle;
        this.lastForHandle = lastForHandle;
        this.originalMessage = originalMessage;
        this.encodedMessage = encodedMessage;
    }

    /**
     * This method blocks until there is an attempt to send the message.
     *
     * @return TRUE if the message was successfully sent and FALSE if there was
     * a communication or internal problem.
     * @throws InterruptedException in case of shutting down or internal error
     */
    public Boolean getResult() throws InterruptedException {
        return waitIndefinitely ? replyQueue.take()
                : replyQueue.poll(timeoutNanos, TimeUnit.NANOSECONDS);
    }

    /**
     * Sets the result indicating if the message was sent successfully.
     *
     * @param result TRUE if the message was successfully sent and FALSE if
     * there was a communication or internal problem.
     */
    public void setResult(Boolean result) {
        boolean inserted = replyQueue.add(result);
        if (!inserted) {
            // log error. According to the specification (see *add* call
            // documentation) this will always return true, or throw an
            // exception
            LOGGER.log(Level.SEVERE,
                    "Could not insert result to processing queue", new Throwable());
        }
    }

    /**
     * Returns the complete destination URI.
     *
     * @return the complete destination URI.
     */
    public String getDestinationURI() {
        return destinationURI;
    }

    /**
     * returns the multi send message handle.
     *
     * @return the message handle.
     */
    public Object getMultiSendHandle() {
        return multiSendHandle;
    }

    /**
     * Returns true is this is the last message in a multi-send for the current
     * handle.
     *
     * @return true if last message.
     */
    public boolean isLastForHandle() {
        return lastForHandle;
    }

    /**
     * Getter for the original message to be sent
     *
     * @return the original message
     */
    @Deprecated
    public MALMessage getOriginalMessage() {
        return originalMessage;
    }

    /**
     * Getter for the encoded message to be sent
     *
     * @return the encoded message
     */
    public O getEncodedMessage() {
        return encodedMessage;
    }
}
