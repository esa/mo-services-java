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
package esa.mo.mal.impl.transport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.ccsds.moims.mo.mal.DestinationTransientException;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALTransmitErrorException;
import org.junit.Test;

/**
 * Tests that the threads that send to the same peer at the same time share one
 * connection, also when the first attempts fail and the connection lock is
 * removed while other threads wait for it.
 */
public class PeerTableConcurrencyTest {

    private static final String PEER = "maltcp://10.0.0.1:1024";
    private static final int THREADS = 16;
    private static final int ROUNDS = 200;
    private static final int REFUSED = 3;

    @Test(timeout = 30000)
    public void concurrentSendersShareOneConnection() throws Exception {
        final ExecutorService senders = Executors.newFixedThreadPool(THREADS);
        try {
            for (int round = 0; round < ROUNDS; round++) {
                sendAtTheSameTime(senders);
            }
        } finally {
            senders.shutdownNow();
        }
    }

    private static void sendAtTheSameTime(final ExecutorService senders) throws Exception {
        final AtomicInteger attempts = new AtomicInteger();
        final AtomicInteger connecting = new AtomicInteger();
        final AtomicInteger opened = new AtomicInteger();
        final AtomicBoolean overlapped = new AtomicBoolean();
        final PeerTable.Opener opener = (header, uri) -> {
            overlapped.compareAndSet(false, connecting.incrementAndGet() > 1);
            try {
                Thread.yield();
                if (attempts.incrementAndGet() <= REFUSED) {
                    throw new MALTransmitErrorException(header,
                            new DestinationTransientException(null), null);
                }
                opened.incrementAndGet();
                return new OpenChannel();
            } finally {
                connecting.decrementAndGet();
            }
        };
        final PeerTable peers = new PeerTable(
                new TransportAddressing("maltcp", "://", '/', '@', false), true, opener, lost -> {
        });
        final MALMessageHeader header = new MALMessageHeader();
        header.setFrom(new Identifier(PEER));

        final CyclicBarrier start = new CyclicBarrier(THREADS);
        final AtomicInteger refused = new AtomicInteger();
        final List<Future<?>> sent = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            sent.add(senders.submit(() -> {
                start.await();
                try {
                    peers.outgoing(header, PEER);
                } catch (MALTransmitErrorException ex) {
                    refused.incrementAndGet();
                }
                return null;
            }));
        }
        for (final Future<?> each : sent) {
            each.get();
        }

        assertFalse("Two threads connected at the same time", overlapped.get());
        assertEquals("Connections opened", 1, opened.get());
        assertEquals("Refused senders", REFUSED, refused.get());
        assertEquals("Locks left behind", 0, peers.connectLockCount());
    }

    private static final class OpenChannel implements ChainChannel {

        @Override
        public CompletableFuture<Void> send(final MALMessage message,
                final CodecStage.Encoding encoding) {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public boolean isClosed() {
            return false;
        }

        @Override
        public void close() {
            // Nothing to close
        }

        @Override
        public String getRemoteURI() {
            return PEER;
        }

        @Override
        public void setRemoteURI(final String remoteURI) {
            // The peer is fixed
        }
    }
}
