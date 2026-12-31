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

import esa.mo.testbed.transport.AllocatedMemory;
import java.io.DataOutputStream;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.CRC32;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.chain.InboundSink;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import org.junit.After;
import org.junit.Test;

/**
 * Tests the TCP link over real localhost sockets: frames arrive byte-identical
 * and in order, accepted connections are bidirectional, peer-supplied lengths
 * are bounded, malformed outbound frames are refused before touching the
 * stream, and concurrent writers never interleave.
 */
public class TCPIPLinkTest {

    private final List<TCPIPLinkDriver> drivers = new ArrayList<TCPIPLinkDriver>();

    @After
    public void closeDrivers() throws MALException {
        for (final TCPIPLinkDriver d : drivers) {
            d.close();
        }
    }

    /**
     * A frame of {@code size} bytes: the 4-byte length field, then a
     * deterministic payload derived from {@code seed}.
     */
    static ByteBuffer frame(final int size, final int seed) {
        final ByteBuffer b = ByteBuffer.allocate(size);
        b.putInt(size);
        for (int i = 4; i < size; i++) {
            b.put((byte) (seed * 31 + i));
        }
        b.flip();
        return b;
    }

    private static byte[] bytes(final ByteBuffer b) {
        final byte[] out = new byte[b.remaining()];
        b.duplicate().get(out);
        return out;
    }

    private TCPIPLinkDriver server(final InboundSink sink, final int maxFrame) throws MALException {
        final TCPIPLinkDriver d = TCPIPLinkDriver.server(new InetSocketAddress("127.0.0.1", 0))
                .withMaxFrameBytes(maxFrame);
        d.listen(sink);
        drivers.add(d);
        return d;
    }

    private Link connect(final TCPIPLinkDriver server, final InboundSink clientSink)
            throws MALException {
        final TCPIPLinkDriver client = TCPIPLinkDriver.client();
        client.listen(clientSink);
        drivers.add(client);
        return client.connect(new URI("maltcp://127.0.0.1:" + server.localPort()),
                Collections.<String, Object>emptyMap());
    }

    private static InboundSink collector(final List<byte[]> into, final CountDownLatch done) {
        return (source, frame) -> {
            into.add(bytes(frame));
            done.countDown();
        };
    }

    private static final InboundSink IGNORE = (source, frame) -> {
    };

    @Test(timeout = 60000)
    public void framesArriveIntactAndInOrder() throws Exception {
        final List<ByteBuffer> sent = new ArrayList<ByteBuffer>();
        for (final int size : new int[]{4, 5, 100, 65535, 65536, 65537, 131073, 1000000}) {
            sent.add(frame(size, size));
        }
        for (int i = 0; i < 1000; i++) {
            sent.add(frame(16, i));
        }
        final List<byte[]> received = new CopyOnWriteArrayList<byte[]>();
        final CountDownLatch done = new CountDownLatch(sent.size());
        final Link link = connect(server(collector(received, done), 2000000), IGNORE);

        for (final ByteBuffer f : sent) {
            link.send(f.duplicate());
        }
        assertTrue("not all frames arrived", done.await(30, TimeUnit.SECONDS));
        assertEquals(sent.size(), received.size());
        for (int i = 0; i < sent.size(); i++) {
            assertArrayEquals("frame " + i, bytes(sent.get(i)), received.get(i));
        }
    }

    @Test(timeout = 60000)
    public void acceptedLinkIsBidirectional() throws Exception {
        final int count = 100;
        final List<byte[]> echoed = new CopyOnWriteArrayList<byte[]>();
        final CountDownLatch done = new CountDownLatch(count);
        final TCPIPLinkDriver server = server((source, frame) -> {
            try {
                source.send(frame);  // reply on the connection it arrived on
            } catch (MALException ex) {
                throw new RuntimeException(ex);
            }
        }, TCPIPLinkDriver.DEFAULT_MAX_FRAME_BYTES);
        final Link link = connect(server, collector(echoed, done));

        for (int i = 0; i < count; i++) {
            link.send(frame(32, i));
        }
        assertTrue("not all replies arrived", done.await(30, TimeUnit.SECONDS));
        for (int i = 0; i < count; i++) {
            assertArrayEquals(bytes(frame(32, i)), echoed.get(i));
        }
    }

