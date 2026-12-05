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

import esa.mo.testbed.transport.adapter.Adapters;
import esa.mo.testbed.transport.adapter.TransportAdapter;
import esa.mo.testbed.transport.perf.PerformanceSuite;
import esa.mo.testbed.transport.perf.Reports;
import esa.mo.testbed.transport.perf.Results;
import esa.mo.testbed.transport.perf.Suites;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Runs the smoke suite over each transport, writes its report to
 * {@code target/transport-performance/}, and checks properties that must hold
 * on any machine. Absolute speeds are not checked: they depend on the machine.
 *
 * <ul>
 * <li>Every scenario ran: messages flowed, nothing failed or went missing.</li>
 * <li>Under congestion, a HIGH or CONTROL message is delivered sooner (lag
 * and time queued, 99th percentile) than a NORMAL one typically is (median):
 * the egress serves priorities in order, and bulk traffic filling the NORMAL
 * class does not hold back the admission of higher classes.</li>
 * <li>Senders flooding a slow link do not make the heap grow beyond the bounded
 * queues: back-pressure works.</li>
 * </ul>
 *
 * The transports are set with {@code -Dtestbed.transport.adapters=...}
 * (default loopback, tcp, rmi, zmtp).
 */
@RunWith(Parameterized.class)
public class PerformanceSmokeTest {

    /**
     * Heap growth allowed under back-pressure: a few bounded queues of 64 KiB
     * frames, with ample margin.
     */
    private static final double RETAINED_HEAP_LIMIT_MB = 64;

    private final TransportAdapter adapter;

    public PerformanceSmokeTest(final String name, final TransportAdapter adapter) {
        this.adapter = adapter;
    }

    @Parameterized.Parameters(name = "{0}")
    public static Collection<Object[]> adapters() {
        final List<Object[]> list = new ArrayList<Object[]>();
        for (final TransportAdapter a : Adapters.list(
                System.getProperty("testbed.transport.adapters", "loopback,tcp,rmi,zmtp"))) {
            list.add(new Object[]{a.name(), a});
        }
        return list;
    }

    @Test(timeout = 300000)
    public void smokeSuite() throws Exception {
        final Map<String, Object> report = PerformanceSuite.run(adapter, Suites.SMOKE, null);
        final Path written = Reports.write(report, Paths.get("target", "transport-performance"));
        System.out.println("Report: " + written.toAbsolutePath());

        for (final Object scenario : Results.list(report, "scenarios")) {
            final String name = String.valueOf(Results.get(scenario, "name"));
            assertEquals(name + ": every message arrived", Boolean.TRUE, Results.get(scenario, "drained"));
            assertEquals(name + ": links lost", 0, Results.number(scenario, "linksLost"), 0);
            for (final Object flow : Results.list(scenario, "flows")) {
                final String flowName = name + "/" + Results.get(flow, "name");
                assertTrue(flowName + ": nothing delivered", Results.number(flow, "delivered") > 0);
                for (final String failure : new String[]{"sendFailures", "writeFailures", "undelivered"}) {
                    assertEquals(flowName + ": " + failure, 0, Results.number(flow, failure), 0);
                }
            }
        }

        final Object priority = Results.scenario(report, "priority-under-congestion");
        assertNotNull(priority);
        final Object normal = Results.flow(priority, "probe-normal");
        for (final String probe : new String[]{"probe-high", "probe-control"}) {
            for (final String measure : new String[]{"latency.lag", "steps.queue"}) {
                final double p99 = Results.number(Results.flow(priority, probe), measure + ".p99Micros");
                final double median = Results.number(normal, measure + ".p50Micros");
                assertTrue(probe + " " + measure + " p99 " + p99 + " µs is not below probe-normal's "
                        + "median " + median + " µs under congestion", p99 < median);
            }
        }

        final double retained = Results.number(Results.scenario(report, "back-pressure"),
                "cost.retainedHeapGrowthMB");
        assertTrue("heap retained under back-pressure grew by " + retained + " MB",
                retained < RETAINED_HEAP_LIMIT_MB);
    }
}
