/* ----------------------------------------------------------------------------
 * Copyright (C) 2014      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO TCP/IP Transport Framework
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
package esa.mo.mal.transport.tcpip;

import esa.mo.mal.impl.transport.chain.Chain;
import esa.mo.mal.impl.transport.chain.ChainBuilder;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.ConcurrencyClass;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Inbound;
import org.ccsds.moims.mo.mal.transport.chain.Outbound;
import org.ccsds.moims.mo.mal.transport.chain.Stage;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

/**
 * A {@link Chain} over the real TCP link driver: a client chain, scheduled on a
 * worker pool, sends to an echo server over localhost and receives every
 * message back exactly once and in order.
 */
public class TCPIPChainTest {

    @Test(timeout = 60000)
    public void chainRoundTripsOverRealTcpInOrder() throws Exception {
        final int messages = 2000;
        final TCPIPLinkDriver server = TCPIPLinkDriver.server(new InetSocketAddress("127.0.0.1", 0));
        server.listen((source, frame) -> {
            try {
                source.send(frame);
            } catch (MALException ex) {
                throw new RuntimeException(ex);
            }
        });

        final List<Integer> delivered = new CopyOnWriteArrayList<Integer>();
        final CountDownLatch done = new CountDownLatch(messages);
        final ExecutorService pool = Executors.newFixedThreadPool(4);
        final TCPIPLinkDriver clientDriver = TCPIPLinkDriver.client();
        final Chain chain = ChainBuilder.over(clientDriver)
                .connectingTo(new URI("maltcp://127.0.0.1:" + server.localPort()))
                .stage(new LengthFramedIntCodec())
                .scheduler(pool)
                .deliveringTo(e -> {
                    delivered.add((Integer) e.body());
                    done.countDown();
                })
                .build();
        try {
            for (int i = 0; i < messages; i++) {
                chain.send(chain.outbound(null, Integer.valueOf(i)));
            }
            assertTrue("not all messages came back", done.await(30, TimeUnit.SECONDS));
        } finally {
            chain.close();
            pool.shutdown();
            clientDriver.close();
            server.close();
        }
        final List<Integer> expected = new ArrayList<Integer>();
        for (int i = 0; i < messages; i++) {
            expected.add(i);
        }
        assertEquals(expected, delivered);
    }

    /**
     * A STATELESS test codec producing a valid TCP-binding frame: the 4-byte
     * total-length field (as the real header encoding writes it), then the
     * Integer body.
     */
    private static final class LengthFramedIntCodec implements Stage {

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
        public void outbound(final Exchange x, final Outbound next) throws MALException {
            final ByteBuffer b = ByteBuffer.allocate(8);
            b.putInt(8).putInt((Integer) x.body());
            b.flip();
            x.setBytes(b);
            x.setBody(null);
            next.forward(x);
        }

        @Override
        public void inbound(final Exchange x, final Inbound next) throws MALException {
            x.setBody(Integer.valueOf(x.bytes().getInt(4)));
            x.setBytes(null);
            next.deliver(x);
        }
    }
}
