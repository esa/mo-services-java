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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.junit.Test;

/**
 * Segmentation and reassembly of MAL messages carried in Space Packets: the
 * segments a sender writes are reassembled into the original header and body,
 * in any arrival order, across the source sequence count wrap, and with stale
 * partial messages discarded.
 */
public class SPPSegmentationTest {

    private static final int QUALIFIER = 247;
    private static final int SEGMENT_SIZE = 256;
    private static final long TRANSACTION = 42L;

    private final SPPURIRepresentation uriRep = new SPPURIRepresentationSimple();
    private final MALElementStreamFactory factory;

    public SPPSegmentationTest() throws MALException {
        factory = MALElementStreamFactory.newFactoryForClass(
                FixedBinaryStreamFactory.class.getName(), new HashMap<>());
    }

    /**
     * A counter that starts at a given count, locking itself as
     * {@link SPPSourceSequenceCounterSimple} does.
     */
    private static final class Counter implements SPPSourceSequenceCounter {

        private int next;

        Counter(final int first) {
            this.next = first;
        }

        @Override
        public synchronized int getNextSourceSequenceCount() {
            final int count = next;
            next = (next + 1) & 0x3FFF;
            return count;
        }

        synchronized int peek() {
            return next;
        }
    }

    private static SPPConfiguration configuration(final boolean optionalFields) {
        return new SPPConfiguration(true, SEGMENT_SIZE, true, true, false,
                optionalFields, false, false, false, optionalFields);
    }

    /**
     * Encodes the segmented header of a message, as SPPMessage does.
     */
    private byte[] segmentedHeader(final SPPConfiguration configuration,
            final SPPSourceSequenceCounter counter) throws MALException {
        final SPPMessageHeader header = new SPPMessageHeader(factory, configuration, null,
                QUALIFIER, uriRep, counter,
                new Identifier("malspp:" + QUALIFIER + "/100/1"),
                new Blob(new byte[]{1, 2, 3, 4, 5}),
                new Identifier("malspp:" + QUALIFIER + "/200/2"),
                Time.now(), InteractionType.SEND, null, TRANSACTION,
                new UShort(4), new UShort(5), new UShort(6), new UOctet((short) 1),
                false, new NamedValueList());
        header.setSegmentFlags((byte) 0x40);
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        factory.createOutputStream(out).writeHeader(header);
        return out.toByteArray();
    }

    private static byte[] body(final int length, final long seed) {
        final byte[] body = new byte[length];
        new Random(seed).nextBytes(body);
        return body;
    }

    /**
     * Segments a message and splits the stream into packets by their length
     * field, as a link driver does with {@link SPPBinding#packets}.
     */
    private static List<byte[]> segment(final byte[] hdrBuf, final byte[] body,
            final SPPSourceSequenceCounter counter) throws Exception {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        synchronized ((counter != null) ? counter : new Object()) {
            SPPMessage.writeSegments(hdrBuf, body, SEGMENT_SIZE - (hdrBuf.length - 6), counter, out);
        }
        final List<byte[]> packets = new ArrayList<>();
        for (final ByteBuffer packet : SPPBinding.packets(ByteBuffer.wrap(out.toByteArray()))) {
            final byte[] bytes = new byte[packet.remaining()];
            packet.get(bytes);
            packets.add(bytes);
        }
        return packets;
    }

    /**
     * A frame that does not end on a packet boundary is rejected, rather than
     * sent as a partial packet.
     */
    @Test
    public void aTruncatedFrameIsRejected() throws Exception {
        final SPPConfiguration configuration = configuration(true);
        final List<byte[]> packets = segment(segmentedHeader(configuration, new Counter(0)),
                body(5000, 2), new Counter(1));
        final byte[] stream = packets.stream().reduce(new byte[0], (a, b) -> {
                    final byte[] joined = Arrays.copyOf(a, a.length + b.length);
                    System.arraycopy(b, 0, joined, a.length, b.length);
                    return joined;
                });
        assertEquals(packets.size(), SPPBinding.packets(ByteBuffer.wrap(stream)).size());
        for (final int cut : new int[]{1, 3, stream.length - 2}) {
            try {
                SPPBinding.packets(ByteBuffer.wrap(stream, 0, stream.length - cut));
                fail("a frame cut by " + cut + " bytes must be rejected");
            } catch (MALException expected) {
                assertTrue(expected.getMessage().startsWith("Truncated"));
            }
        }
    }

    private static int flagsOf(final byte[] packet) {
        return (packet[2] & 0xC0) >> 6;
    }

    private static int sscOf(final byte[] packet) {
        return ByteBuffer.wrap(packet).getShort(2) & 0x3FFF;
    }

