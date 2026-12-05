/* ----------------------------------------------------------------------------
 * Copyright (C) 2013      European Space Agency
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

import org.ccsds.moims.mo.mal.MALException;

/**
 * A composable transform in the chain. Each stage performs one concern on the
 * way <em>down</em> (send) and reverses it on the way <em>up</em> (receive); the
 * two directions are explicit methods so the code reads in both. A
 * one-directional stage leaves the other direction as a pass-through.
 *
 * <p>
 * The chain is an ordered list of stages above a {@link Link}. A stage receives
 * an {@link Exchange}, transforms it, and forwards it to the next stage via the
 * supplied {@link Outbound} / {@link Inbound} handle. Because forwarding is
 * explicit, a stage may short-circuit, drop, split or merge exchanges rather
 * than being limited to a one-in, one-out transform.
 *
 * <p>
 * A stage declares its {@link #concurrency() concurrency class} so the framework
 * can schedule the chain multi-threaded, and the capabilities it
 * {@link #requires() requires} from below and {@link #provides() provides}
 * above, which the chain builder resolves at build time.
 *
 * <p>
 * <b>Threading contract:</b> forwarding is a tail hand-off. Once a stage calls
 * {@code next.forward} (down) or {@code next.deliver} (up), the framework may
 * continue processing the exchange on another thread immediately, so the stage
 * must not read or modify the exchange after it has forwarded it. A stage that
 * declares {@link ConcurrencyClass#STATELESS} or
 * {@link ConcurrencyClass#SHARED_READ_ONLY} may be invoked concurrently for
 * different messages and so must hold no mutable per-message state in the stage
 * object itself; only a {@link ConcurrencyClass#CHANNEL_SERIAL} stage is
 * guaranteed to be invoked one message at a time, in order, within a channel.
 *
 * <p>
 * <b>Emission rules.</b> The framework keeps per-channel order across parallel
 * processing by sequencing messages between serialisation points, so how many
 * frames a stage may forward per invocation depends on its class:
 * <ul>
 * <li>A STATELESS or SHARED_READ_ONLY stage forwards <em>at most one</em> frame,
 * and only during the call. Forwarding none drops the message (the framework
 * accounts for the gap). Forwarding a second time is rejected.</li>
 * <li>A CHANNEL_SERIAL stage may, on the way up, forward any number of frames,
 * including later (holding, reordering, reassembling); the framework re-sequences
 * whatever it emits. On the way down it forwards at most one frame per call,
 * during the call, since each outbound message holds one egress slot; batching
 * and segmentation on the down path are a later extension.</li>
 * </ul>
 */
public interface Stage {

    /**
     * @return How this stage may be scheduled relative to other messages. Never
     * null.
     */
    ConcurrencyClass concurrency();

    /**
     * @return The capabilities this stage needs from the chain below it. The
     * builder rejects a chain whose link does not provide them. Never null; use
     * {@link CapabilitySet#EMPTY} if none.
     */
    CapabilitySet requires();

    /**
     * @return The capabilities this stage adds, visible to stages above it (for
     * example a reliability stage provides {@link Capability#RELIABLE}). Never
     * null; use {@link CapabilitySet#EMPTY} if none.
     */
    CapabilitySet provides();

    /**
     * Transforms an outbound exchange and forwards it towards the link.
     *
     * @param exchange The exchange moving down. Must not be null.
     * @param next The handle to the next stage down. Must not be null.
     * @throws MALException If the stage fails to process the exchange.
     */
    void outbound(Exchange exchange, Outbound next) throws MALException;

    /**
     * Transforms an inbound exchange and delivers it towards the MAL.
     *
     * @param exchange The exchange moving up. Must not be null.
     * @param next The handle to the next stage up. Must not be null.
     * @throws MALException If the stage fails to process the exchange.
     */
    void inbound(Exchange exchange, Inbound next) throws MALException;
}
