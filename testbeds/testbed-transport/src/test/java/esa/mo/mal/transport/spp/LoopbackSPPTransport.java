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

import esa.mo.mal.impl.transport.ChainTransport;
import java.nio.ByteBuffer;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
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
final class LoopbackSPPTransport implements SPPLinkLayer {

    private static final Map<Integer, LoopbackSPPTransport> BY_APID = new ConcurrentHashMap<>();

    private final int qualifier;
    private final int apid;
    private final AtomicInteger packetsSent = new AtomicInteger();
    private final Link inboundLink;
    private volatile Consumer<byte[]> link = LoopbackSPPTransport::deliverToDestination;
    private volatile InboundSink sink;
    private final ChainTransport transport;

    LoopbackSPPTransport(final SPPConfiguration configuration, final int qualifier,
            final int apid, final Map<String, String> properties) throws MALException {
        this.qualifier = qualifier;
        this.apid = apid;
        this.inboundLink = new PacketLink(new URI("loopback:" + apid));
        this.transport = new ChainTransport("malspp",
                new SPPBinding(configuration, new SPPURIRepresentationSimple(),
                        new SPPSourceSequenceCounterSimple(), ":", '/', '@', false, properties, this),
                properties);
    }

    void init() throws MALException {
        transport.init();
        BY_APID.put(apid, this);
    }

    void close() throws MALException {
        BY_APID.remove(apid, this);
        transport.close();
    }

    MALEndpoint createEndpoint(final String localName, final Map qosProperties,
            final NamedValueList supplements) throws MALException {
        return transport.createEndpoint(localName, qosProperties, supplements);
    }

    long resultTimeoutMillis() {
        return ((SPPBinding) transport.getBinding()).resultTimeoutMillis();
    }

    /**
     * @return The MAL transport.
     */
    ChainTransport chainTransport() {
        return transport;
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
     * Delivers a packet to the transport of its destination APID: the APID of
     * a telecommand, and for telemetry the destination APID, in the secondary
     * header of CCSDS 524.1-B-1, or of the To field, in that of CCSDS
     * 524.1-W-2.
     */
    static void deliverToDestination(final byte[] packet) {
        final boolean isTC = (packet[0] & 0x10) != 0;
        final int primaryApid = ByteBuffer.wrap(packet).getShort(0) & 0x7FF;
        final int destinationApid;
        try {
            destinationApid = isTC ? primaryApid : telemetryDestination(packet);
        } catch (MALException ex) {
            throw new IllegalStateException("Undecodable packet header", ex);
        }
        final LoopbackSPPTransport destination = BY_APID.get(destinationApid);
        if (destination != null && destination.sink != null) {
            destination.sink.onFrame(destination.inboundLink, ByteBuffer.wrap(packet));
        }
    }

    private static int telemetryDestination(final byte[] packet) throws MALException {
        if (SPPMessageHeader.versionOf(packet) == SPPMessageHeader.VERSION_524_1_B_1) {
            return ByteBuffer.wrap(packet).getShort(14) & 0x7FF;
        }
        // Any transport decodes the header: they share the header encoding.
        final Iterator<LoopbackSPPTransport> transports = BY_APID.values().iterator();
        if (!transports.hasNext()) {
            throw new MALException("No transport to decode the packet");
        }
        final LoopbackSPPTransport any = transports.next();
        final SPPMessageHeader header = ((SPPBinding) any.transport.getBinding())
                .decodeHeader(any.qualifier, ByteBuffer.wrap(packet).getShort(0) & 0x7FF, packet);
        return new SPPURIRepresentationSimple().getApid(header.getTo());
    }

    @Override
    public LinkDriver createLinkDriver() {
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
    public int apidQualifierOf(final Link source, final int configured) {
        return qualifier;
    }

    @Override
    public String routingName(final String standard) {
        // The binding names an endpoint "<qualifier>/<apid>/<subId>"; the
        // qualifier is this transport's address, so the routing name is the rest.
        return standard.substring(standard.indexOf('/') + 1);
    }

    @Override
    public String routingPart(final String uriValue, final String standard) {
        final String afterProtocol = uriValue.substring(uriValue.indexOf(':') + 1);
        return afterProtocol.substring(afterProtocol.indexOf('/') + 1);
    }

    @Override
    public String address() {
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
            for (final ByteBuffer buffer : SPPBinding.packets(frame)) {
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
