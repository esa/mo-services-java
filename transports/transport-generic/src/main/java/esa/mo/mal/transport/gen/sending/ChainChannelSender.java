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

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.concurrent.ExecutionException;
import org.ccsds.moims.mo.mal.MALException;

/**
 * The {@link MessageSender} the generic transport registers for a connection
 * carried by a chain. {@link ChainMessageSender} recognises it and sends through
 * its {@link ChainChannel} directly; this blocking implementation exists only so
 * the interface contract holds if a plain sender is ever handed one.
 */
public final class ChainChannelSender implements MessageSender<byte[]> {

    private final ChainChannel channel;

    /**
     * @param channel The connection. Must not be null.
     */
    public ChainChannelSender(final ChainChannel channel) {
        this.channel = channel;
    }

    /**
     * @return The connection this sender writes to.
     */
    public ChainChannel channel() {
        return channel;
    }

    @Override
    public void sendEncodedMessage(final OutgoingMessageHolder<byte[]> holder) throws IOException {
        try {
            channel.send(holder).get();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted while sending");
        } catch (ExecutionException ex) {
            throw new IOException(ex.getCause());
        } catch (MALException ex) {
            throw new IOException(ex);
        }
    }

    @Override
    public void close() {
        channel.close();
    }
}
