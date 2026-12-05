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
import esa.mo.testbed.transport.perf.Suites;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;
import org.junit.Test;

/**
 * Writes the full performance report for each transport, on demand:
 *
 * <pre>
 * mvn test -Pperformance
 *     [-Dtestbed.transport.adapters=tcp,rmi,com.example.MyAdapter]
 *     [-Dtestbed.transport.label=my-branch]
 *     [-Dtestbed.transport.profile=false]
 *     [-Dtestbed.transport.durationScale=0.5]
 *     [-Dtestbed.transport.largeMessageBytes=1073741824 -Dtestbed.transport.argLine=-Xmx8g]
 * </pre>
 *
 * Reports and profiling recordings go to {@code target/transport-performance/}.
 * Nothing is asserted: the report is the result.
 */
public class FullPerformanceReport {

    @Test
    public void writeReports() throws Exception {
        final Path directory = Paths.get("target", "transport-performance");
        final boolean profile = !"false".equalsIgnoreCase(System.getProperty("testbed.transport.profile"));
        for (final TransportAdapter adapter : Adapters.list(
                System.getProperty("testbed.transport.adapters", "tcp,rmi,zmtp"))) {
            final Map<String, Object> report = PerformanceSuite.run(adapter, Suites.FULL,
                    profile ? directory : null);
            System.out.println("Report: " + Reports.write(report, directory).toAbsolutePath());
        }
    }
}
