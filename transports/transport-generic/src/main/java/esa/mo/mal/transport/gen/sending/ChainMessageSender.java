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

import esa.mo.mal.transport.gen.GENMessage;
import esa.mo.mal.transport.gen.Transport;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;

/**
 * The outgoing channel to one peer of a transport running in chain mode.
 *
 * <p>
 * The default {@link ConcurrentMessageSender} puts every message through an
 * unbounded FIFO queue and its own sender thread, which would sit in front of
 * the priority egress and defeat it. This subclass instead sends from the MAL
 * caller's own thread straight into the connection's chain, so concurrent
 * senders meet at the bounded priority egress: a higher-priority message
 * overtakes queued bulk traffic, and a flooding sender is back-pressured on its
 * own thread.
 *
 * <p>
 * The generic transport's contract is kept: the message holder's result is set
 * to true once the frame has actually been written, or false if it was not; on
 * failure the transport is told of a communication error, as the sender
 * threads did. That handling is moved off the egress writer thread, which may
 * otherwise end up closing (and waiting for) itself.
 *
 * <p>
 * The transport sends a message with {@link #sendThroughChain}, which hands
 * the chain the message and the transport's encoder, so that the chain's
 * stages work on the message before its {@link CodecStage} encodes it.
 */
public final class ChainMessageSender extends ConcurrentMessageSender {

    private static final Logger LOGGER = Logger.getLogger(ChainMessageSender.class.getName());

    private final Transport transport;
    private volatile ChainChannel channel;

    /**
     * @param transport The transport whose channel this is.
     * @param targetURI The peer's root URI.
     */
    public ChainMessageSender(final Transport transport, final String targetURI) {
        super(transport, targetURI);
        this.transport = transport;
    }

    @Override
    public synchronized int addProcessor(final MessageSender messageSender, final String uriTo) {
        if (messageSender instanceof ChainChannelSender) {
            final ChainChannel offered = ((ChainChannelSender) messageSender).channel();
            final ChainChannel current = channel;
            // One connection per peer: keep the open one, adopt a newer one only
            // if the current connection is gone (the peer reconnected).
            if (current == null || current.isClosed()) {
                channel = offered;
            }
            return 1;
        }
        return super.addProcessor(messageSender, uriTo);
    }

    @Override
    public synchronized int getNumberOfProcessors() {
        final ChainChannel current = channel;
        return (current != null && !current.isClosed()) ? 1 : super.getNumberOfProcessors();
    }

    @Override
    @SuppressWarnings("unchecked")
    public void sendMessage(final OutgoingMessageHolder message) {
        final ChainChannel current = channel;
        if (current == null || current.isClosed()) {
            if (super.getNumberOfProcessors() > 0) {
                super.sendMessage(message);
            } else {
                message.setResult(Boolean.FALSE);
                if (current != null) {
                    // A dead channel: have the transport drop this sender, so
                    // the next send reconnects instead of failing for ever.
                    reportFailure();
                }
            }
            return;
        }
        final CompletableFuture<Void> written;
        try {
            written = current.send((OutgoingMessageHolder<byte[]>) message);
        } catch (MALException ex) {
            // Not admitted (the egress stayed full, or the channel is closing).
            // A busy connection is not a broken one, so this fails only the
            // message, as a result timeout always did.
            LOGGER.log(Level.WARNING, "Could not send to " + getTargetURI(), ex);
            message.setResult(Boolean.FALSE);
            return;
        }
        track(current, written, message);
    }

    /**
     * Sends a message through the open chain channel, which encodes it with
     * the given encoder after the chain's stages above encoding have run. The
     * stages run on the calling thread (the transports' chains have no worker
     * pool), so the encoding, and any failure of it, normally happens before
     * this returns, as when the transport encoded first. The exception: behind
     * a serial stage (ordering), a message that reaches the stage's sequence
     * gate while an earlier one is still passing is carried on by that earlier
     * sender's thread; a failure to encode it then fails only its write.
     *
     * @param message The message to send.
     * @param encode The transport's encoding of the message into a holder.
     * @return The holder whose result reports the outcome, or null if no chain
     * channel is open (the caller then encodes and sends as before).
     * @throws Exception If the message could not be encoded, as the transport's
     * encoder reports it.
     */
    @SuppressWarnings("unchecked")
    public OutgoingMessageHolder sendThroughChain(final GENMessage message,
            final Callable<OutgoingMessageHolder> encode) throws Exception {
        final ChainChannel current = channel;
        if (current == null || current.isClosed()) {
            return null;
        }
        final AtomicReference<OutgoingMessageHolder> encoded = new AtomicReference<>();
        final AtomicReference<Exception> encodeFailure = new AtomicReference<>();
        final CompletableFuture<Void> written;
        try {
            written = current.send(message, () -> {
                final OutgoingMessageHolder holder;
                try {
                    holder = encode.call();
                } catch (Exception ex) {
                    encodeFailure.set(ex);
                    throw (ex instanceof MALException) ? (MALException) ex
                            : new MALException("Could not encode the message", ex);
                }
                encoded.set(holder);
                return (byte[]) holder.getEncodedMessage();
            });
        } catch (MALException ex) {
            if (encodeFailure.get() != null) {
                throw encodeFailure.get();
            }
            // Not admitted (the egress stayed full, or the channel is closing):
            // this fails only the message, as in sendMessage.
            LOGGER.log(Level.WARNING, "Could not send to " + getTargetURI(), ex);
            final OutgoingMessageHolder failed = resultHolder(message);
            failed.setResult(Boolean.FALSE);
            return failed;
        }
        if (encodeFailure.get() != null) {
            // Encoded on this thread but failed; a stage behind a sequence gate
            // (such as ordering) reports it only through the write outcome.
            throw encodeFailure.get();
        }
        OutgoingMessageHolder holder = encoded.get();
        if (holder == null) {
            // Encoded off this thread (another sender's thread released it from
            // a sequence gate): report the outcome on a holder of our own.
            holder = resultHolder(message);
        }
        track(current, written, holder);
        return holder;
    }

    private OutgoingMessageHolder<byte[]> resultHolder(final GENMessage message) {
        return new OutgoingMessageHolder<byte[]>(0, TimeUnit.MILLISECONDS, getTargetURI(),
                getTargetURI(), null, true, message, null);
    }

    /**
     * Sets the holder's result from the write outcome, and reports a failed
     * write on a live connection to the transport.
     */
    private void track(final ChainChannel current, final CompletableFuture<Void> written,
            final OutgoingMessageHolder message) {
        written.whenComplete((ok, failure) -> {
            if (failure == null) {
                message.setResult(Boolean.TRUE);
            } else {
                LOGGER.log(Level.WARNING, "Could not write to " + getTargetURI(), failure);
                message.setResult(Boolean.FALSE);
                if (!current.isClosed()) {
                    // A write failed on a live connection: report it, as the
                    // sender threads did on an I/O error.
                    reportFailure();
                }
            }
        });
    }

    @Override
    public synchronized void terminate() {
        final ChainChannel current = channel;
        channel = null;
        if (current != null) {
            // The transport calls this while holding its channel-table lock.
            // Closing a chain waits for its writer, which may be stuck on a
            // stalled connection, so close off this thread rather than block
            // channel set-up for every other peer.
            ForkJoinPool.commonPool().execute(current::close);
        }
        super.terminate();
    }

    /**
     * Tells the transport, off the calling thread (which may be the egress
     * writer), so that it closes this channel and lets it be re-established.
     */
    private void reportFailure() {
        final String target = getTargetURI();
        ForkJoinPool.commonPool().execute(() -> transport.communicationError(target, null));
    }
}
