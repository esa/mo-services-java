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
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.InboundSink;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.LinkDriver;

/**
 * A loopback test double for a link that delivers everything but does
 * <em>not</em> preserve order (like UDP or a multi-path link): it collects sent
 * frames into windows and delivers each window shuffled, with a seeded random
 * source so tests are deterministic. It advertises {@code RELIABLE} but not
 * {@code ORDERED}.
 */
final class ShufflingLinkDriver implements LinkDriver {

    private final int window;
    private final Random random;
    private final List<ByteBuffer> pending = new ArrayList<ByteBuffer>();
    private final ExecutorService reader = Executors.newSingleThreadExecutor(r -> {
        final Thread t = new Thread(r, "shuffling-reader");
        t.setDaemon(true);
        return t;
    });
    private volatile InboundSink sink;
    private volatile Link link;

    ShufflingLinkDriver(final int window, final long seed) {
        this.window = window;
        this.random = new Random(seed);
    }

    @Override
    public String protocol() {
        return "shuffling";
    }

    @Override
    public CapabilitySet capabilities() {
        return CapabilitySet.of(Capability.RELIABLE, Capability.FRAMED, Capability.DUPLEX);
    }

    @Override
    public Link connect(final URI remote, final Map<String, ?> properties) throws MALException {
        final URI peer = (remote != null) ? remote : new URI("shuffling://local");
        link = new Link() {
            @Override
            public void send(final ByteBuffer frame) {
                synchronized (pending) {
                    pending.add(frame.duplicate());
                    if (pending.size() >= window) {
                        flushLocked();
                    }
                }
            }

            @Override
            public URI remote() {
                return peer;
            }

            @Override
            public void close() {
            }
        };
        return link;
    }

    @Override
    public void listen(final InboundSink sink) throws MALException {
        this.sink = sink;
    }

    @Override
    public void close() throws MALException {
        reader.shutdown();
    }

    /**
     * Delivers any frames still held in a partial window.
     */
    void flush() {
        synchronized (pending) {
            flushLocked();
        }
    }

    private void flushLocked() {
        Collections.shuffle(pending, random);
        final InboundSink current = sink;
        final Link source = link;
        for (final ByteBuffer frame : pending) {
            reader.execute(() -> current.onFrame(source, frame));
        }
        pending.clear();
    }
}
