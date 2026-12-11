/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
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
package esa.mo.testbed.transport.emulation;

import java.nio.ByteBuffer;
import java.util.EnumSet;
import java.util.Map;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.InboundSink;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.LinkDriver;

/**
 * A link driver between a transport and another link driver that applies
 * {@link LinkFaults} to the frames sent over its links: a frame is dropped,
 * sent twice or held back behind the next one, and the link can be taken
 * down. Under one end of an exchange (a consumer or a provider), it emulates
 * the faults of that end's sending direction; received frames pass unchanged.
 *
 * <p>
 * {@link EmulatedAdapter} emulates the rate, delay and random faults of a link
 * for the performance harness; this driver applies faults on command, so that
 * a test drops a given frame.
 *
 * <p>
 * The capabilities are the wrapped driver's, without {@code RELIABLE} and
 * {@code ORDERED}, which the faults remove.
 */
public final class FaultInjectingDriver implements LinkDriver {

    private final LinkDriver inner;
    private final LinkFaults faults;

    /**
     * @param inner The driver whose links carry the frames.
     * @param faults The faults applied to the frames sent.
     */
    public FaultInjectingDriver(final LinkDriver inner, final LinkFaults faults) {
        if (inner == null || faults == null) {
            throw new IllegalArgumentException("inner and faults must not be null");
        }
        this.inner = inner;
        this.faults = faults;
    }

    /**
     * @return The faults applied.
     */
    public LinkFaults faults() {
        return faults;
    }

    @Override
    public String protocol() {
        return inner.protocol();
    }

    @Override
    public CapabilitySet capabilities() {
        final EnumSet<Capability> set = EnumSet.noneOf(Capability.class);
        set.addAll(inner.capabilities().asSet());
        set.remove(Capability.RELIABLE);
        set.remove(Capability.ORDERED);
        return CapabilitySet.of(set.toArray(new Capability[0]));
    }

    @Override
    public Link connect(final URI remote, final Map<String, ?> properties) throws MALException {
        return new FaultyLink(inner.connect(remote, properties));
    }

    @Override
    public void listen(final InboundSink sink) throws MALException {
        inner.listen(sink);
    }

    @Override
    public void close() throws MALException {
        inner.close();
    }

    /**
     * A link that applies the faults to the frames it sends.
     */
    private final class FaultyLink implements Link {

        private final Link link;
        private ByteBuffer held;

        FaultyLink(final Link link) {
            this.link = link;
        }

        @Override
        public synchronized void send(final ByteBuffer frame) throws MALException {
            switch (faults.next()) {
                case DROP:
                    break;
                case DUPLICATE:
                    link.send(frame.duplicate());
                    link.send(frame.duplicate());
                    break;
                case HOLD:
                    if (held != null) {
                        link.send(held);
                    }
                    held = copy(frame);
                    return;
                default:
                    link.send(frame);
                    break;
            }
            if (held != null) {
                final ByteBuffer late = held;
                held = null;
                link.send(late);
            }
        }

        @Override
        public URI remote() {
            return link.remote();
        }

        @Override
        public void close() {
            link.close();
        }

        @Override
        public boolean isClosed() {
            return link.isClosed();
        }

        private ByteBuffer copy(final ByteBuffer frame) {
            final ByteBuffer copy = ByteBuffer.allocate(frame.remaining());
            copy.put(frame.duplicate());
            copy.flip();
            return copy;
        }
    }
}
