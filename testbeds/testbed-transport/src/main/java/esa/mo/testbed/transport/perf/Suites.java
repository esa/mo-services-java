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

import esa.mo.testbed.transport.emulation.LinkConditions;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.transport.chain.Priority;

/**
 * The scenario sets the harness runs. They are generic: every transport runs
 * the same scenarios, so reports compare.
 *
 * <ul>
 * <li><b>smoke</b>: a few short scenarios for every build: throughput, a request
 * round trip, priority under congestion, and back-pressure.</li>
 * <li><b>full</b>: the characterization: throughput by message size, latency
 * at a fixed rate, every interaction pattern, publish fan-out, priority under
 * congestion (on requests, on the reply path with and without replies keeping
 * their request's priority, and behind large frames), a lossy link, back-pressure, large messages, many
 * connections, and scaling sweeps over threads and connections.</li>
 * </ul>
 *
 * <p>
 * Durations are multiplied by {@value #SCALE_PROPERTY} (default 1). The large
 * message size is {@value #LARGE_PROPERTY} bytes (default 64 MiB).
 */
public final class Suites {

    public static final String SMOKE = "smoke";
    public static final String FULL = "full";
    public static final String SCALE_PROPERTY = "testbed.transport.durationScale";
    public static final String LARGE_PROPERTY = "testbed.transport.largeMessageBytes";

    private Suites() {
    }

    /**
     * @param suite {@link #SMOKE} or {@link #FULL}.
     * @return The suite's scenarios.
     */
    public static List<Scenario> scenarios(final String suite) {
        switch (suite) {
            case SMOKE:
                return smoke();
            case FULL:
                return full();
            default:
                throw new IllegalArgumentException("Unknown suite '" + suite + "': use smoke or full");
        }
    }

    /**
     * @param suite {@link #SMOKE} or {@link #FULL}.
     * @return The suite's scaling sweeps.
     */
    public static List<Sweep> sweeps(final String suite) {
        if (!FULL.equals(suite)) {
            return Collections.emptyList();
        }
        final List<Sweep> sweeps = new ArrayList<Sweep>();
        sweeps.add(new Sweep("threads-send-1KiB",
                "Closed-loop 1 KiB sends from a growing number of threads over one link.",
                "threads", new int[]{1, 2, 4, 8, 16},
                n -> timed(Scenario.builder("threads-send-1KiB-" + n), 1000, 3000)
                        .flow(FlowSpec.builder("send").size(1024).threads(n).build()).build(),
                "send"));
        sweeps.add(new Sweep("connections-request",
                "Closed-loop requests, one thread per link, over a growing number of links.",
                "connections", new int[]{1, 2, 4, 8, 16, 32},
                n -> timed(Scenario.builder("connections-request-" + n), 1000, 3000).connections(n)
                        .flow(FlowSpec.builder("request").pattern(Pattern.REQUEST).size(256)
                                .replySize(256).threads(n).build()).build(),
                "request"));
        return sweeps;
    }

    private static List<Scenario> smoke() {
        final List<Scenario> list = new ArrayList<Scenario>();
        list.add(timed(Scenario.builder("throughput-1KiB"), 500, 1500)
                .description("Closed-loop one-way 1 KiB messages from two threads.")
                .flow(FlowSpec.builder("send").size(1024).threads(2).build()).build());
        list.add(timed(Scenario.builder("request-reply"), 500, 1500)
                .description("Closed-loop requests with 256-byte responses from two threads.")
                .flow(FlowSpec.builder("request").pattern(Pattern.REQUEST).size(256).replySize(256)
                        .threads(2).build()).build());
        list.add(priorityUnderCongestion("priority-under-congestion", 1000, 3000,
                LinkConditions.builder().bandwidth(20_000_000).delay(1, TimeUnit.MILLISECONDS).build(),
                256 * 1024, Pattern.SEND, 20, Scenario.ReplyPriority.NORMAL,
                Priority.NORMAL, Priority.HIGH, Priority.CONTROL));
        list.add(backPressure(500, 2000, 64 * 1024, 10_000_000));
        return list;
    }

