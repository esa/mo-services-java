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
package esa.mo.mal.impl.transport.chain;

import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.ConcurrencyClass;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Inbound;
import org.ccsds.moims.mo.mal.transport.chain.Outbound;
import org.ccsds.moims.mo.mal.transport.chain.Stage;
import org.ccsds.moims.mo.mal.transport.chain.Tap;

/**
 * The stage that shows the messages passing through an encoding stage to a
 * {@link Tap}: an outgoing message before the encoding stage and its frame
 * after, an incoming frame before the encoding stage and its message after. It
 * takes the encoding stage's place in the chain, and has its concurrency and
 * capabilities.
 */
public final class TapStage implements Stage {

    private static final Logger LOGGER = Logger.getLogger(TapStage.class.getName());

    private final Stage encoding;
    private final Tap tap;

    /**
     * @param encoding The encoding stage observed.
     * @param tap The tap.
     */
    public TapStage(final Stage encoding, final Tap tap) {
        if (encoding == null || tap == null) {
            throw new IllegalArgumentException("encoding and tap must not be null");
        }
        this.encoding = encoding;
        this.tap = tap;
    }

    @Override
    public ConcurrencyClass concurrency() {
        return encoding.concurrency();
    }

    @Override
    public CapabilitySet requires() {
        return encoding.requires();
    }

    @Override
    public CapabilitySet provides() {
        return encoding.provides();
    }

    @Override
    public void outbound(final Exchange exchange, final Outbound next) throws MALException {
        message(Tap.Direction.OUTBOUND, exchange);
        encoding.outbound(exchange, encoded -> {
            frame(Tap.Direction.OUTBOUND, encoded);
            next.forward(encoded);
        });
    }

    @Override
    public void inbound(final Exchange exchange, final Inbound next) throws MALException {
        frame(Tap.Direction.INBOUND, exchange);
        encoding.inbound(exchange, decoded -> {
            message(Tap.Direction.INBOUND, decoded);
            next.deliver(decoded);
        });
    }

    private void message(final Tap.Direction direction, final Exchange exchange) {
        try {
            tap.message(direction, exchange);
        } catch (RuntimeException ex) {
            LOGGER.log(Level.WARNING, "The tap failed on a message", ex);
        }
    }

    private void frame(final Tap.Direction direction, final Exchange exchange) {
        try {
            tap.frame(direction, exchange);
        } catch (RuntimeException ex) {
            LOGGER.log(Level.WARNING, "The tap failed on a frame", ex);
        }
    }
}
