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

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.OperatingSystemMXBean;
import java.lang.management.ThreadMXBean;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Measures what a measurement window cost the JVM: CPU time, memory allocated,
 * garbage collections, threads and heap. All nodes run in the measuring JVM, so
 * the figures cover both ends of the links, and the harness itself.
 *
 * <p>
 * CPU time and allocation come from HotSpot's extensions of the management
 * interfaces; on a JVM without them they are reported as unavailable.
 * Allocation is summed over threads alive at the end of the window, so memory
 * allocated by a thread that ended during the window is not counted.
 */
final class CostMeter {

    private final OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
    private final ThreadMXBean threads = ManagementFactory.getThreadMXBean();
    private final MemoryMXBean memory = ManagementFactory.getMemoryMXBean();

    private long cpuStart;
    private long gcCountStart;
    private long gcTimeStart;
    private int threadsStart;
    private long heapStart;
    private Map<Long, Long> allocatedStart;
    private long wallStart;
    private volatile long heapPeak;
    private volatile boolean sampling;
    private Thread sampler;

    void start() {
        threads.resetPeakThreadCount();
        threadsStart = threads.getThreadCount();
        gcCountStart = gcCount();
        gcTimeStart = gcTime();
        allocatedStart = allocatedByThread();
        heapStart = memory.getHeapMemoryUsage().getUsed();
        heapPeak = heapStart;
        sampling = true;
        sampler = new Thread(this::sampleHeap, "cost-meter-heap");
        sampler.setDaemon(true);
        sampler.start();
        cpuStart = processCpu();
        wallStart = System.nanoTime();
    }

    /**
     * @param messages The frames delivered in the window, both directions.
     * @return The window's costs, for reports.
     */
    Map<String, Object> stop(final long messages) {
        final long wall = System.nanoTime() - wallStart;
        final long cpu = processCpu();
        sampling = false;
        try {
            sampler.join(1000);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        final Map<Long, Long> allocatedEnd = allocatedByThread();
        final Map<String, Object> map = new LinkedHashMap<String, Object>();
        map.put("cpus", Runtime.getRuntime().availableProcessors());
        map.put("messagesDelivered", messages);
        if (cpu >= 0 && cpuStart >= 0) {
            final double cpuMillis = (cpu - cpuStart) / 1e6;
            map.put("cpuMillis", FlowRecorder.round(cpuMillis));
            map.put("cpuCoresBusy", FlowRecorder.round((cpu - cpuStart) / (double) wall));
            if (messages > 0) {
                map.put("cpuMicrosPerMessage", FlowRecorder.round(cpuMillis * 1000 / messages));
            }
        }
        if (allocatedStart != null && allocatedEnd != null) {
            long allocated = 0;
            for (final Map.Entry<Long, Long> entry : allocatedEnd.entrySet()) {
                final Long before = allocatedStart.get(entry.getKey());
                allocated += entry.getValue() - ((before != null) ? before : 0);
            }
            map.put("allocatedMB", FlowRecorder.round(allocated / 1e6));
            if (messages > 0) {
                map.put("allocatedBytesPerMessage", FlowRecorder.round((double) allocated / messages));
            }
        }
        map.put("gcCount", gcCount() - gcCountStart);
        map.put("gcMillis", gcTime() - gcTimeStart);
        map.put("threadsBefore", threadsStart);
        map.put("threadsPeak", threads.getPeakThreadCount());
        map.put("heapUsedStartMB", FlowRecorder.round(heapStart / 1e6));
        map.put("heapUsedPeakMB", FlowRecorder.round(heapPeak / 1e6));
        return map;
    }

    /**
     * @return The heap in use after a full collection, in bytes: the memory
     * the running system actually holds.
     */
    long retainedHeap() {
        System.gc();
        System.gc();
        return memory.getHeapMemoryUsage().getUsed();
    }

    private void sampleHeap() {
        while (sampling) {
            final long used = memory.getHeapMemoryUsage().getUsed();
            if (used > heapPeak) {
                heapPeak = used;
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException ex) {
                return;
            }
        }
    }

    private long processCpu() {
        if (os instanceof com.sun.management.OperatingSystemMXBean) {
            return ((com.sun.management.OperatingSystemMXBean) os).getProcessCpuTime();
        }
        return -1;
    }

    private Map<Long, Long> allocatedByThread() {
        if (!(threads instanceof com.sun.management.ThreadMXBean)) {
            return null;
        }
        final com.sun.management.ThreadMXBean hotspot = (com.sun.management.ThreadMXBean) threads;
        if (!hotspot.isThreadAllocatedMemorySupported() || !hotspot.isThreadAllocatedMemoryEnabled()) {
            return null;
        }
        final long[] ids = threads.getAllThreadIds();
        final long[] bytes = hotspot.getThreadAllocatedBytes(ids);
        final Map<Long, Long> map = new HashMap<Long, Long>();
        for (int i = 0; i < ids.length; i++) {
            if (bytes[i] >= 0) {
                map.put(ids[i], bytes[i]);
            }
        }
        return map;
    }

    private static long gcCount() {
        long total = 0;
        for (final GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            total += Math.max(0, gc.getCollectionCount());
        }
        return total;
    }

    private static long gcTime() {
        long total = 0;
        for (final GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            total += Math.max(0, gc.getCollectionTime());
        }
        return total;
    }
}
