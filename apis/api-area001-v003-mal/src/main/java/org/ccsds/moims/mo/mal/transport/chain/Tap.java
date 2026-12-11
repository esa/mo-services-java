/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO MAL Java API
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
package org.ccsds.moims.mo.mal.transport.chain;

/**
 * An observer of the messages that pass through a chain, on both sides of
 * their encoding: it sees each outgoing message before it is encoded and its
 * frame after, and each incoming frame before it is decoded and its message
 * after. Sniffing (logging) and auditing are implementations of this one
 * interface.
 *
 * <p>
 * A tap observes and must not change the exchange. It may be called
 * concurrently for different messages, so an implementation is thread-safe. An
 * exception it throws is logged, and does not stop the message.
 */
public interface Tap {

    /**
     * The direction of a message.
     */
    enum Direction {
        /**
         * Sent: the message is seen before its frame.
         */
        OUTBOUND,
        /**
         * Received: the frame is seen before its message.
         */
        INBOUND
    }

    /**
     * Observes a message: an outgoing one before it is encoded, an incoming
     * one after it is decoded.
     *
     * @param direction The direction.
     * @param exchange The exchange, whose {@link Exchange#header()} and
     * {@link Exchange#body()} hold the message.
     */
    void message(Direction direction, Exchange exchange);

    /**
     * Observes a frame: an outgoing one after its message is encoded, an
     * incoming one before it is decoded.
     *
     * @param direction The direction.
     * @param exchange The exchange, whose {@link Exchange#bytes()} hold the
     * frame.
     */
    void frame(Direction direction, Exchange exchange);
}