    private static List<Scenario> full() {
        final List<Scenario> list = new ArrayList<Scenario>();
        final int[] sizes = {100, 10 * 1024, 1024 * 1024};
        final String[] labels = {"100B", "10KiB", "1MiB"};
        for (int i = 0; i < sizes.length; i++) {
            list.add(timed(Scenario.builder("throughput-" + labels[i]), 2000, 10000)
                    .description("Closed-loop one-way messages of " + labels[i] + " from four threads.")
                    .flow(FlowSpec.builder("send").size(sizes[i]).threads(4).build()).build());
        }
        list.add(timed(Scenario.builder("latency-request-1000-per-second"), 2000, 10000)
                .description("Requests at a fixed 1,000 per second (256-byte request and response): "
                        + "latency without saturation.")
                .flow(FlowSpec.builder("request").pattern(Pattern.REQUEST).size(256).replySize(256)
                        .rate(1000).threads(2).build()).build());
        list.add(timed(Scenario.builder("interaction-patterns"), 2000, 10000)
                .description("Submit, invoke and progress (5 updates) exchanges of 1 KiB at 200 per second "
                        + "each, sharing one link.")
                .flow(FlowSpec.builder("submit").pattern(Pattern.SUBMIT).size(1024).rate(200).build())
                .flow(FlowSpec.builder("invoke").pattern(Pattern.INVOKE).size(1024).replySize(1024)
                        .rate(200).build())
                .flow(FlowSpec.builder("progress").pattern(Pattern.PROGRESS).size(1024).replySize(1024)
                        .progressUpdates(5).rate(200).build())
                .build());
        list.add(timed(Scenario.builder("publish-fan-out"), 2000, 10000).subscribers(8)
                .description("1 KiB publishes at 500 per second to 8 subscriber nodes.")
                .flow(FlowSpec.builder("publish").pattern(Pattern.PUBLISH).size(1024).rate(500).build())
                .build());
        final LinkConditions slow = LinkConditions.builder().bandwidth(2_000_000)
                .delay(20, TimeUnit.MILLISECONDS).build();
        list.add(priorityUnderCongestion("priority-under-congestion", 2000, 10000, slow, 64 * 1024,
                Pattern.REQUEST, 5, Scenario.ReplyPriority.NORMAL,
                Priority.LOW, Priority.NORMAL, Priority.HIGH, Priority.CONTROL));
        list.add(replyPathCongestion("reply-path-congestion", slow, Scenario.ReplyPriority.NORMAL));
        list.add(replyPathCongestion("reply-path-congestion-replies-keep-priority", slow,
                Scenario.ReplyPriority.SAME_AS_REQUEST));
        list.add(priorityUnderCongestion("priority-behind-large-frames", 2000, 10000,
                LinkConditions.builder().bandwidth(10_000_000).delay(20, TimeUnit.MILLISECONDS).build(),
                1024 * 1024, Pattern.SEND, 5, Scenario.ReplyPriority.NORMAL,
                Priority.HIGH, Priority.CONTROL));
        list.add(timed(Scenario.builder("lossy-link"), 2000, 10000).drainMillis(3000)
                .description("A link losing 1% of frames (50 Mbit/s, 20 ms delay).")
                .conditions(LinkConditions.builder().bandwidth(50_000_000).delay(20, TimeUnit.MILLISECONDS)
                        .loss(0.01).build())
                .flow(FlowSpec.builder("send").size(1024).rate(500).build())
                .flow(FlowSpec.builder("request").pattern(Pattern.REQUEST).size(1024).rate(100).build())
                .build());
        list.add(backPressure(2000, 10000, 256 * 1024, 10_000_000));
        final int large = Integer.getInteger(LARGE_PROPERTY, 64 << 20);
        list.add(timed(Scenario.builder("large-messages"), 2000, 10000).measureRetainedHeap(true)
                .description("Closed-loop one-way messages of " + MarkdownReport.bytes(large)
                        + " from one thread.")
                .flow(FlowSpec.builder("send").size(large).build()).build());
        list.add(timed(Scenario.builder("many-connections"), 2000, 10000).connections(32)
                .description("Closed-loop requests over 32 links, one thread each.")
                .flow(FlowSpec.builder("request").pattern(Pattern.REQUEST).size(256).replySize(256)
                        .threads(32).build()).build());
        return list;
    }

