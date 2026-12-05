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

import esa.mo.mal.impl.transport.chain.Chain;
import esa.mo.testbed.transport.adapter.TransportAdapter;
import esa.mo.testbed.transport.emulation.EmulatedAdapter;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.Priority;

/**
 * Runs one {@link Scenario} over one transport and returns its results.
 *
 * <p>
 * Node 0 (the client) sends every flow to node 1 (the server), or, for publish
 * flows, to each subscriber node. The server replies as the flow's pattern
 * requires: on the link the message arrived on if the transport's links are
 * {@code DUPLEX}, otherwise through a link of its own back to the client. Every
 * node runs in this JVM, so one clock times every step.
 */
public final class ScenarioRunner {

    private static final Logger LOGGER = Logger.getLogger(ScenarioRunner.class.getName());
    private static final long START_DELAY_NANOS = TimeUnit.MILLISECONDS.toNanos(100);

    private final TransportAdapter base;
    private final Path profileDirectory;

    /**
     * @param adapter The transport to measure.
     * @param profileDirectory Where to write profiling recordings; null to run
     * without profiling.
     */
    public ScenarioRunner(final TransportAdapter adapter, final Path profileDirectory) {
        this.base = adapter;
        this.profileDirectory = profileDirectory;
    }

    /**
     * @param scenario The scenario to run.
     * @return The results, for reports (see {@link Results}).
     * @throws Exception If the nodes cannot be set up.
     */
    public Map<String, Object> run(final Scenario scenario) throws Exception {
        return new Run(scenario).execute();
    }

    /**
     * The state of one run.
     */
    private final class Run implements HarnessNode.Handler {

        private final Scenario scenario;
        private final TransportAdapter adapter;
        private final StepTimes steps = new StepTimes();
        private final InstrumentedLink.Wire wire = new InstrumentedLink.Wire();
        private final Recorders recorders;
        private final List<HarnessNode> nodes = new ArrayList<HarnessNode>();
        private final Map<Long, CountDownLatch> waiters = new ConcurrentHashMap<Long, CountDownLatch>();
        private final AtomicLong[] sequences;
        private final ExecutorService responder;
        private HarnessNode client;
        private HarnessNode server;
        private Chain[] connections;
        private Chain[] subscriberChains;

        Run(final Scenario scenario) {
            this.scenario = scenario;
            this.adapter = scenario.conditions().isNone() ? base
                    : new EmulatedAdapter(base, scenario.conditions());
            this.recorders = new Recorders(scenario.flows(), steps,
                    scenario.publishes() ? scenario.subscribers() : 0);
            this.sequences = new AtomicLong[scenario.flows().size()];
            for (int i = 0; i < sequences.length; i++) {
                sequences[i] = new AtomicLong();
            }
            this.responder = Executors.newFixedThreadPool(scenario.responderThreads(), r -> {
                final Thread thread = new Thread(r, "harness-responder");
                thread.setDaemon(true);
                return thread;
            });
        }

        Map<String, Object> execute() throws Exception {
            try {
                setUp();
                return measure();
            } finally {
                tearDown();
            }
        }

        private void setUp() throws Exception {
            client = openNode();
            server = openNode();
            connections = new Chain[scenario.connections()];
            for (int c = 0; c < connections.length; c++) {
                connections[c] = client.connect(server.address());
            }
            if (scenario.publishes()) {
                subscriberChains = new Chain[scenario.subscribers()];
                for (int s = 0; s < subscriberChains.length; s++) {
                    subscriberChains[s] = client.connect(openNode().address());
                }
            }
        }

        private HarnessNode openNode() throws Exception {
            final HarnessNode node = new HarnessNode(nodes.size(), adapter, scenario, steps, wire,
                    recorders, this);
            nodes.add(node);
            node.open();
            return node;
        }