    /**
     * Large messages are a requirement (file transfers): by default the link
     * accepts frames larger than any small cap — here just over 64 MiB.
     */
    @Test(timeout = 120000)
    public void defaultLinkCarriesLargeFrames() throws Exception {
        final int size = 64 * 1024 * 1024 + 1;
        final ByteBuffer big = frame(size, 3);
        final CRC32 sentCrc = new CRC32();
        sentCrc.update(bytes(big));
        final AtomicLong receivedCrc = new AtomicLong(-1);
        final AtomicInteger receivedSize = new AtomicInteger(-1);
        final CountDownLatch done = new CountDownLatch(1);
        final Link link = connect(server((source, frame) -> {
            final CRC32 crc = new CRC32();
            crc.update(frame.duplicate());
            receivedSize.set(frame.remaining());
            receivedCrc.set(crc.getValue());
            done.countDown();
        }, TCPIPLinkDriver.DEFAULT_MAX_FRAME_BYTES), IGNORE);

        link.send(big);
        assertTrue("large frame did not arrive", done.await(60, TimeUnit.SECONDS));
        assertEquals(size, receivedSize.get());
        assertEquals(sentCrc.getValue(), receivedCrc.get());
    }

    /**
     * A peer declares a large frame, sends the start of it and disconnects: the
     * memory for the whole frame must not have been reserved.
     */
    @Test(timeout = 60000)
    public void aDeclaredLengthIsNotReservedBeforeItsDataArrives() throws Exception {
        final AtomicInteger delivered = new AtomicInteger(0);
        final AtomicLong reserved = new AtomicLong();
        final CountDownLatch closed = new CountDownLatch(1);
        final TCPIPLinkDriver server = server(new InboundSink() {
            @Override
            public void onFrame(final Link link, final ByteBuffer frame) {
                delivered.incrementAndGet();
            }

            @Override
            public void onClosed(final Link link) {
                // Called by the thread that read the frame, and nothing else
                reserved.set(AllocatedMemory.ofThisThread());
                closed.countDown();
            }
        }, TCPIPLinkDriver.DEFAULT_MAX_FRAME_BYTES);

        try (Socket raw = new Socket("127.0.0.1", server.localPort())) {
            final DataOutputStream out = new DataOutputStream(raw.getOutputStream());
            out.writeInt(500000000);
            out.write(new byte[100000]);
        }
        assertTrue("the link was not closed", closed.await(30, TimeUnit.SECONDS));
        assertEquals("nothing may be delivered", 0, delivered.get());
        assertTrue("reserved " + reserved.get() + " bytes", reserved.get() < 1000000);
    }

    /**
     * With an explicit maximum configured, a larger declared length closes the
     * connection without allocating for it.
     */
    @Test(timeout = 60000)
    public void lengthAboveConfiguredMaximumClosesConnection() throws Exception {
        assertPeerLengthRejected(0x7FFFFFFF);
    }

    @Test(timeout = 60000)
    public void negativeLengthClosesConnection() throws Exception {
        assertPeerLengthRejected(-1);
    }

    @Test(timeout = 60000)
    public void lengthShorterThanItsFieldClosesConnection() throws Exception {
        assertPeerLengthRejected(2);
    }

    /**
     * A raw peer sends a bogus length field: the server must close the
     * connection (the peer then reads end-of-stream) and deliver nothing.
     */
    private void assertPeerLengthRejected(final int bogusLength) throws Exception {
        final AtomicInteger delivered = new AtomicInteger(0);
        final TCPIPLinkDriver server = server((s, f) -> delivered.incrementAndGet(), 1024);
        try (Socket raw = new Socket("127.0.0.1", server.localPort())) {
            raw.setSoTimeout(10000);
            final DataOutputStream out = new DataOutputStream(raw.getOutputStream());
            out.writeInt(bogusLength);
            out.write(new byte[64]);
            out.flush();
            final InputStream in = raw.getInputStream();
            try {
                assertEquals("server should close the connection", -1, in.read());
            } catch (SocketException reset) {
                // Closing with unread bytes in flight may surface as a TCP reset;
                // either way the server closed the connection.
            }
        }
        assertEquals("nothing may be delivered", 0, delivered.get());
    }

    @Test(timeout = 60000)
    public void mismatchedLengthFieldIsRefusedBeforeWriting() throws Exception {
        final List<byte[]> received = new CopyOnWriteArrayList<byte[]>();
        final CountDownLatch done = new CountDownLatch(1);
        final Link link = connect(server(collector(received, done), 1024), IGNORE);

        final ByteBuffer lying = frame(10, 1);
        lying.putInt(0, 99);
        try {
            link.send(lying);
            fail("a frame whose length field disagrees with its size must be refused");
        } catch (MALException expected) {
            assertTrue(expected.getMessage().contains("99"));
        }
        // The stream was not touched, so the next valid frame arrives intact.
        link.send(frame(12, 7));
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertArrayEquals(bytes(frame(12, 7)), received.get(0));
    }

