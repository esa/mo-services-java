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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import org.HdrHistogram.ConcurrentHistogram;
import org.HdrHistogram.Histogram;

/**
 * The measurements of one flow: latency distributions and counters. Thread
 * safe; recorded from senders, the egress writer and the receiving threads.
 */
final class FlowRecorder {

    private static final long LOWEST_NANOS = 1000;
    private static final long HIGHEST_NANOS = TimeUnit.HOURS.toNanos(1);

    final FlowSpec spec;

    /** Intended send to delivery at the receiving node. */
    final Histogram lag = histogram();
    /** Intended send to the first reply's delivery at the sender. */
    final Histogram firstReply = histogram();
    /** Intended send to the last reply's delivery at the sender. */
    final Histogram roundTrip = histogram();
    /** First to last subscriber delivery of one publish. */
    final Histogram publishSpread = histogram();
    /** Intended send time to the send call: the sender running behind schedule. */
    final Histogram behind = histogram();
    /** Send call to admission: waiting for egress capacity. */
    final Histogram admission = histogram();
    /** Admission to write start: queued behind other frames. */
    final Histogram queue = histogram();
    /** Write start to arrival at the receiving node: the link. */
    final Histogram wire = histogram();
    /** Arrival to delivery: the receiving chain. */
    final Histogram receive = histogram();
    /** Duration of the link's send call. */
    final Histogram sendCall = histogram();

    final LongAdder sent = new LongAdder();
    final LongAdder delivered = new LongAdder();
    final LongAdder exchangesCompleted = new LongAdder();
    final LongAdder sendFailures = new LongAdder();
    final LongAdder writeFailures = new LongAdder();
    final LongAdder replyFailures = new LongAdder();

    final LongAdder expectedDeliveries = new LongAdder();
    final LongAdder actualDeliveries = new LongAdder();
    final LongAdder expectedReplies = new LongAdder();
    final LongAdder actualReplies = new LongAdder();

    FlowRecorder(final FlowSpec spec) {
        this.spec = spec;
    }

    private static Histogram histogram() {
        return new ConcurrentHistogram(LOWEST_NANOS, HIGHEST_NANOS, 3);
    }

    static void record(final Histogram histogram, final long nanos) {
        histogram.recordValue(Math.min(Math.max(nanos, 0), HIGHEST_NANOS));
    }

    /**
     * @return Messages and replies not (yet) delivered.
     */
    long outstanding() {
        return (expectedDeliveries.sum() - actualDeliveries.sum())
                + (expectedReplies.sum() - actualReplies.sum());
    }

    /**
     * @param measureSeconds The length of the measurement window.
     * @return The flow's results, for reports.
     */
    Map<String, Object> toMap(final double measureSeconds) {
        final Map<String, Object> map = new LinkedHashMap<String, Object>(spec.toMap());
        final long sentCount = sent.sum();
        final long deliveredCount = delivered.sum();
        map.put("sent", sentCount);
        map.put("delivered", deliveredCount);
        map.put("deliveredPerSecond", round(deliveredCount / measureSeconds));
        map.put("payloadMBPerSecond",
                round(deliveredCount * (double) spec.sizeBytes() / measureSeconds / 1e6));
        if (spec.replies() > 0) {
            map.put("exchangesCompleted", exchangesCompleted.sum());
            map.put("exchangesPerSecond", round(exchangesCompleted.sum() / measureSeconds));
        }
        map.put("sendFailures", sendFailures.sum());
        map.put("writeFailures", writeFailures.sum());
        if (spec.replies() > 0) {
            map.put("replyFailures", replyFailures.sum());
        }
        final long lost = (expectedDeliveries.sum() - actualDeliveries.sum());
        final long repliesLost = (expectedReplies.sum() - actualReplies.sum());
        map.put("undelivered", lost);
        if (spec.replies() > 0) {
            map.put("repliesUndelivered", repliesLost);
        }
        final Map<String, Object> latency = new LinkedHashMap<String, Object>();
        put(latency, "lag", lag);
        put(latency, "firstReply", firstReply);
        put(latency, "roundTrip", roundTrip);
        put(latency, "publishSpread", publishSpread);
        map.put("latency", latency);
        final Map<String, Object> stepsMap = new LinkedHashMap<String, Object>();
        put(stepsMap, "behind", behind);
        put(stepsMap, "admission", admission);
        put(stepsMap, "queue", queue);
        put(stepsMap, "wire", wire);
        put(stepsMap, "receive", receive);
        put(stepsMap, "sendCall", sendCall);
        map.put("steps", stepsMap);
        return map;
    }

    private static void put(final Map<String, Object> map, final String name,
            final Histogram histogram) {
        if (histogram.getTotalCount() > 0) {
            map.put(name, summary(histogram));
        }
    }

    /**
     * @return A distribution's summary in microseconds.
     */
    static Map<String, Object> summary(final Histogram histogram) {
        final Map<String, Object> map = new LinkedHashMap<String, Object>();
        map.put("count", histogram.getTotalCount());
        map.put("minMicros", micros(histogram.getMinValue()));
        map.put("p50Micros", micros(histogram.getValueAtPercentile(50)));
        map.put("p90Micros", micros(histogram.getValueAtPercentile(90)));
        map.put("p99Micros", micros(histogram.getValueAtPercentile(99)));
        map.put("p999Micros", micros(histogram.getValueAtPercentile(99.9)));
        map.put("maxMicros", micros(histogram.getMaxValue()));
        map.put("meanMicros", round(histogram.getMean() / 1000.0));
        return map;
    }

    private static double micros(final long nanos) {
        return round(nanos / 1000.0);
    }

    static double round(final double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }
}
