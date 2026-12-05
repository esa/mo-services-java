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
package esa.mo.testbed.transport;

import esa.mo.testbed.transport.adapter.LoopbackAdapter;
import esa.mo.testbed.transport.emulation.LinkConditions;
import esa.mo.testbed.transport.perf.FlowSpec;
import esa.mo.testbed.transport.perf.Pattern;
import esa.mo.testbed.transport.perf.Results;
import esa.mo.testbed.transport.perf.Scenario;
import esa.mo.testbed.transport.perf.ScenarioRunner;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * The harness measures what is there: over the in-memory loopback, with known
 * emulated conditions, the measured lag, round trip and throughput match the
 * conditions, and every message is accounted for.
 */
public class HarnessAccuracyTest {

    private final ScenarioRunner runner = new ScenarioRunner(new LoopbackAdapter(), null);

    private static void within(final String what, final double value, final double low, final double high) {
        assertTrue(what + " = " + value + ", expected " + low + ".." + high, value >= low && value <= high);
    }

    @Test(timeout = 60000)
    public void lagAndRoundTripMatchTheLinkDelay() throws Exception {
        final Map<String, Object> result = runner.run(Scenario.builder("delay")
                .conditions(LinkConditions.builder().delay(30, TimeUnit.MILLISECONDS).build())
                .warmupMillis(300).measureMillis(2000)
                .flow(FlowSpec.builder("send").size(100).rate(50).build())
                .flow(FlowSpec.builder("request").pattern(Pattern.REQUEST).size(100).rate(50).build())
                .build());
        final Object send = Results.flow(result, "send");
        within("send lag p50 (µs)", Results.number(send, "latency.lag.p50Micros"), 30_000, 36_000);
        within("send wire p50 (µs)", Results.number(send, "steps.wire.p50Micros"), 29_500, 35_000);
        final Object request = Results.flow(result, "request");
        within("request round trip p50 (µs)", Results.number(request, "latency.roundTrip.p50Micros"),
                60_000, 70_000);
        assertEquals(Results.number(send, "sent"), Results.number(send, "delivered"), 0);
        assertEquals(Results.number(request, "sent"), Results.number(request, "exchangesCompleted"), 0);
        assertEquals(0, Results.number(send, "undelivered"), 0);
        assertEquals(Boolean.TRUE, Results.get(result, "drained"));
        within("messages sent at 50/s for 2 s", Results.number(send, "sent"), 99, 101);
    }

    @Test(timeout = 60000)
    public void throughputMatchesTheLineRate() throws Exception {
        // 8 Mbit/s: 1 MB/s of frames.
        final Map<String, Object> result = runner.run(Scenario.builder("bandwidth")
                .conditions(LinkConditions.builder().bandwidth(8_000_000).build())
                .warmupMillis(500).measureMillis(3000)
                .flow(FlowSpec.builder("send").size(10_000).build())
                .build());
        within("frame MB/s", Results.number(result, "wire.frameMBPerSecond"), 0.9, 1.1);
        within("payload MB/s", Results.number(Results.flow(result, "send"), "payloadMBPerSecond"), 0.85, 1.1);
    }

    @Test(timeout = 60000)
    public void everyPatternIsAccountedFor() throws Exception {
        final Map<String, Object> result = runner.run(Scenario.builder("patterns").subscribers(4)
                .warmupMillis(200).measureMillis(1000)
                .flow(FlowSpec.builder("submit").pattern(Pattern.SUBMIT).rate(100).build())
                .flow(FlowSpec.builder("invoke").pattern(Pattern.INVOKE).rate(100).build())
                .flow(FlowSpec.builder("progress").pattern(Pattern.PROGRESS).progressUpdates(4).rate(100).build())
                .flow(FlowSpec.builder("publish").pattern(Pattern.PUBLISH).rate(100).build())
                .flow(FlowSpec.builder("closed-request").pattern(Pattern.REQUEST).threads(2).build())
                .build());
        for (final String name : new String[]{"submit", "invoke", "progress", "closed-request"}) {
            final Object flow = Results.flow(result, name);
            assertEquals(name + " exchanges", Results.number(flow, "sent"),
                    Results.number(flow, "exchangesCompleted"), 0);
            assertEquals(name + " replies undelivered", 0, Results.number(flow, "repliesUndelivered"), 0);
            assertTrue(name + " first reply before round trip",
                    Results.number(flow, "latency.firstReply.p50Micros")
                    <= Results.number(flow, "latency.roundTrip.p50Micros"));
        }
        final Object publish = Results.flow(result, "publish");
        // A publish is counted once per subscriber it is sent to.
        within("publish messages, 100/s to 4 subscribers", Results.number(publish, "sent"), 396, 404);
        assertEquals("every subscriber received every publish", Results.number(publish, "sent"),
                Results.number(publish, "delivered"), 0);
        assertTrue("publish spread measured", Results.get(publish, "latency.publishSpread") != null);
        assertEquals(Boolean.TRUE, Results.get(result, "drained"));
        assertTrue("closed-loop requests ran", Results.number(Results.flow(result, "closed-request"), "sent") > 100);
    }

    @Test(timeout = 60000)
    public void lossIsReportedAsUndelivered() throws Exception {
        final Map<String, Object> result = runner.run(Scenario.builder("loss").drainMillis(500)
                .conditions(LinkConditions.builder().loss(0.1).seed(5).build())
                .warmupMillis(200).measureMillis(2000)
                .flow(FlowSpec.builder("send").size(100).rate(500).build())
                .build());
        final Object send = Results.flow(result, "send");
        final double delivered = Results.number(send, "delivered") / Results.number(send, "sent");
        within("delivered share", delivered, 0.86, 0.94);
        assertTrue(Results.number(send, "undelivered") > 0);
        assertEquals(Boolean.FALSE, Results.get(result, "drained"));
        assertTrue(Results.number(result, "transportMetrics.emulator.framesDropped") > 0);
    }
}