    /**
     * Eight threads write on one link at once; every frame must arrive whole
     * (no interleaving) and each thread's frames in that thread's order.
     */
    @Test(timeout = 60000)
    public void concurrentWritersNeverInterleave() throws Exception {
        final int threads = 8;
        final int perThread = 500;
        final List<byte[]> received = Collections.synchronizedList(new ArrayList<byte[]>());
        final CountDownLatch done = new CountDownLatch(threads * perThread);
        final Link link = connect(server(collector(received, done), 1024), IGNORE);

        final List<Thread> writers = new ArrayList<Thread>();
        for (int t = 0; t < threads; t++) {
            final int id = t;
            writers.add(new Thread(() -> {
                try {
                    for (int i = 0; i < perThread; i++) {
                        link.send(tagged(id, i));
                    }
                } catch (MALException ex) {
                    throw new RuntimeException(ex);
                }
            }));
        }
        for (final Thread w : writers) {
            w.start();
        }
        for (final Thread w : writers) {
            w.join();
        }
        assertTrue("not all frames arrived", done.await(30, TimeUnit.SECONDS));

        final Map<Integer, Integer> nextIndex = new HashMap<Integer, Integer>();
        for (final byte[] f : received) {
            final ByteBuffer b = ByteBuffer.wrap(f);
            assertEquals("length field", f.length, b.getInt());
            final int id = b.getInt();
            final int index = b.getInt();
            final byte[] body = Arrays.copyOfRange(f, 12, f.length);
            final byte[] expected = new byte[body.length];
            Arrays.fill(expected, (byte) id);
            assertArrayEquals("frame body corrupted (interleaved write?)", expected, body);
            final int want = nextIndex.containsKey(id) ? nextIndex.get(id) : 0;
            assertEquals("per-writer order", want, index);
            nextIndex.put(id, index + 1);
        }
        assertEquals(threads, nextIndex.size());
    }

    /**
     * A frame carrying (writer id, index) and a body of varying size filled with
     * the writer id, so a torn or interleaved write is detectable.
     */
    private static ByteBuffer tagged(final int id, final int index) {
        final int size = 12 + (index % 97) * 3;
        final ByteBuffer b = ByteBuffer.allocate(size);
        b.putInt(size).putInt(id).putInt(index);
        while (b.hasRemaining()) {
            b.put((byte) id);
        }
        b.flip();
        return b;
    }

    /**
     * When the peer closes the connection, the server's sink is told once,
     * with the link that closed; closing from this side reports it once too.
     */
    @Test(timeout = 60000)
    public void closedLinksAreReportedOnce() throws Exception {
        final List<Link> serverClosed = new CopyOnWriteArrayList<Link>();
        final List<Link> serverLinks = new CopyOnWriteArrayList<Link>();
        final CountDownLatch received = new CountDownLatch(1);
        final CountDownLatch closed = new CountDownLatch(1);
        final TCPIPLinkDriver server = server(new InboundSink() {
            @Override
            public void onFrame(final Link link, final ByteBuffer frame) {
                serverLinks.add(link);
                received.countDown();
            }

            @Override
            public void onClosed(final Link link) {
                serverClosed.add(link);
                closed.countDown();
            }
        }, 1024);
        final List<Link> clientClosed = new CopyOnWriteArrayList<Link>();
        final Link client = connect(server, new InboundSink() {
            @Override
            public void onFrame(final Link link, final ByteBuffer frame) {
            }

            @Override
            public void onClosed(final Link link) {
                clientClosed.add(link);
            }
        });

        client.send(frame(8, 1));
        assertTrue(received.await(10, TimeUnit.SECONDS));
        client.close();
        client.close(); // idempotent
        assertTrue("server not told the peer closed", closed.await(10, TimeUnit.SECONDS));
        Thread.sleep(200); // let any duplicate report surface
        assertEquals(1, serverClosed.size());
        assertTrue(serverClosed.get(0) == serverLinks.get(0));
        assertEquals("client side reports its own close once", 1, clientClosed.size());
    }

    @Test
    public void parsesUris() throws MALException {
        assertEquals(1024, TCPIPLinkDriver.parse(new URI("maltcp://127.0.0.1:1024")).getPort());
        assertEquals(1024, TCPIPLinkDriver.parse(new URI("maltcp://host:1024-Service")).getPort());
        assertEquals("host", TCPIPLinkDriver.parse(new URI("maltcp://host:1024/")).getHostString());
        for (final String bad : new String[]{"tcp://h:1", "maltcp://host", "maltcp://:80",
            "maltcp://h:x", "maltcp://h:70000"}) {
            try {
                TCPIPLinkDriver.parse(new URI(bad));
                fail("should reject " + bad);
            } catch (MALException expected) {
                // ok
            }
        }
    }
}