    /**
     * Bulk traffic keeps the link's queue full while small probes at several
     * priorities measure how long each priority waits.
     */
    private static Scenario priorityUnderCongestion(final String name, final long warmup,
            final long measure, final LinkConditions conditions, final int bulkBytes,
            final Pattern probePattern, final double probeRate, final Scenario.ReplyPriority replies,
            final UOctet... probes) {
        final Scenario.Builder builder = timed(Scenario.builder(name), warmup, measure)
                .description("Bulk " + MarkdownReport.bytes(bulkBytes) + " messages at NORMAL priority "
                        + "keep the link (" + conditions + ") saturated; " + probePattern.name().toLowerCase()
                        + " probes of 200 bytes at " + MarkdownReport.decimal(probeRate)
                        + " per second per priority measure how long each priority waits. Replies are "
                        + (replies == Scenario.ReplyPriority.NORMAL ? "sent at NORMAL priority."
                        : "sent at their request's priority."))
                .conditions(conditions).replyPriority(replies)
                .flow(FlowSpec.builder("bulk").size(bulkBytes).build());
        for (final UOctet priority : probes) {
            builder.flow(FlowSpec.builder("probe-" + FlowSpec.priorityName(priority).toLowerCase())
                    .pattern(probePattern).priority(priority).size(200).replySize(200).rate(probeRate)
                    .build());
        }
        return builder.build();
    }

    /**
     * Bulk responses keep the server-to-client direction saturated, so the
     * probes' replies compete with them: shows what replies keeping their
     * request's priority would change.
     */
    private static Scenario replyPathCongestion(final String name, final LinkConditions conditions,
            final Scenario.ReplyPriority replies) {
        final Scenario.Builder builder = timed(Scenario.builder(name), 2000, 10000)
                .description("Bulk requests of 200 bytes with 64.0 KiB responses at NORMAL priority keep "
                        + "the reply direction of the link (" + conditions + ") saturated; request "
                        + "probes of 200 bytes at 5 per second per priority measure the round trip. "
                        + "Replies are " + (replies == Scenario.ReplyPriority.NORMAL
                        ? "sent at NORMAL priority (as the MAL does today)."
                        : "sent at their request's priority."))
                .conditions(conditions).replyPriority(replies)
                .flow(FlowSpec.builder("bulk").pattern(Pattern.REQUEST).size(200).replySize(64 * 1024)
                        .threads(16).build());
        for (final UOctet priority : new UOctet[]{Priority.NORMAL, Priority.HIGH, Priority.CONTROL}) {
            builder.flow(FlowSpec.builder("probe-" + FlowSpec.priorityName(priority).toLowerCase())
                    .pattern(Pattern.REQUEST).priority(priority).size(200).replySize(200).rate(5).build());
        }
        return builder.build();
    }

    private static Scenario backPressure(final long warmup, final long measure, final int size,
            final long bandwidth) {
        final LinkConditions conditions = LinkConditions.builder().bandwidth(bandwidth).build();
        return timed(Scenario.builder("back-pressure"), warmup, measure).measureRetainedHeap(true)
                .description("Four threads send " + MarkdownReport.bytes(size) + " messages as fast as "
                        + "they can into a " + conditions + " link: the heap retained under load shows "
                        + "whether the outgoing queue stays bounded.")
                .conditions(conditions)
                .flow(FlowSpec.builder("bulk").size(size).threads(4).build()).build();
    }

    private static Scenario.Builder timed(final Scenario.Builder builder, final long warmup,
            final long measure) {
        final double scale = Double.parseDouble(System.getProperty(SCALE_PROPERTY, "1"));
        return builder.warmupMillis(Math.round(warmup * scale))
                .measureMillis(Math.max(100, Math.round(measure * scale)));
    }
}
