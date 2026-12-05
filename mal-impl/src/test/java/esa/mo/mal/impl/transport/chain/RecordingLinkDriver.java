/* ----------------------------------------------------------------------------
 * Copyright (C) 2013      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO MAL Java Implementation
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
package esa.mo.mal.impl.transport.chain;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.InboundSink;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.LinkDriver;

/**
 * A send-only test double that records, in wire order, the Integer at the start
 * of each frame (as written by {@link IntCodecStage}). It can be slow (a fixed
 * delay per write, modelling a constrained link such as a CAN bus) and/or gated
 * (every write blocks until {@link #release} is counted down).
 */
final class RecordingLinkDriver implements LinkDriver {

    final List<Integer> sent = Collections.synchronizedList(new ArrayList<Integer>());
    final CountDownLatch release;
    private final long delayMillis;

    RecordingLinkDriver(final long delayMillis, final boolean gated) {
        this.delayMillis = delayMillis;
        this.release = new CountDownLatch(gated ? 1 : 0);
    }

    @Override
    public String protocol() {
        return "recording";
    }

    @Override
    public CapabilitySet capabilities() {
        return CapabilitySet.of(Capability.ORDERED, Capability.RELIABLE, Capability.FRAMED,
                Capability.DUPLEX);
    }

    @Override
    public Link connect(final URI remote, final Map<String, ?> properties) throws MALException {
        final URI peer = new URI("recording://peer");
        return new Link() {
            @Override
            public void send(final ByteBuffer frame) throws MALException {
                try {
                    release.await();
                    if (delayMillis > 0) {
                        Thread.sleep(delayMillis);
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new MALException("interrupted", ex);
                }
                sent.add(Integer.valueOf(frame.getInt(0)));
            }

            @Override
            public URI remote() {
                return peer;
            }

            @Override
            public void close() {
            }
        };
    }

    @Override
    public void listen(final InboundSink sink) {
        // Send-only.
    }

    @Override
    public void close() {
    }
}
