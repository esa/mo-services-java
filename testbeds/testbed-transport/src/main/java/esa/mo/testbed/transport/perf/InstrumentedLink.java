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

import esa.mo.testbed.transport.adapter.TransportAdapter;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.LongAdder;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.chain.Link;

/**
 * Sits between a chain and the transport's link: records when each message's
 * write starts and ends, and counts the frames and bytes put on the link.
 */
final class InstrumentedLink implements Link {

    /**
     * Frame and byte counters shared by every instrumented link of a run.
     */
    static final class Wire {

        final LongAdder frames = new LongAdder();
        final LongAdder frameBytes = new LongAdder();
        final LongAdder payloadBytes = new LongAdder();
    }

    private final Link inner;
    private final TransportAdapter adapter;
    private final StepTimes steps;
    private final Wire wire;
    private final Recorders recorders;

    InstrumentedLink(final Link inner, final TransportAdapter adapter, final StepTimes steps,
            final Wire wire, final Recorders recorders) {
        this.inner = inner;
        this.adapter = adapter;
        this.steps = steps;
        this.wire = wire;
        this.recorders = recorders;
    }

    @Override
    public void send(final ByteBuffer frame) throws MALException {
        final int frameBytes = frame.remaining();
        final ByteBuffer payloadBytes = adapter.payload(frame);
        final Payload payload = Payload.decode(payloadBytes);
        StepTimes.Entry entry = null;
        if (payload != null && payload.kind == Payload.MESSAGE) {
            entry = steps.get(payload.key());
        }
        final long start = System.nanoTime();
        if (entry != null) {
            entry.writeStart = start;
        }
        inner.send(frame);
        final long end = System.nanoTime();
        if (entry != null) {
            entry.writeEnd = end;
        }
        if (payload != null) {
            recorders.sendCall(payload, end - start);
        }
        wire.frames.increment();
        wire.frameBytes.add(frameBytes);
        wire.payloadBytes.add(payloadBytes.remaining());
    }

    @Override
    public URI remote() {
        return inner.remote();
    }

    @Override
    public void close() {
        inner.close();
    }
}
