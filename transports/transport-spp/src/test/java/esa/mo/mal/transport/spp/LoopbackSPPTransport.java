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

import esa.mo.mal.transport.gen.GENMessage;
import esa.mo.mal.transport.gen.PacketToString;
import esa.mo.mal.transport.gen.receivers.IncomingMessageHolder;
import esa.mo.mal.transport.gen.sending.MessageSender;
import esa.mo.mal.transport.gen.sending.OutgoingMessageHolder;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;

/**
 * A concrete SPP transport for tests: packets go in memory to the transport
 * of the destination APID, through a hook that may drop, reorder or
 * duplicate them. URIs are {@code malspp:<qualifier>/<apid>/<subId>}.
 */
final class LoopbackSPPTransport extends SPPBaseTransport<byte[]> {

    private static final Map<Integer, LoopbackSPPTransport> BY_APID = new ConcurrentHashMap<>();

    private final int qualifier;
    private final int apid;
    private final AtomicInteger packetsSent = new AtomicInteger();
    private volatile Consumer<byte[]> link = LoopbackSPPTransport::deliverToDestination;

    LoopbackSPPTransport(final SPPConfiguration configuration, final int qualifier,
            final int apid, final Map<String, String> properties) throws MALException {
        super(configuration, new SPPURIRepresentationSimple(), new SPPSourceSequenceCounterSimple(),
                "malspp", ":", '/', '@', false, null, properties);
        this.qualifier = qualifier;
        this.apid = apid;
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
        if (destination != null) {
            destination.receivePacket(packet);
        }
    }

    private void receivePacket(final byte[] packet) {
        try {
            final GENMessage msg = decodeMessage(packet);
            if (msg != null) {
                receiveIncomingMessage(new IncomingMessageHolder(msg, new PacketToString(packet)));
            }
        } catch (MALException ex) {
            throw new IllegalStateException("Could not decode a packet", ex);
        }
    }

    @Override
    public GENMessage decodeMessage(final byte[] packet) throws MALException {
        final int sequenceFlags = (packet[2] & 0xC0) >> 6;
        final int primaryApid = ByteBuffer.wrap(packet).getShort(0) & 0x7FF;
        return internalCreateMessage(qualifier, primaryApid, sequenceFlags, packet);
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

    @Override
    protected MessageSender createMessageSender(final MALMessageHeader msgHeader,
            final String remoteRootURI) {
        return new MessageSender<List<ByteBuffer>>() {
            @Override
            public void sendEncodedMessage(final OutgoingMessageHolder<List<ByteBuffer>> holder)
                    throws IOException {
                for (final ByteBuffer buffer : holder.getEncodedMessage()) {
                    final byte[] packet = new byte[buffer.remaining()];
                    buffer.duplicate().get(packet);
                    packetsSent.incrementAndGet();
                    link.accept(packet);
                }
            }

            @Override
            public void close() {
            }
        };
    }

    /**
     * @return The URI of an endpoint of this transport with the given sub-id.
     */
    Identifier uri(final int subId) {
        return new Identifier("malspp:" + qualifier + "/" + apid + "/" + subId);
    }
}
