/* ----------------------------------------------------------------------------
 * Copyright (C) 2013      European Space Agency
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

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;

/**
 * A reorder buffer that enforces in-order egress on a channel while the stages
 * that produce each message run in parallel.
 *
 * <p>
 * A message takes a monotonically increasing {@link #ticket() ticket} at ingress
 * (in submission order), then — after its stages have run, possibly on another
 * thread and finishing out of order — calls {@link #release(long, GatedAction)}.
 * The gate runs the actions strictly in ticket order (0, 1, 2, ...) and never
 * two at once, so message <em>N</em> is written to the wire before <em>N+1</em>
 * even if <em>N+1</em> finished its stages first.
 *
 * <p>
 * Because egress to a single link is serialized anyway, the ordered actions run
 * under the gate's monitor. If an action fails, the gate still releases every
 * other ready action (so no later message is stuck behind the failure) and then
 * reports the first checked failure to the caller that triggered it; an
 * unchecked failure is logged and draining continues.
 *
 * <p>
 * <b>Contract:</b> the gate expects a contiguous ticket stream 0, 1, 2, ...,
 * every ticket released exactly once; a missing ticket would stall the gate and
 * buffer all successors. {@link Chain} guarantees this: a message dropped or
 * failed before a gate is released there as a no-op (a skip), and every
 * {@code CHANNEL_SERIAL} gate re-sequences what its stage emits, so holding,
 * splitting or reassembling stages never leave gaps.
 */
final class SequenceGate {

    private static final Logger LOGGER = Logger.getLogger(SequenceGate.class.getName());

    /**
     * An egress action that may fail; typically a {@code link.send(...)}.
     */
    interface GatedAction {

        void run() throws MALException;
    }

    private final AtomicLong tickets = new AtomicLong(0);
    private final Map<Long, GatedAction> pending = new HashMap<Long, GatedAction>();
    private final Object monitor = new Object();
    private long nextToRelease = 0;

    /**
     * @return The next ingress ticket. Called in the order messages are
     * submitted, so ticket order is wire order.
     */
    long ticket() {
        return tickets.getAndIncrement();
    }

    /**
     * Offers the action for the given ticket. Runs it, and any now-contiguous
     * buffered successors, in strict ticket order.
     *
     * @param ticket The message's ingress ticket.
     * @param action The egress action to run when its turn comes. Must not be
     * null.
     * @throws MALException If an action run during this call failed; the first
     * such failure is reported.
     */
    void release(final long ticket, final GatedAction action) throws MALException {
        MALException firstFailure = null;
        synchronized (monitor) {
            pending.put(ticket, action);
            GatedAction ready;
            while ((ready = pending.remove(nextToRelease)) != null) {
                nextToRelease++;
                try {
                    ready.run();
                } catch (MALException ex) {
                    // Remember the first checked failure, but keep draining so
                    // later messages are not stuck behind this one.
                    if (firstFailure == null) {
                        firstFailure = ex;
                    }
                } catch (RuntimeException ex) {
                    // An unchecked failure must not abort the drain either.
                    LOGGER.log(Level.WARNING, "Sequenced egress action failed", ex);
                }
            }
        }
        if (firstFailure != null) {
            throw firstFailure;
        }
    }
}
