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
package esa.mo.mal.impl.transport.chain;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.Priority;
import org.junit.Test;

/**
 * A link receives, with each frame, the exchange it encodes, so that a link
 * whose protocol carries metadata outside the bytes can read it; a link that
 * implements only the frame send keeps working.
 */
public class LinkExchangeTest {

    private static final CapabilitySet CAPABILITIES = CapabilitySet.of(Capability.ORDERED,
            Capability.RELIABLE);

    /**
     * Records the header and body of every exchange it is given.
     */
    private static final class MetadataLink implements Link {

        final List<MALMessageHeader> headers = new CopyOnWriteArrayList<>();
        final List<Object> bodies = new CopyOnWriteArrayList<>();

        @Override
        public void send(final ByteBuffer frame) throws MALException {
            throw new AssertionError("the frame-only send must not be used");
        }

        @Override
        public void send(final ByteBuffer frame, final Exchange exchange) {
            headers.add(exchange.header());
            bodies.add(exchange.body());
        }

        @Override
        public URI remote() {
            return new URI("test://peer");
        }

        @Override
        public void close() {
        }
    }

    /**
     * Implements only the frame send.
     */
    private static final class BytesLink implements Link {

        final List<Integer> sizes = new CopyOnWriteArrayList<>();

        @Override
        public void send(final ByteBuffer frame) {
            sizes.add(frame.remaining());
        }

        @Override
        public URI remote() {
            return new URI("test://peer");
        }

        @Override
        public void close() {
        }
    }

    private static MALMessageHeader header(final long transactionId) {
        final NamedValueList supplements = new NamedValueList();
        Priority.write(supplements, Priority.HIGH);
        return new MALMessageHeader(null, null, null, null, null, null, transactionId,
                null, null, null, null, false, supplements);
    }

    @Test(timeout = 30000)
    public void theLinkReceivesTheExchangeOfEachFrame() throws Exception {
        final MetadataLink link = new MetadataLink();
        final Chain chain = ChainBuilder.overLink(link, CAPABILITIES).deliveringTo(x -> {
        }).build();
        try {
            for (long i = 0; i < 3; i++) {
                final MALMessageHeader header = header(i);
                final Object body = "body-" + i;
                final Exchange exchange = chain.outbound(header, body);
                exchange.setBytes(ByteBuffer.wrap(new byte[]{1, 2, 3}));
                chain.send(exchange, 1000).get(10, TimeUnit.SECONDS);
                assertSame(header, link.headers.get((int) i));
                assertEquals(body, link.bodies.get((int) i));
            }
        } finally {
            chain.close();
        }
    }

    @Test(timeout = 30000)
    public void aLinkWithOnlyTheFrameSendStillWorks() throws Exception {
        final BytesLink link = new BytesLink();
        final Chain chain = ChainBuilder.overLink(link, CAPABILITIES).deliveringTo(x -> {
        }).build();
        try {
            final Exchange exchange = chain.outbound(header(1), null);
            exchange.setBytes(ByteBuffer.wrap(new byte[5]));
            chain.send(exchange, 1000).get(10, TimeUnit.SECONDS);
            assertEquals("[5]", link.sizes.toString());
        } finally {
            chain.close();
        }
    }
}