        private Map<String, Object> measure() throws Exception {
            final CostMeter cost = new CostMeter();
            final long retainedBefore = scenario.measureRetainedHeap() ? cost.retainedHeap() : 0;
            final long start = System.nanoTime() + START_DELAY_NANOS;
            final long windowStart = start + TimeUnit.MILLISECONDS.toNanos(scenario.warmupMillis());
            final long windowEnd = windowStart + TimeUnit.MILLISECONDS.toNanos(scenario.measureMillis());
            recorders.window(windowStart, windowEnd);

            final List<Thread> senders = new ArrayList<Thread>();
            for (int f = 0; f < scenario.flows().size(); f++) {
                final FlowSpec flow = scenario.flows().get(f);
                for (int t = 0; t < flow.threads(); t++) {
                    final int flowIndex = f;
                    final int thread = t;
                    final Thread sender = new Thread(() -> sendLoop(flowIndex, thread, start, windowEnd),
                            "harness-sender-" + flow.name() + "-" + t);
                    sender.setDaemon(true);
                    senders.add(sender);
                    sender.start();
                }
            }

            waitUntil(windowStart);
            final Map<String, Double> metricsBefore = adapter.metrics();
            final long framesBefore = wire.frames.sum();
            final long frameBytesBefore = wire.frameBytes.sum();
            final long payloadBytesBefore = wire.payloadBytes.sum();
            final long deliveriesBefore = recorders.deliveries.sum();
            final JfrProfiler profiler = (profileDirectory != null) ? new JfrProfiler() : null;
            if (profiler != null) {
                profiler.start();
            }
            cost.start();

            waitUntil(windowEnd);
            final Map<String, Object> costs = cost.stop(recorders.deliveries.sum() - deliveriesBefore);
            final long frames = wire.frames.sum() - framesBefore;
            final long frameBytes = wire.frameBytes.sum() - frameBytesBefore;
            final long payloadBytes = wire.payloadBytes.sum() - payloadBytesBefore;
            final Map<String, Double> metricsAfter = adapter.metrics();
            Map<String, Object> profile = null;
            if (profiler != null) {
                profile = profiler.stop(profileDirectory.resolve(
                        Reports.fileName(base.name() + "-" + scenario.name()) + ".jfr"));
            }
            if (scenario.measureRetainedHeap()) {
                final long retained = cost.retainedHeap();
                costs.put("retainedHeapGrowthMB", FlowRecorder.round((retained - retainedBefore) / 1e6));
            }

            for (final Thread sender : senders) {
                sender.join(scenario.drainMillis() + TimeUnit.MILLISECONDS.toMillis(5000));
            }
            final long drainDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(scenario.drainMillis());
            while (recorders.outstanding() > 0 && System.nanoTime() < drainDeadline) {
                Thread.sleep(10);
            }
            final boolean drained = recorders.outstanding() <= 0;

            final double seconds = scenario.measureMillis() / 1000.0;
            final Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("name", scenario.name());
            result.put("description", scenario.description());
            result.put("transport", adapter.name());
            result.put("conditions", scenario.conditions().isNone() ? "none"
                    : scenario.conditions().toMap());
            final List<String> caps = new ArrayList<String>();
            for (final Capability capability : client.capabilities().asSet()) {
                caps.add(capability.name());
            }
            result.put("capabilities", caps);
            result.put("parameters", scenario.toMap());
            final List<Object> flows = new ArrayList<Object>();
            for (final FlowRecorder flow : recorders.all()) {
                flows.add(flow.toMap(seconds));
            }
            result.put("flows", flows);
            final Map<String, Object> wireMap = new LinkedHashMap<String, Object>();
            wireMap.put("frames", frames);
            wireMap.put("frameMB", FlowRecorder.round(frameBytes / 1e6));
            wireMap.put("framesPerSecond", FlowRecorder.round(frames / seconds));
            wireMap.put("frameMBPerSecond", FlowRecorder.round(frameBytes / seconds / 1e6));
            if (frames > 0) {
                wireMap.put("framingBytesPerFrame",
                        FlowRecorder.round((double) (frameBytes - payloadBytes) / frames));
                wireMap.put("payloadSharePercent",
                        FlowRecorder.round(100.0 * payloadBytes / Math.max(1, frameBytes)));
            }
            result.put("wire", wireMap);
            result.put("cost", costs);
            final Map<String, Object> transportMetrics = new LinkedHashMap<String, Object>();
            for (final Map.Entry<String, Double> entry : metricsAfter.entrySet()) {
                final Double before = metricsBefore.get(entry.getKey());
                transportMetrics.put(entry.getKey(),
                        FlowRecorder.round(entry.getValue() - ((before != null) ? before : 0)));
            }
            result.put("transportMetrics", transportMetrics);
            long linksLost = 0;
            for (final HarnessNode node : nodes) {
                linksLost += node.linksLost();
            }
            result.put("linksLost", linksLost);
            result.put("drained", drained);
            if (profile != null) {
                result.put("profile", profile);
            }
            return result;
        }

