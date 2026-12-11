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

import java.nio.ByteBuffer;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageBody;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.Tap;

/**
 * The tap that logs each message and frame at INFO level on the logger
 * {@value #LOGGER_NAME}: a message as its header and body elements, a frame as
 * its length and its first octets in hexadecimal.
 *
 * <p>
 * The body of an incoming message is decoded to be logged; a body that cannot
 * be decoded is logged as such, and the message is delivered all the same.
 */
public final class SniffTap implements Tap {

    /**
     * The name of the logger.
     */
    public static final String LOGGER_NAME = "org.ccsds.moims.mo.mal.transport.sniff";

    private static final Logger LOGGER = Logger.getLogger(LOGGER_NAME);
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private final int frameOctets;

    /**
     * @param frameOctets The octets of each frame logged; zero logs only its
     * length.
     */
    public SniffTap(final int frameOctets) {
        if (frameOctets < 0) {
            throw new IllegalArgumentException("frameOctets must not be negative: " + frameOctets);
        }
        this.frameOctets = frameOctets;
    }

    @Override
    public void message(final Direction direction, final Exchange exchange) {
        if (!LOGGER.isLoggable(Level.INFO)) {
            return;
        }
        LOGGER.log(Level.INFO, "{0} message {1}: {2}, body {3}", new Object[]{
            direction, peer(direction, exchange.link()), exchange.header(), body(exchange.body())});
    }

    @Override
    public void frame(final Direction direction, final Exchange exchange) {
        if (!LOGGER.isLoggable(Level.INFO)) {
            return;
        }
        final ByteBuffer bytes = exchange.bytes();
        LOGGER.log(Level.INFO, "{0} frame {1}: {2}", new Object[]{
            direction, peer(direction, exchange.link()), frame(bytes)});
    }

    private static String peer(final Direction direction, final Link link) {
        final String remote = (link == null || link.remote() == null)
                ? "unknown" : link.remote().getValue();
        return (direction == Direction.OUTBOUND ? "to " : "from ") + remote;
    }

    /**
     * @return The body elements, or why they cannot be shown.
     */
    static String body(final Object body) {
        if (!(body instanceof MALMessage)) {
            return String.valueOf(body);
        }
        try {
            final MALMessageBody content = ((MALMessage) body).getBody();
            if (content == null) {
                return "[]";
            }
            final StringBuilder text = new StringBuilder("[");
            for (int i = 0; i < content.getElementCount(); i++) {
                if (i > 0) {
                    text.append(", ");
                }
                text.append(content.getBodyElement(i, null));
            }
            return text.append(']').toString();
        } catch (MALException | RuntimeException ex) {
            return "not decodable (" + ex + ")";
        }
    }

    /**
     * @return The frame's length and first octets in hexadecimal.
     */
    String frame(final ByteBuffer bytes) {
        if (bytes == null) {
            return "none";
        }
        final ByteBuffer view = bytes.duplicate();
        final int length = view.remaining();
        final StringBuilder text = new StringBuilder().append(length).append(" octets");
        final int shown = Math.min(length, frameOctets);
        if (shown > 0) {
            text.append(':');
            for (int i = 0; i < shown; i++) {
                final int octet = view.get() & 0xFF;
                text.append(' ').append(HEX[octet >>> 4]).append(HEX[octet & 0x0F]);
            }
            if (shown < length) {
                text.append(" ...");
            }
        }
        return text.toString();
    }
}