    private SPPSegmentsHandler handler(final SPPConfiguration configuration, final long timeoutNanos) {
        return new SPPSegmentsHandler(
                packet -> SPPMessageHeader.encodedLength(factory, configuration, QUALIFIER, uriRep, packet),
                timeoutNanos);
    }

    private static byte[] feed(final SPPSegmentsHandler handler, final List<byte[]> packets, final long now) {
        byte[] message = null;
        for (final byte[] packet : packets) {
            handler.addSegment(flagsOf(packet), packet, now);
            final byte[] out = handler.getNextMessage();
            if (out != null) {
                assertNull("more than one message reassembled", message);
                message = out;
            }
        }
        return message;
    }

    private void assertReassembled(final byte[] hdrBuf, final byte[] body, final byte[] message,
            final SPPConfiguration configuration) throws MALException {
        assertEquals("reassembled length", hdrBuf.length + body.length, message.length);
        assertEquals("header length", hdrBuf.length,
                SPPMessageHeader.encodedLength(factory, configuration, QUALIFIER, uriRep, message));
        assertArrayEquals("body", body,
                Arrays.copyOfRange(message, hdrBuf.length, message.length));
        final SPPMessageHeader header = new SPPMessageHeader(factory, configuration, null,
                QUALIFIER, uriRep, null);
        factory.createInputStream(new ByteArrayInputStream(message)).readHeader(header);
        assertEquals(Long.valueOf(TRANSACTION), header.getTransactionId());
    }

    @Test
    public void theHeaderLengthIsTheEncodedHeaderLength() throws Exception {
        for (final boolean optionalFields : new boolean[]{false, true}) {
            final SPPConfiguration configuration = configuration(optionalFields);
            final byte[] hdrBuf = segmentedHeader(configuration, new Counter(0));
            final byte[] packet = Arrays.copyOf(hdrBuf, hdrBuf.length + 100);
            assertEquals(hdrBuf.length,
                    SPPMessageHeader.encodedLength(factory, configuration, QUALIFIER, uriRep, packet));
        }
    }

    @Test
    public void segmentsReassembleToTheHeaderAndBody() throws Exception {
        for (final boolean optionalFields : new boolean[]{false, true}) {
            final SPPConfiguration configuration = configuration(optionalFields);
            final byte[] hdrBuf = segmentedHeader(configuration, new Counter(0));
            final byte[] body = body(5000, 1);
            final List<byte[]> packets = segment(hdrBuf, body, new Counter(1));
            assertTrue("several segments", packets.size() > 2);
            assertReassembled(hdrBuf, body, feed(handler(configuration, 0), packets, 0), configuration);
        }
    }

    @Test
    public void segmentsReassembleInAnyArrivalOrder() throws Exception {
        final SPPConfiguration configuration = configuration(true);
        final byte[] hdrBuf = segmentedHeader(configuration, new Counter(0));
        final byte[] body = body(5000, 2);
        final List<byte[]> packets = segment(hdrBuf, body, new Counter(1));
        for (long seed = 0; seed < 20; seed++) {
            final List<byte[]> shuffled = new ArrayList<>(packets);
            Collections.shuffle(shuffled, new Random(seed));
            assertReassembled(hdrBuf, body, feed(handler(configuration, 0), shuffled, 0), configuration);
        }
    }

    @Test
    public void segmentsTakeConsecutiveSequenceCounts() throws Exception {
        final SPPConfiguration configuration = configuration(true);
        final Counter counter = new Counter(100);
        final byte[] hdrBuf = segmentedHeader(configuration, counter); // takes 100
        final List<byte[]> packets = segment(hdrBuf, body(3000, 3), counter);
        for (int i = 0; i < packets.size(); i++) {
            assertEquals("count of segment " + i, 100 + i, sscOf(packets.get(i)));
        }
        assertEquals("the counter moves past the segments", 100 + packets.size(), counter.peek());
        assertEquals("first", 1, flagsOf(packets.get(0)));
        assertEquals("last", 2, flagsOf(packets.get(packets.size() - 1)));
        for (int i = 1; i < packets.size() - 1; i++) {
            assertEquals("continuation", 0, flagsOf(packets.get(i)));
        }
    }

    @Test
    public void aMessageReassemblesAcrossTheSequenceCountWrap() throws Exception {
        final SPPConfiguration configuration = configuration(true);
        final Counter counter = new Counter(16380);
        final byte[] hdrBuf = segmentedHeader(configuration, counter);
        final byte[] body = body(5000, 4);
        final List<byte[]> packets = segment(hdrBuf, body, counter);
        assertEquals("the counts wrap", 0, sscOf(packets.get(4)));
        assertReassembled(hdrBuf, body, feed(handler(configuration, 0), packets, 0), configuration);
    }

