/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO Transport Testbed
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
package esa.mo.testbed.transport.perf;

import java.util.LinkedHashMap;
import java.util.Map;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.transport.chain.Priority;

/**
 * One stream of messages in a scenario: its pattern, size, priority, rate and
 * number of sending threads. Immutable; build with {@link #builder(String)}.
 *
 * <p>
 * A flow is either <b>open-loop</b> (a fixed rate: each message has an intended
 * send time, and latency is measured from it, so a stalled sender shows up as
 * latency instead of hiding it) or <b>closed-loop</b> (rate 0: each thread sends
 * as fast as it can; with replies, it waits for the last reply before sending
 * again).
 */
public final class FlowSpec {

    /**
     * The harness's own header in every message; smaller sizes are raised to
     * it.
     */
    public static final int MIN_SIZE = Payload.HEADER_BYTES;

    private final String name;
    private final Pattern pattern;
    private final UOctet priority;
    private final int sizeBytes;
    private final int replyBytes;
    private final double ratePerSecond;
    private final int threads;
    private final int progressUpdates;

    private FlowSpec(final Builder b) {
        this.name = b.name;
        this.pattern = b.pattern;
        this.priority = b.priority;
        this.sizeBytes = Math.max(MIN_SIZE, b.sizeBytes);
        this.replyBytes = Math.max(MIN_SIZE, b.replyBytes);
        this.ratePerSecond = b.ratePerSecond;
        this.threads = b.threads;
        this.progressUpdates = b.progressUpdates;
    }

    /**
     * @param name The flow's name, unique within its scenario.
     * @return A builder for a closed-loop SEND flow of 1 KiB at NORMAL priority
     * on one thread.
     */
    public static Builder builder(final String name) {
        return new Builder(name);
    }

    public String name() {
        return name;
    }

    public Pattern pattern() {
        return pattern;
    }

    public UOctet priority() {
        return priority;
    }

    public int sizeBytes() {
        return sizeBytes;
    }

    public int replyBytes() {
        return replyBytes;
    }

    public double ratePerSecond() {
        return ratePerSecond;
    }

    public boolean openLoop() {
        return ratePerSecond > 0;
    }

    public int threads() {
        return threads;
    }

    public int progressUpdates() {
        return progressUpdates;
    }

    /**
     * @return The replies each message receives.
     */
    public int replies() {
        return pattern.replies(progressUpdates);
    }

    /**
     * @return The flow's parameters, for reports.
     */
    public Map<String, Object> toMap() {
        final Map<String, Object> map = new LinkedHashMap<String, Object>();
        map.put("name", name);
        map.put("pattern", pattern.name());
        map.put("priority", priorityName(priority));
        map.put("sizeBytes", sizeBytes);
        if (replies() > 0) {
            map.put("replies", replies());
            map.put("replyBytes", replyBytes);
        }
        map.put("ratePerSecond", openLoop() ? ratePerSecond : "max");
        map.put("threads", threads);
        return map;
    }

    /**
     * @return The well-known name of a priority, or its number.
     */
    static String priorityName(final UOctet priority) {
        if (Priority.LOW.equals(priority)) {
            return "LOW";
        }
        if (Priority.NORMAL.equals(priority)) {
            return "NORMAL";
        }
        if (Priority.HIGH.equals(priority)) {
            return "HIGH";
        }
        if (Priority.CONTROL.equals(priority)) {
            return "CONTROL";
        }
        return String.valueOf(priority.getValue());
    }

    /**
     * Builds a {@link FlowSpec}.
     */
    public static final class Builder {

        private final String name;
        private Pattern pattern = Pattern.SEND;
        private UOctet priority = Priority.NORMAL;
        private int sizeBytes = 1024;
        private int replyBytes = 64;
        private double ratePerSecond;
        private int threads = 1;
        private int progressUpdates = 3;

        private Builder(final String name) {
            if (name == null || name.trim().isEmpty()) {
                throw new IllegalArgumentException("A flow needs a name");
            }
            this.name = name;
        }

        public Builder pattern(final Pattern value) {
            this.pattern = value;
            return this;
        }

        public Builder priority(final UOctet value) {
            this.priority = value;
            return this;
        }

        public Builder size(final int bytes) {
            this.sizeBytes = bytes;
            return this;
        }

        public Builder replySize(final int bytes) {
            this.replyBytes = bytes;
            return this;
        }

        /**
         * @param perSecond Messages per second across all the flow's threads; 0
         * for closed-loop.
         * @return This builder.
         */
        public Builder rate(final double perSecond) {
            if (perSecond < 0) {
                throw new IllegalArgumentException("Rate must not be negative");
            }
            this.ratePerSecond = perSecond;
            return this;
        }

        public Builder threads(final int count) {
            if (count < 1) {
                throw new IllegalArgumentException("A flow needs at least one thread");
            }
            this.threads = count;
            return this;
        }

        public Builder progressUpdates(final int count) {
            if (count < 0) {
                throw new IllegalArgumentException("Updates must not be negative");
            }
            this.progressUpdates = count;
            return this;
        }

        public FlowSpec build() {
            return new FlowSpec(this);
        }
    }
}
