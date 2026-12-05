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

import esa.mo.testbed.transport.perf.ReportComparison;
import esa.mo.testbed.transport.perf.Reports;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.Test;

/**
 * Compares two reports, on demand:
 *
 * <pre>
 * mvn test -Pcompare -Dtestbed.transport.baseline=a.json -Dtestbed.transport.candidate=b.json
 *     [-Dtestbed.transport.thresholdPercent=10]
 * </pre>
 *
 * The comparison is printed and written next to the candidate report, ending
 * in {@code -comparison.md}.
 */
public class CompareReports {

    @Test
    public void compare() throws Exception {
        final String baseline = System.getProperty("testbed.transport.baseline");
        final String candidate = System.getProperty("testbed.transport.candidate");
        if (baseline == null || candidate == null) {
            throw new IllegalArgumentException("Set -Dtestbed.transport.baseline=<report.json> and "
                    + "-Dtestbed.transport.candidate=<report.json>");
        }
        final double threshold = Double.parseDouble(System.getProperty("testbed.transport.thresholdPercent",
                String.valueOf(ReportComparison.DEFAULT_THRESHOLD_PERCENT)));
        final Path candidateFile = Paths.get(candidate);
        final String markdown = ReportComparison.render(Reports.read(Paths.get(baseline)),
                Reports.read(candidateFile), threshold);
        final Path out = candidateFile.resolveSibling(
                candidateFile.getFileName().toString().replaceAll("\\.json$", "") + "-comparison.md");
        Files.write(out, markdown.getBytes(StandardCharsets.UTF_8));
        System.out.println(markdown);
        System.out.println("Comparison: " + out.toAbsolutePath());
    }
}
