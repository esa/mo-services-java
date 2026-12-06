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
import java.nio.charset.Charset;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.Attribute;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.NamedValue;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.ConcurrencyClass;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Inbound;
import org.ccsds.moims.mo.mal.transport.chain.OrderSeq;
import org.ccsds.moims.mo.mal.transport.chain.Outbound;
import org.ccsds.moims.mo.mal.transport.chain.Priority;
import org.ccsds.moims.mo.mal.transport.chain.Stage;

/**
 * A STATELESS test codec that round-trips what the chain stages need from the
 * header — the flow fields, and the {@code orderSeq} and priority supplements —
 * plus an Integer body. It stands in for the real MAL encoding, so that stages
 * above it (the {@link OrderingStage}) see a decoded header on the way up.
 */
final class HeaderCodecStage implements Stage {

    private static final Charset UTF8 = Charset.forName("UTF-8");

    @Override
    public ConcurrencyClass concurrency() {
        return ConcurrencyClass.STATELESS;
    }

    @Override
    public CapabilitySet requires() {
        return CapabilitySet.of(Capability.FRAMED);
    }

    @Override
    public CapabilitySet provides() {
        return CapabilitySet.EMPTY;
    }

    @Override
    public void outbound(final Exchange exchange, final Outbound next) throws MALException {
        final MALMessageHeader h = exchange.header();
        final byte[] from = h.getFrom().getValue().getBytes(UTF8);
        final byte[] to = h.getTo().getValue().getBytes(UTF8);
        final UShort seq = OrderSeq.read(exchange.supplements());
        final UOctet priority = explicitPriority(exchange.supplements());

        final ByteBuffer b = ByteBuffer.allocate(64 + from.length + to.length);
        b.putInt(h.getServiceArea().getValue());
        b.putInt(h.getService().getValue());
        b.putInt(h.getOperation().getValue());
        b.putInt(from.length).put(from);
        b.putInt(to.length).put(to);
        b.put((byte) (seq != null ? 1 : 0)).putInt(seq != null ? seq.getValue() : 0);
        b.put((byte) (priority != null ? 1 : 0)).putShort(priority != null ? priority.getValue() : 0);
        b.putInt((Integer) exchange.body());
        b.flip();
        exchange.setBytes(b);
        exchange.setBody(null);
        next.forward(exchange);
    }

    @Override
    public void inbound(final Exchange exchange, final Inbound next) throws MALException {
        final ByteBuffer b = exchange.bytes();
        final int area = b.getInt();
        final int service = b.getInt();
        final int operation = b.getInt();
        final String from = readString(b);
        final String to = readString(b);
        final boolean hasSeq = b.get() == 1;
        final int seq = b.getInt();
        final boolean hasPriority = b.get() == 1;
        final short priority = b.getShort();
        final int body = b.getInt();

        final NamedValueList supplements = new NamedValueList();
        if (hasSeq) {
            OrderSeq.write(supplements, new UShort(seq));
        }
        if (hasPriority) {
            Priority.write(supplements, new UOctet(priority));
        }
        exchange.setHeader(new MALMessageHeader(new Identifier(from), null, new Identifier(to),
                null, null, null, null, new UShort(area), new UShort(service),
                new UShort(operation), null, null, supplements));
        exchange.setBody(Integer.valueOf(body));
        exchange.setBytes(null);
        next.deliver(exchange);
    }

    private static String readString(final ByteBuffer b) {
        final byte[] raw = new byte[b.getInt()];
        b.get(raw);
        return new String(raw, UTF8);
    }

    private static UOctet explicitPriority(final NamedValueList supplements) {
        for (final NamedValue entry : supplements) {
            if (entry != null && Priority.KEY.equals(entry.getName())) {
                final Attribute value = entry.getValue();
                return (value instanceof UOctet) ? (UOctet) value : null;
            }
        }
        return null;
    }
}