    @Test
    public void interleavedMessagesOfOneTransactionReassemble() throws Exception {
        final SPPConfiguration configuration = configuration(true);
        final Counter counter = new Counter(0);
        final byte[] hdrA = segmentedHeader(configuration, counter);
        final byte[] bodyA = body(3000, 5);
        final List<byte[]> packetsA = segment(hdrA, bodyA, counter);
        final byte[] hdrB = segmentedHeader(configuration, counter);
        final byte[] bodyB = body(2000, 6);
        final List<byte[]> packetsB = segment(hdrB, bodyB, counter);

        final SPPSegmentsHandler handler = handler(configuration, 0);
        final List<byte[]> out = new ArrayList<>();
        for (int i = 0; i < Math.max(packetsA.size(), packetsB.size()); i++) {
            for (final List<byte[]> packets : Arrays.asList(packetsB, packetsA)) {
                if (i < packets.size()) {
                    handler.addSegment(flagsOf(packets.get(i)), packets.get(i), 0);
                    final byte[] message = handler.getNextMessage();
                    if (message != null) {
                        out.add(message);
                    }
                }
            }
        }
        assertEquals(2, out.size());
        final byte[] a = (out.get(0).length == hdrA.length + bodyA.length) ? out.get(0) : out.get(1);
        final byte[] b = (a == out.get(0)) ? out.get(1) : out.get(0);
        assertReassembled(hdrA, bodyA, a, configuration);
        assertReassembled(hdrB, bodyB, b, configuration);
        assertTrue(handler.isEmpty());
    }

    @Test
    public void anIncompleteMessageIsDiscardedAfterTheTimeout() throws Exception {
        final SPPConfiguration configuration = configuration(true);
        final List<byte[]> packets = segment(segmentedHeader(configuration, new Counter(0)),
                body(3000, 7), new Counter(1));
        final long timeout = TimeUnit.SECONDS.toNanos(60);

        final SPPSegmentsHandler handler = handler(configuration, timeout);
        handler.addSegment(flagsOf(packets.get(0)), packets.get(0), 0);
        assertTrue("kept within the timeout", !handler.expire(timeout));
        assertTrue("discarded after the timeout", handler.expire(timeout + 1));

        final SPPSegmentsHandler never = handler(configuration, 0);
        never.addSegment(flagsOf(packets.get(0)), packets.get(0), 0);
        assertTrue("never discarded without a timeout", !never.expire(Long.MAX_VALUE));
    }

    @Test
    public void aStaleMessageIsReplacedWhenItsKeyIsReused() throws Exception {
        final SPPConfiguration configuration = configuration(true);
        // Two messages with the same counts, as after the 16384-packet wrap;
        // the stale one is longer, so that its later segments would remain.
        final byte[] hdrStale = segmentedHeader(configuration, new Counter(50));
        final List<byte[]> stale = segment(hdrStale, body(5000, 8), new Counter(51));
        final byte[] hdrNew = segmentedHeader(configuration, new Counter(50));
        final byte[] bodyNew = body(3000, 9);
        final List<byte[]> fresh = segment(hdrNew, bodyNew, new Counter(51));

        final SPPSegmentsHandler handler = handler(configuration, 0);
        assertNull(feed(handler, stale.subList(0, stale.size() - 1), 0)); // last lost
        assertReassembled(hdrNew, bodyNew, feed(handler, fresh, 0), configuration);
        assertTrue(handler.isEmpty());
    }

    /**
     * A message whose segments are together longer than the maximum is refused,
     * in whatever order they arrive, and does not hold up the next message with
     * the same key.
     */
    @Test
    public void aMessageBeyondTheMaximumIsRefused() throws Exception {
        final SPPConfiguration configuration = configuration(true);
        final List<byte[]> longer = segment(segmentedHeader(configuration, new Counter(50)),
                body(5000, 11), new Counter(51));
        final byte[] hdrBuf = segmentedHeader(configuration, new Counter(50));
        final byte[] body = body(2000, 12);
        final List<byte[]> packets = segment(hdrBuf, body, new Counter(51));
        final SPPSegmentsHandler handler = new SPPSegmentsHandler(
                packet -> SPPMessageHeader.encodedLength(factory, configuration, QUALIFIER, uriRep, packet),
                packet -> ByteBuffer.wrap(packet).getInt(SPPMessageHeader.segmentCounterOffsetB1(packet)),
                0, 4000);

        assertNull(feed(handler, longer, 0));
        assertTrue("nothing is held of the refused message", handler.isEmpty());
        assertReassembled(hdrBuf, body, feed(handler, packets, 0), configuration);

        final List<byte[]> reversed = new ArrayList<>(longer);
        Collections.reverse(reversed);
        assertNull(feed(handler, reversed, 0));
        assertReassembled(hdrBuf, body, feed(handler, packets, 0), configuration);
        assertTrue(handler.isEmpty());
    }