        private void tearDown() {
            responder.shutdownNow();
            for (final HarnessNode node : nodes) {
                try {
                    node.close();
                } catch (RuntimeException ex) {
                    LOGGER.log(Level.FINE, "Error closing a node", ex);
                }
            }
            for (final CountDownLatch latch : waiters.values()) {
                latch.countDown();
            }
            waiters.clear();
            steps.clear();
            recorders.clear();
        }

        // ------------------------------------------------------------ sending

        private void sendLoop(final int flowIndex, final int thread, final long start, final long end) {
            final FlowSpec flow = scenario.flows().get(flowIndex);
            final Chain chain = connections[thread % connections.length];
            final double period = flow.openLoop() ? 1e9 / flow.ratePerSecond() : 0;
            waitUntil(start);
            long i = 0;
            while (!Thread.currentThread().isInterrupted()) {
                final long intended;
                if (flow.openLoop()) {
                    intended = start + (long) ((i * flow.threads() + thread) * period);
                    if (intended >= end) {
                        return;
                    }
                    waitUntil(intended);
                } else {
                    intended = System.nanoTime();
                    if (intended >= end) {
                        return;
                    }
                }
                i++;
                final CountDownLatch done = send(flowIndex, flow, intended, chain);
                if (done != null) {
                    try {
                        done.await(scenario.drainMillis(), TimeUnit.MILLISECONDS);
                    } catch (InterruptedException ex) {
                        return;
                    }
                }
            }
        }

        /**
         * Sends one message of a flow to its target(s).
         *
         * @return For a closed-loop flow with replies, released when the last
         * reply arrives (or the exchange fails); otherwise null.
         */
        private CountDownLatch send(final int flowIndex, final FlowSpec flow, final long intended,
                final Chain chain) {
            final FlowRecorder recorder = recorders.flow(flowIndex);
            final long sequence = sequences[flowIndex].getAndIncrement();
            final int replies = flow.replies();
            final int replyPriority = (scenario.replyPriority() == Scenario.ReplyPriority.SAME_AS_REQUEST)
                    ? flow.priority().getValue() : Priority.NORMAL.getValue();
            final boolean publish = flow.pattern() == Pattern.PUBLISH;
            final int targets = publish ? subscriberChains.length : 1;
            CountDownLatch done = null;
            if (!flow.openLoop() && replies > 0) {
                done = new CountDownLatch(1);
                waiters.put(Payload.key(flowIndex, sequence, 0), done);
            }
            for (int target = 0; target < targets; target++) {
                final Chain via = publish ? subscriberChains[target] : chain;
                final Payload payload = new Payload(flowIndex, Payload.MESSAGE, replyPriority, sequence,
                        intended, target, replies, flow.replyBytes(), client.index);
                final ByteBuffer frame = adapter.frame(payload.encode(flow.sizeBytes()));
                if (recorders.inWindow(intended)) {
                    recorder.sent.increment();
                }
                recorder.expectedDeliveries.increment();
                recorder.expectedReplies.add(replies);
                final long key = payload.key();
                final StepTimes.Entry entry = steps.start(key, System.nanoTime());
                try {
                    final CompletableFuture<Void> written = transmit(via, frame, flow.priority());
                    entry.admitted = System.nanoTime();
                    written.whenComplete((ok, failure) -> {
                        if (failure != null) {
                            recorder.writeFailures.increment();
                            abandon(recorder, key, replies, flowIndex, sequence);
                        }
                    });
                } catch (MALException | RuntimeException ex) {
                    recorder.sendFailures.increment();
                    abandon(recorder, key, replies, flowIndex, sequence);
                }
            }
            return done;
        }

