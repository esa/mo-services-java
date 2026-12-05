/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO SPP Transport Framework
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
package esa.mo.mal.transport.spp;

import java.nio.ByteBuffer;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.InboundSink;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.LinkDriver;

/**
 * A concrete SPP transport for tests: packets go in memory to the transport
 * of the destination APID, through a hook that may drop, reorder or
 * duplicate them. URIs are {@code malspp:<qualifier>/<apid>/<subId>}.
 */
final class LoopbackSPPTransport extends SPPBaseTransport {

    private static final Map<Integer, LoopbackSPPTransport> BY_APID = new ConcurrentHashMap<>();

    private final int qualifier;
    private final int apid;
    private final AtomicInteger packetsSent = new AtomicInteger();
    private final Link inboundLink;
    private volatile Consumer<byte[]> link = LoopbackSPPTransport::deliverToDestination;
    private volatile InboundSink sink;

    LoopbackSPPTransport(final SPPConfiguration configuration, final int qualifier,
            final int apid, final Map<String, String> properties) throws MALException {
        super(configuration, new SPPURIRepresentationSimple(), new SPPSourceSequenceCounterSimple(),
                "malspp", ":", '/', '@', false, null, properties);
        this.qualifier = qualifier;
        this.apid = apid;
        this.inboundLink = new PacketLink(new URI("loopback:" + apid));
    }

    @Override
    public void init() throws MALException {
        super.init();
        BY_APID.put(apid, this);
    }

    @Override
    public void close() throws MALException {
        BY_APID.remove(apid, this);
        super.close();
    }

    /**
     * Replaces the link: each packet sent is given to the consumer, which may
     * pass it on with {@link #deliverToDestination}.
     */
    void setLink(final Consumer<byte[]> consumer) {
        this.link = consumer;
    }

    int packetsSent() {
        return packetsSent.get();
    }

    /**
     * Delivers a packet to the transport of its destination APID.
     */
    static void deliverToDestination(final byte[] packet) {
        final boolean isTC = (packet[0] & 0x10) != 0;
        final int primaryApid = ByteBuffer.wrap(packet).getShort(0) & 0x7FF;
        final int secondaryApid = ByteBuffer.wrap(packet).getShort(14) & 0x7FF;
        final LoopbackSPPTransport destination = BY_APID.get(isTC ? primaryApid : secondaryApid);
        if (destination != null && destination.sink != null) {
            destination.sink.onFrame(destination.inboundLink, ByteBuffer.wrap(packet));
        }
    }

    @Override
    protected LinkDriver createLinkDriver() {
        return new LinkDriver() {
            @Override
            public String protocol() {
                return "loopback";
            }

            @Override
            public CapabilitySet capabilities() {
                return CapabilitySet.of(Capability.FRAMED);
            }

            @Override
            public Link connect(final URI remote, final Map<String, ?> properties) {
                return new PacketLink(remote);
            }

            @Override
            public void listen(final InboundSink inboundSink) {
                sink = inboundSink;
            }

            @Override
            public void close() {
                sink = null;
            }
        };
    }

    @Override
    protected int apidQualifierOf(final Link source) {
        return qualifier;
    }

    @Override
    protected String getLocalName(final String localName, final Map properties) {
        // The base names an endpoint "<qualifier>/<apid>/<subId>"; the
        // qualifier is this transport's address, so the routing name is the rest.
        final String full = super.getLocalName(localName, properties);
        return full.substring(full.indexOf('/') + 1);
    }

    @Override
    public String getRoutingPart(final String uriValue) {
        final String afterProtocol = uriValue.substring(uriValue.indexOf(':') + 1);
        return afterProtocol.substring(afterProtocol.indexOf('/') + 1);
    }

    @Override
    protected String createTransportAddress() throws MALException {
        return Integer.toString(qualifier);
    }

    /**
     * @return The URI of an endpoint of this transport with the given sub-id.
     */
    Identifier uri(final int subId) {
        return new Identifier("malspp:" + qualifier + "/" + apid + "/" + subId);
    }

    /**
     * A link that hands each packet of a frame to the test's hook.
     */
    private final class PacketLink implements Link {

        private final URI remote;

        PacketLink(final URI remote) {
            this.remote = remote;
        }

        @Override
        public void send(final ByteBuffer frame) throws MALException {
            for (final ByteBuffer buffer : packets(frame)) {
                final byte[] packet = new byte[buffer.remaining()];
                buffer.duplicate().get(packet);
                packetsSent.incrementAndGet();
                link.accept(packet);
            }
        }

        @Override
        public URI remote() {
            return remote;
        }

        @Override
        public void close() {
            // nothing to release
        }
    }
}