    @Test
    public void aDuplicateSegmentIsIgnored() throws Exception {
        final SPPConfiguration configuration = configuration(true);
        final byte[] hdrBuf = segmentedHeader(configuration, new Counter(0));
        final byte[] body = body(3000, 10);
        final List<byte[]> packets = new ArrayList<>(segment(hdrBuf, body, new Counter(1)));
        packets.add(2, packets.get(1).clone());
        assertReassembled(hdrBuf, body, feed(handler(configuration, 0), packets, 0), configuration);
    }

    @Test
    public void segmentsFedFromManyThreadsReassemble() throws Exception {
        final SPPConfiguration configuration = configuration(true);
        final SPPSegmentsHandler handler = handler(configuration, 0);
        final Counter counter = new Counter(0);
        final int messages = 16;
        final List<List<byte[]>> all = new ArrayList<>();
        final Map<Integer, byte[]> bodies = new HashMap<>();
        for (int m = 0; m < messages; m++) {
            final byte[] body = body(2000 + m, 100 + m);
            bodies.put(body.length, body);
            all.add(segment(segmentedHeader(configuration, counter), body, counter));
        }

        final ConcurrentLinkedQueue<byte[]> out = new ConcurrentLinkedQueue<>();
        final ConcurrentLinkedQueue<Throwable> failures = new ConcurrentLinkedQueue<>();
        final CountDownLatch start = new CountDownLatch(1);
        final List<Thread> threads = new ArrayList<>();
        for (int t = 0; t < 4; t++) {
            final int offset = t;
            final Thread thread = new Thread(() -> {
                try {
                    start.await();
                    for (final List<byte[]> packets : all) {
                        for (int i = offset; i < packets.size(); i += 4) {
                            handler.addSegment(flagsOf(packets.get(i)), packets.get(i));
                            final byte[] message = handler.getNextMessage();
                            if (message != null) {
                                out.add(message);
                            }
                        }
                    }
                } catch (Throwable ex) {
                    failures.add(ex);
                }
            });
            thread.start();
            threads.add(thread);
        }
        start.countDown();
        for (final Thread thread : threads) {
            thread.join(10000);
        }
        if (!failures.isEmpty()) {
            fail(failures.peek().toString());
        }
        byte[] message;
        while ((message = handler.getNextMessage()) != null) {
            out.add(message);
        }
        assertEquals(messages, out.size());
        for (final byte[] each : out) {
            final int headerLength = SPPMessageHeader.encodedLength(factory, configuration,
                    QUALIFIER, uriRep, each);
            final byte[] body = bodies.get(each.length - headerLength);
            assertArrayEquals(body, Arrays.copyOfRange(each, headerLength, each.length));
        }
        assertTrue(handler.isEmpty());
    }

    private static long reassemblyTimeout(final Map<String, String> properties) throws MALException {
        return SPPBinding.millisProperty(properties, SPPBinding.REASSEMBLY_TIMEOUT_PROPERTY,
                SPPBinding.DEFAULT_REASSEMBLY_TIMEOUT_MILLIS);
    }

    @Test
    public void theReassemblyTimeoutDefaultsWhenNotSet() throws Exception {
        assertEquals(SPPBinding.DEFAULT_REASSEMBLY_TIMEOUT_MILLIS,
                SPPBinding.millisProperty(null, SPPBinding.REASSEMBLY_TIMEOUT_PROPERTY, SPPBinding.DEFAULT_REASSEMBLY_TIMEOUT_MILLIS));
        final Map<String, String> properties = new HashMap<>();
        assertEquals(SPPBinding.DEFAULT_REASSEMBLY_TIMEOUT_MILLIS,
                reassemblyTimeout(properties));
        properties.put(SPPBinding.REASSEMBLY_TIMEOUT_PROPERTY, " ");
        assertEquals(SPPBinding.DEFAULT_REASSEMBLY_TIMEOUT_MILLIS,
                reassemblyTimeout(properties));
        properties.put(SPPBinding.REASSEMBLY_TIMEOUT_PROPERTY, "1500");
        assertEquals(1500, reassemblyTimeout(properties));
        properties.put(SPPBinding.REASSEMBLY_TIMEOUT_PROPERTY, "soon");
        try {
            reassemblyTimeout(properties);
            fail("an invalid value is rejected");
        } catch (MALException expected) {
            assertTrue(expected.getMessage().contains(SPPBinding.REASSEMBLY_TIMEOUT_PROPERTY));
        }
    }
}
