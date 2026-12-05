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
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.NamedValue;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.QoSLevel;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.chain.Attr;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.Priority;

/**
 * The framework's mutable {@link Exchange} implementation. A single instance is
 * threaded through the stages of one message, down on send and up on receive.
 *
 * <p>
 * On an inbound message the header is not yet known when the bytes arrive, so an
 * exchange minted for the inbound path carries a null header until the decode
 * stage attaches one with {@link #setHeader}; such an exchange is only exposed
 * to the MAL once fully decoded.
 *
 * <p>
 * Priority and orderSeq must live in the header's supplements, since that is
 * what is encoded on the wire, so {@link #supplements()} returns the header's
 * list once a header is attached and a local list only before that.
 *
 * <p>
 * Not thread-safe: an exchange is processed by one thread at a time, and every
 * hand-off between threads goes through an executor or a gate monitor, which
 * provides the happens-before edge.
 */
final class ExchangeImpl implements Exchange {

    private final CapabilitySet channelCapabilities;
    private final QoSLevel qos;
    private NamedValueList localSupplements;
    private final Link link;

    // The chain's own bookkeeping, kept in fields rather than the attribute
    // map so the common path allocates no map per message. Accessed only by
    // Chain, under the same one-thread-at-a-time discipline as the rest.
    long chainSequence = -1;
    int chainSlot = -1;
    CompletableFuture<Void> chainWritten;
    private MALMessageHeader header;
    private Object body;
    private ByteBuffer bytes;
    private Map<Attr<?>, Object> attributes;

    ExchangeImpl(final MALMessageHeader header, final CapabilitySet channelCapabilities,
            final QoSLevel qos, final NamedValueList supplements,
            final Object body, final ByteBuffer bytes) {
        this(null, header, channelCapabilities, qos, supplements, body, bytes);
    }

    ExchangeImpl(final Link link, final MALMessageHeader header,
            final CapabilitySet channelCapabilities, final QoSLevel qos,
            final NamedValueList supplements, final Object body, final ByteBuffer bytes) {
        this.link = link;
        this.header = header;
        this.channelCapabilities = channelCapabilities;
        this.qos = (qos != null) ? qos : QoSLevel.BESTEFFORT;
        this.localSupplements = supplements; // created on first use
        this.body = body;
        this.bytes = bytes;
    }

    @Override
    public MALMessageHeader header() {
        return header;
    }

    @Override
    public void setHeader(final MALMessageHeader header) {
        this.header = header;
        final NamedValueList target = (header != null) ? header.getSupplements() : null;
        if (target == null || localSupplements == null || target == localSupplements
                || localSupplements.isEmpty()) {
            return;
        }
        // Carry over anything written before the header was attached, without
        // overriding what the header already carries.
        for (final NamedValue entry : localSupplements) {
            if (entry != null && !containsKey(target, entry.getName())) {
                target.add(entry);
            }
        }
        localSupplements.clear();
    }

    private static boolean containsKey(final NamedValueList list, final Identifier key) {
        for (final NamedValue entry : list) {
            if (entry != null && key.equals(entry.getName())) {
                return true;
            }
        }
        return false;
    }

    @Override
    public Object body() {
        return body;
    }

    @Override
    public void setBody(final Object body) {
        this.body = body;
    }

    @Override
    public ByteBuffer bytes() {
        return bytes;
    }

    @Override
    public void setBytes(final ByteBuffer bytes) {
        this.bytes = bytes;
    }

    @Override
    public QoSLevel qos() {
        return qos;
    }

    @Override
    public UOctet priority() {
        return Priority.read(supplements());
    }

    @Override
    public NamedValueList supplements() {
        if (header != null && header.getSupplements() != null) {
            return header.getSupplements();
        }
        if (localSupplements == null) {
            localSupplements = new NamedValueList();
        }
        return localSupplements;
    }

    @Override
    public CapabilitySet channelCapabilities() {
        return channelCapabilities;
    }

    @Override
    public Link link() {
        return link;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T attr(final Attr<T> key) {
        if (attributes == null) {
            return null;
        }
        return (T) attributes.get(key);
    }

    @Override
    public <T> void setAttr(final Attr<T> key, final T value) {
        if (attributes == null) {
            attributes = new IdentityHashMap<Attr<?>, Object>();
        }
        if (value == null) {
            attributes.remove(key);
        } else {
            attributes.put(key, value);
        }
    }
}
