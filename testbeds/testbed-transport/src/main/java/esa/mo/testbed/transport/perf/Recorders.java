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

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * The recorders of a run's flows, and the rules for what counts: only messages
 * whose intended send time falls in the measurement window are measured.
 * Delivery counters for draining count every message.
 */
final class Recorders {

    private final FlowRecorder[] flows;
    private final StepTimes steps;
    private final int subscribers;
    private final ConcurrentHashMap<Long, long[]> publishes = new ConcurrentHashMap<Long, long[]>();
    private volatile long windowStart = Long.MAX_VALUE;
    private volatile long windowEnd = Long.MAX_VALUE;

    /** Frames delivered anywhere (messages and replies), for the cost per message. */
    final LongAdder deliveries = new LongAdder();

    Recorders(final List<FlowSpec> specs, final StepTimes steps, final int subscribers) {
        this.flows = new FlowRecorder[specs.size()];
        for (int i = 0; i < flows.length; i++) {
            flows[i] = new FlowRecorder(specs.get(i));
        }
        this.steps = steps;
        this.subscribers = subscribers;
    }

    void window(final long start, final long end) {
        this.windowStart = start;
        this.windowEnd = end;
    }

    boolean inWindow(final long intended) {
        return intended >= windowStart && intended < windowEnd;
    }

    FlowRecorder flow(final int index) {
        return flows[index];
    }

    FlowRecorder[] all() {
        return flows;
    }

    long outstanding() {
        long total = 0;
        for (final FlowRecorder flow : flows) {
            total += flow.outstanding();
        }
        return total;
    }

    /**
     * The link's send call for a frame of the run took the given time.
     */
    void sendCall(final Payload payload, final long nanos) {
        if (payload.kind == Payload.MESSAGE && payload.flow < flows.length
                && inWindow(payload.intended)) {
            FlowRecorder.record(flows[payload.flow].sendCall, nanos);
        }
    }

    /**
     * A message arrived at its receiving node (before the receiving chain).
     */
    void arrived(final Payload payload, final long now) {
        if (payload.kind == Payload.MESSAGE) {
            final StepTimes.Entry entry = steps.get(payload.key());
            if (entry != null) {
                entry.arrived = now;
            }
        }
    }

    /**
     * A message was delivered at its receiving node.
     */
    void messageDelivered(final Payload payload, final long now) {
        deliveries.increment();
        final FlowRecorder flow = flows[payload.flow];
        flow.actualDeliveries.increment();
        final StepTimes.Entry entry = steps.remove(payload.key());
        if (!inWindow(payload.intended)) {
            return;
        }
        flow.delivered.increment();
        FlowRecorder.record(flow.lag, now - payload.intended);
        if (entry != null) {
            final long admitted = entry.admitted;
            final long writeStart = entry.writeStart;
            final long arrived = entry.arrived;
            FlowRecorder.record(flow.behind, entry.callStart - payload.intended);
            if (admitted > 0) {
                FlowRecorder.record(flow.admission, admitted - entry.callStart);
            }
            if (admitted > 0 && writeStart > 0) {
                FlowRecorder.record(flow.queue, writeStart - admitted);
            }
            if (writeStart > 0 && arrived > 0) {
                FlowRecorder.record(flow.wire, arrived - writeStart);
            }
            if (arrived > 0) {
                FlowRecorder.record(flow.receive, now - arrived);
            }
        }
        if (flow.spec.pattern() == Pattern.PUBLISH) {
            publishDelivered(flow, payload, now);
        }
    }

    private void publishDelivered(final FlowRecorder flow, final Payload payload, final long now) {
        final long key = payload.exchangeKey();
        final long[] track = publishes.computeIfAbsent(key, k -> new long[]{0, now, now});
        boolean complete;
        synchronized (track) {
            track[0]++;
            track[1] = Math.min(track[1], now);
            track[2] = Math.max(track[2], now);
            complete = track[0] == subscribers;
        }
        if (complete) {
            publishes.remove(key);
            FlowRecorder.record(flow.publishSpread, track[2] - track[1]);
        }
    }

    /**
     * A reply was delivered back at the sending node.
     *
     * @return True if it was the exchange's last reply.
     */
    boolean replyDelivered(final Payload reply, final long now) {
        deliveries.increment();
        final FlowRecorder flow = flows[reply.flow];
        flow.actualReplies.increment();
        final boolean last = reply.index == reply.replies - 1;
        if (inWindow(reply.intended)) {
            if (reply.index == 0) {
                FlowRecorder.record(flow.firstReply, now - reply.intended);
            }
            if (last) {
                FlowRecorder.record(flow.roundTrip, now - reply.intended);
                flow.exchangesCompleted.increment();
            }
        }
        return last;
    }

    void clear() {
        publishes.clear();
    }
}
