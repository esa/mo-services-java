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

import esa.mo.mal.impl.transport.chain.PriorityEgress;
import esa.mo.testbed.transport.emulation.LinkConditions;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A measured run: flows sent concurrently from a client node to a server node
 * (and to subscriber nodes for publish flows), over links with the given
 * conditions. Immutable; build with {@link #builder(String)}.
 *
 * <p>
 * A run has a warm-up, whose messages are not counted, and a measurement
 * window; messages whose intended send time falls in the window are measured.
 * Afterwards, messages still in flight are given a drain period to arrive.
 */
public final class Scenario {

    /**
     * The priority replies are sent at.
     */
    public enum ReplyPriority {
        /**
         * NORMAL, whatever the request's priority.
         */
        NORMAL,
        /**
         * The priority of the message replied to.
         */
        SAME_AS_REQUEST
    }

    private final String name;
    private final String description;
    private final LinkConditions conditions;
    private final List<FlowSpec> flows;
    private final int connections;
    private final int subscribers;
    private final int egressCapacity;
    private final long egressBytes;
    private final long warmupMillis;
    private final long measureMillis;
    private final long drainMillis;
    private final long admissionTimeoutMillis;
    private final int responderThreads;
    private final ReplyPriority replyPriority;
    private final boolean measureRetainedHeap;

    private Scenario(final Builder b) {
        this.name = b.name;
        this.description = b.description;
        this.conditions = b.conditions;
        this.flows = Collections.unmodifiableList(new ArrayList<FlowSpec>(b.flows));
        this.connections = b.connections;
        this.subscribers = b.subscribers;
        this.egressCapacity = b.egressCapacity;
        this.egressBytes = b.egressBytes;
        this.warmupMillis = b.warmupMillis;
        this.measureMillis = b.measureMillis;
        this.drainMillis = b.drainMillis;
        this.admissionTimeoutMillis = b.admissionTimeoutMillis;
        this.responderThreads = b.responderThreads;
        this.replyPriority = b.replyPriority;
        this.measureRetainedHeap = b.measureRetainedHeap;
    }

    /**
     * @param name The scenario's name, unique within a report; used to match
     * scenarios when reports are compared.
     * @return A builder.
     */
    public static Builder builder(final String name) {
        return new Builder(name);
    }

    public String name() {
        return name;
    }

    public String description() {
        return description;
    }

    public LinkConditions conditions() {
        return conditions;
    }

    public List<FlowSpec> flows() {
        return flows;
    }

    public int connections() {
        return connections;
    }

    public int subscribers() {
        return subscribers;
    }

    /**
     * @return The egress frame limit per priority class.
     */
    public int egressCapacity() {
        return egressCapacity;
    }

    /**
     * @return The egress byte limit (high-water mark) per priority class.
     */
    public long egressBytes() {
        return egressBytes;
    }

    public long warmupMillis() {
        return warmupMillis;
    }

    public long measureMillis() {
        return measureMillis;
    }

    public long drainMillis() {
        return drainMillis;
    }

    public long admissionTimeoutMillis() {
        return admissionTimeoutMillis;
    }

    public int responderThreads() {
        return responderThreads;
    }

    public ReplyPriority replyPriority() {
        return replyPriority;
    }

    public boolean measureRetainedHeap() {
        return measureRetainedHeap;
    }

    /**
     * @return True if a flow publishes, so subscriber nodes are needed.
     */
    public boolean publishes() {
        for (final FlowSpec flow : flows) {
            if (flow.pattern() == Pattern.PUBLISH) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return The scenario's parameters, for reports.
     */
    public Map<String, Object> toMap() {
        final Map<String, Object> map = new LinkedHashMap<String, Object>();
        map.put("connections", connections);
        if (publishes()) {
            map.put("subscribers", subscribers);
        }
        map.put("egressFramesPerClass", egressCapacity);
        map.put("egressBytesPerClass", egressBytes);
        map.put("warmupMillis", warmupMillis);
        map.put("measureMillis", measureMillis);
        map.put("admissionTimeoutMillis", admissionTimeoutMillis);
        map.put("replyPriority", replyPriority.name());
        return map;
    }

    /**
     * Builds a {@link Scenario}.
     */
    public static final class Builder {

        private final String name;
        private String description = "";
        private LinkConditions conditions = LinkConditions.NONE;
        private final List<FlowSpec> flows = new ArrayList<FlowSpec>();
        private int connections = 1;
        private int subscribers = 4;
        private int egressCapacity = PriorityEgress.DEFAULT_FRAMES_PER_CLASS;
        private long egressBytes = PriorityEgress.DEFAULT_BYTES_PER_CLASS;
        private long warmupMillis = 1000;
        private long measureMillis = 5000;
        private long drainMillis = 10000;
        private long admissionTimeoutMillis = 30000;
        private int responderThreads = 4;
        private ReplyPriority replyPriority = ReplyPriority.NORMAL;
        private boolean measureRetainedHeap;

        private Builder(final String name) {
            if (name == null || name.trim().isEmpty()) {
                throw new IllegalArgumentException("A scenario needs a name");
            }
            this.name = name;
        }

        public Builder description(final String text) {
            this.description = text;
            return this;
        }

        public Builder conditions(final LinkConditions value) {
            this.conditions = value;
            return this;
        }

        public Builder flow(final FlowSpec flow) {
            this.flows.add(flow);
            return this;
        }

        /**
         * @param count Links from the client to the server; a flow's threads
         * are spread over them.
         * @return This builder.
         */
        public Builder connections(final int count) {
            this.connections = positive(count, "connections");
            return this;
        }

        public Builder subscribers(final int count) {
            this.subscribers = positive(count, "subscribers");
            return this;
        }

        public Builder egressCapacity(final int frames) {
            this.egressCapacity = positive(frames, "egress capacity");
            return this;
        }

        public Builder egressBytes(final long bytes) {
            if (bytes < 1) {
                throw new IllegalArgumentException("The egress bytes must be positive");
            }
            this.egressBytes = bytes;
            return this;
        }

        public Builder warmupMillis(final long millis) {
            this.warmupMillis = Math.max(0, millis);
            return this;
        }

        public Builder measureMillis(final long millis) {
            this.measureMillis = positive(millis, "measurement window");
            return this;
        }

        public Builder drainMillis(final long millis) {
            this.drainMillis = Math.max(0, millis);
            return this;
        }

        /**
         * @param millis How long a send waits for egress capacity; negative to
         * wait indefinitely.
         * @return This builder.
         */
        public Builder admissionTimeoutMillis(final long millis) {
            this.admissionTimeoutMillis = millis;
            return this;
        }

        public Builder responderThreads(final int count) {
            this.responderThreads = positive(count, "responder threads");
            return this;
        }

        public Builder replyPriority(final ReplyPriority value) {
            this.replyPriority = value;
            return this;
        }

        /**
         * @param value Whether to measure the heap retained at the end of the
         * measurement window, with the load still running (forces two
         * garbage collections).
         * @return This builder.
         */
        public Builder measureRetainedHeap(final boolean value) {
            this.measureRetainedHeap = value;
            return this;
        }

        public Scenario build() {
            if (flows.isEmpty()) {
                throw new IllegalArgumentException("Scenario " + name + " has no flows");
            }
            final Set<String> names = new HashSet<String>();
            for (final FlowSpec flow : flows) {
                if (!names.add(flow.name())) {
                    throw new IllegalArgumentException("Duplicate flow " + flow.name());
                }
            }
            if (flows.size() > Payload.MAX_FLOWS) {
                throw new IllegalArgumentException("At most " + Payload.MAX_FLOWS + " flows");
            }
            return new Scenario(this);
        }

        private static int positive(final long value, final String what) {
            if (value < 1 || value > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("The number of " + what + " must be positive");
            }
            return (int) value;
        }
    }
}
