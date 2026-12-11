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
package esa.mo.testbed.transport.emulation;

import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The faults a {@link FaultInjectingDriver} applies to the frames sent over
 * its links, changeable while frames are sent. Commanded faults (drop,
 * duplicate or hold back the next frames) apply to the next frames sent, in
 * that order of precedence; a link that is down drops every frame; and a loss
 * rate drops frames at random, from a seed so that a run can be repeated.
 * Thread-safe.
 */
public final class LinkFaults {

    /**
     * What happens to one frame.
     */
    public enum Decision {
        /**
         * The frame is sent.
         */
        SEND,
        /**
         * The frame is lost.
         */
        DROP,
        /**
         * The frame is sent twice.
         */
        DUPLICATE,
        /**
         * The frame is held back and sent after the next frame.
         */
        HOLD
    }

    private int dropNext;
    private int duplicateNext;
    private int holdNext;
    private boolean down;
    private double lossRate;
    private Random random = new Random(0);
    private final AtomicLong sent = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong duplicated = new AtomicLong();
    private final AtomicLong heldBack = new AtomicLong();

    /**
     * Drops the next frames.
     *
     * @param frames How many.
     * @return These faults.
     */
    public synchronized LinkFaults dropNext(final int frames) {
        this.dropNext += frames;
        return this;
    }

    /**
     * Sends each of the next frames twice.
     *
     * @param frames How many.
     * @return These faults.
     */
    public synchronized LinkFaults duplicateNext(final int frames) {
        this.duplicateNext += frames;
        return this;
    }

    /**
     * Holds back each of the next frames until the frame after it has been
     * sent, so that the two arrive in reverse order.
     *
     * @param frames How many.
     * @return These faults.
     */
    public synchronized LinkFaults holdNext(final int frames) {
        this.holdNext += frames;
        return this;
    }

    /**
     * Takes the link down (every frame is dropped) or up again.
     *
     * @param isDown True to take the link down.
     * @return These faults.
     */
    public synchronized LinkFaults down(final boolean isDown) {
        this.down = isDown;
        return this;
    }

    /**
     * Drops frames at random.
     *
     * @param rate The probability that a frame is dropped; 0 for none.
     * @param seed The seed of the random decisions.
     * @return These faults.
     */
    public synchronized LinkFaults lossRate(final double rate, final long seed) {
        if (rate < 0 || rate > 1) {
            throw new IllegalArgumentException("The loss rate must be between 0 and 1: " + rate);
        }
        this.lossRate = rate;
        this.random = new Random(seed);
        return this;
    }

    /**
     * Removes every fault: frames are sent as given.
     *
     * @return These faults.
     */
    public synchronized LinkFaults clear() {
        dropNext = 0;
        duplicateNext = 0;
        holdNext = 0;
        down = false;
        lossRate = 0;
        return this;
    }

    /**
     * @return The frames given to the links to send.
     */
    public long sent() {
        return sent.get();
    }

    /**
     * @return The frames dropped.
     */
    public long dropped() {
        return dropped.get();
    }

    /**
     * @return The frames sent twice.
     */
    public long duplicated() {
        return duplicated.get();
    }

    /**
     * @return The frames held back.
     */
    public long heldBack() {
        return heldBack.get();
    }

    /**
     * Decides the fate of the next frame, and counts it. Used by
     * {@link FaultInjectingDriver}, and by a link that applies the faults
     * itself (for example to each packet of a frame).
     *
     * @return The decision.
     */
    public synchronized Decision next() {
        sent.incrementAndGet();
        final Decision decision;
        if (dropNext > 0) {
            dropNext--;
            decision = Decision.DROP;
        } else if (down) {
            decision = Decision.DROP;
        } else if (duplicateNext > 0) {
            duplicateNext--;
            decision = Decision.DUPLICATE;
        } else if (holdNext > 0) {
            holdNext--;
            decision = Decision.HOLD;
        } else if (lossRate > 0 && random.nextDouble() < lossRate) {
            decision = Decision.DROP;
        } else {
            decision = Decision.SEND;
        }
        switch (decision) {
            case DROP:
                dropped.incrementAndGet();
                break;
            case DUPLICATE:
                duplicated.incrementAndGet();
                break;
            case HOLD:
                heldBack.incrementAndGet();
                break;
            default:
                break;
        }
        return decision;
    }
}
