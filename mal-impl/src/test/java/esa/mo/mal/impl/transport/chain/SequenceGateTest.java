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

import java.util.ArrayList;
import java.util.List;
import org.ccsds.moims.mo.mal.MALException;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

/**
 * Unit tests for {@link SequenceGate}, focusing on the buffering and
 * failure-robustness paths that the concurrency tests do not pin down directly.
 */
public class SequenceGateTest {

    /**
     * Actions offered out of order run in strict ticket order; an action is held
     * back until all earlier tickets have run.
     */
    @Test
    public void buffersUntilContiguous() throws MALException {
        final SequenceGate gate = new SequenceGate();
        final List<Integer> order = new ArrayList<Integer>();

        gate.release(2, record(order, 2));
        gate.release(0, record(order, 0));
        assertEquals("ticket 0 runs; 2 still buffered behind 1", "[0]", order.toString());

        gate.release(1, record(order, 1));
        assertEquals("1 unblocks 1 and the buffered 2", "[0, 1, 2]", order.toString());
    }

    /**
     * A checked failure in one action is reported but does not stop the gate
     * from releasing the actions buffered behind it.
     */
    @Test
    public void checkedFailureDoesNotStallSuccessors() throws MALException {
        final SequenceGate gate = new SequenceGate();
        final List<Integer> order = new ArrayList<Integer>();

        // Offer 1 first (buffered), then 0 which fails: draining 0 must throw but
        // still release 1.
        gate.release(1, record(order, 1));
        MALException thrown = null;
        try {
            gate.release(0, new SequenceGate.GatedAction() {
                @Override
                public void run() throws MALException {
                    throw new MALException("boom");
                }
            });
        } catch (MALException ex) {
            thrown = ex;
        }

        assertTrue("the failure is reported", thrown != null && "boom".equals(thrown.getMessage()));
        assertEquals("the successor still ran", "[1]", order.toString());
    }

    /**
     * An unchecked failure is swallowed (logged) and draining continues.
     */
    @Test
    public void uncheckedFailureDoesNotStallSuccessors() throws MALException {
        final SequenceGate gate = new SequenceGate();
        final List<Integer> order = new ArrayList<Integer>();

        gate.release(1, record(order, 1));
        gate.release(0, new SequenceGate.GatedAction() {
            @Override
            public void run() {
                throw new IllegalStateException("boom");
            }
        });

        assertEquals("the successor still ran", "[1]", order.toString());
    }

    private static SequenceGate.GatedAction record(final List<Integer> order, final int value) {
        return new SequenceGate.GatedAction() {
            @Override
            public void run() {
                order.add(Integer.valueOf(value));
            }
        };
    }
}