        /**
         * A message that will never arrive: stop waiting for it.
         */
        private void abandon(final FlowRecorder recorder, final long key, final int replies,
                final int flowIndex, final long sequence) {
            steps.remove(key);
            recorder.expectedDeliveries.decrement();
            recorder.expectedReplies.add(-replies);
            final CountDownLatch done = waiters.remove(Payload.key(flowIndex, sequence, 0));
            if (done != null) {
                done.countDown();
            }
        }

        private CompletableFuture<Void> transmit(final Chain chain, final ByteBuffer frame,
                final UOctet priority) throws MALException {
            final Exchange exchange = chain.outbound(null, null);
            Priority.write(exchange.supplements(), priority);
            exchange.setBytes(frame);
            return chain.send(exchange, scenario.admissionTimeoutMillis());
        }

        /**
         * An exchange whose replies will not all arrive: stop waiting for it.
         */
        private void release(final Payload message) {
            final CountDownLatch done = waiters.remove(message.exchangeKey());
            if (done != null) {
                done.countDown();
            }
        }

        // ---------------------------------------------------------- receiving

        @Override
        public void delivered(final HarnessNode node, final Link link, final ByteBuffer bytes,
                final long now) {
            final Payload payload = Payload.decode(bytes);
            if (payload == null || payload.flow >= sequences.length) {
                return;
            }
            if (payload.kind == Payload.MESSAGE) {
                recorders.messageDelivered(payload, now);
                if (payload.replies > 0) {
                    respond(node, link, payload);
                }
            } else if (recorders.replyDelivered(payload, now)) {
                final CountDownLatch done = waiters.remove(payload.exchangeKey());
                if (done != null) {
                    done.countDown();
                }
            }
        }

        /**
         * Sends a message's replies, in order, from the responder pool (as a
         * provider replies from its own threads, not the receiving thread).
         */
        private void respond(final HarnessNode node, final Link link, final Payload message) {
            final FlowRecorder recorder = recorders.flow(message.flow);
            try {
                responder.execute(() -> {
                    int sent = 0;
                    try {
                        final Chain chain = node.capabilities().has(Capability.DUPLEX)
                                ? node.chainOf(link)
                                : node.chainBackTo(message.origin, nodes.get(message.origin).address());
                        final UOctet priority = new UOctet((short) message.replyPriority);
                        for (int i = 0; i < message.replies; i++) {
                            final Payload reply = new Payload(message.flow, Payload.REPLY, 0,
                                    message.sequence, message.intended, i, message.replies, 0, node.index);
                            final CompletableFuture<Void> written = transmit(chain,
                                    adapter.frame(reply.encode(message.replyBytes)), priority);
                            sent++;
                            written.whenComplete((ok, failure) -> {
                                if (failure != null) {
                                    recorder.replyFailures.increment();
                                    recorder.expectedReplies.decrement();
                                    release(message);
                                }
                            });
                        }
                    } catch (MALException | RuntimeException ex) {
                        recorder.replyFailures.increment();
                        recorder.expectedReplies.add(-(message.replies - sent));
                        release(message);
                    }
                });
            } catch (RejectedExecutionException ex) {
                // The run is over.
            }
        }
    }

    /**
     * Waits until the given time: parks, then spins for the last 100 µs, so
     * messages leave close to their intended time without a thread spinning
     * through the whole interval.
     */
    private static void waitUntil(final long deadline) {
        long remaining;
        while ((remaining = deadline - System.nanoTime()) > 0) {
            if (remaining > 200_000) {
                LockSupport.parkNanos(remaining - 100_000);
            } else {
                Thread.onSpinWait();
            }
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
        }
    }
}
