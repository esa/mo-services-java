/* ----------------------------------------------------------------------------
 * Copyright (C) 2015      European Space Agency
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

import esa.mo.mal.impl.transport.chain.ChainSettings;
import static esa.mo.mal.transport.spp.SPPBinding.LOGGER;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.logging.Level;
import org.ccsds.moims.mo.mal.MALException;

/**
 * Manages the {@link SPPSegmentsAssembler}s for the segmented messages of one
 * transaction being reassembled.
 *
 * <p>
 * The segments of one message carry consecutive source sequence counts, so
 * the source sequence count less the segment index identifies the message.
 * An incomplete message is discarded when it is older than the reassembly
 * timeout, or when a segment of another message arrives with the same key
 * and an index already held (the source sequence count wraps after 16384
 * packets). An identical copy of a held segment is ignored. A message whose
 * segments are together longer than the maximum message size is refused: the
 * segments held are released, and those that still arrive are ignored.
 *
 * <p>
 * Thread-safe: all methods synchronise on the handler.
 *
 * @author Cesar Coelho
 */
public class SPPSegmentsHandler {

    private static final int SSC_MODULUS = 16384;

    private final HashMap<Long, SPPSegmentsAssembler> segmentsAssemblerMap = new HashMap<>();
    private final SPPSegmentsAssembler.HeaderLength headerLength;
    private final SegmentIndex segmentIndex;
    private final long timeoutNanos;
    private final int maxMessageBytes;

    /**
     * Returns the Segment Counter of a segmented Space Packet.
     */
    @FunctionalInterface
    interface SegmentIndex {

        /**
         * @param packet The Space Packet.
         * @return Its Segment Counter.
         * @throws MALException If the header cannot be decoded.
         */
        long of(byte[] packet) throws MALException;
    }

    /**
     * Constructor, for segments in the layout of CCSDS 524.1-B-1.
     *
     * @param headerLength The length of the headers of a segment.
     * @param timeoutNanos The age after which an incomplete message is
     * discarded, in nanoseconds; zero or less never discards one.
     */
    SPPSegmentsHandler(final SPPSegmentsAssembler.HeaderLength headerLength,
            final long timeoutNanos) {
        this(headerLength, packet -> ByteBuffer.wrap(packet)
                .getInt(SPPMessageHeader.segmentCounterOffsetB1(packet)) & 0xFFFFFFFFL,
                timeoutNanos, ChainSettings.DEFAULT_MAX_MESSAGE_BYTES);
    }

    /**
     * Constructor.
     *
     * @param headerLength The length of the headers of a segment.
     * @param segmentIndex The Segment Counter of a segment.
     * @param timeoutNanos The age after which an incomplete message is
     * discarded, in nanoseconds; zero or less never discards one.
     * @param maxMessageBytes The bytes of the longest message to reassemble.
     */
    SPPSegmentsHandler(final SPPSegmentsAssembler.HeaderLength headerLength,
            final SegmentIndex segmentIndex, final long timeoutNanos,
            final int maxMessageBytes) {
        this.headerLength = headerLength;
        this.segmentIndex = segmentIndex;
        this.timeoutNanos = timeoutNanos;
        this.maxMessageBytes = maxMessageBytes;
    }

    public void addSegment(int segmentFlags, byte[] packet) {
        addSegment(segmentFlags, packet, System.nanoTime());
    }

    synchronized void addSegment(final int segmentFlags, final byte[] packet, final long nowNanos) {
        final ByteBuffer buffer = ByteBuffer.wrap(packet);
        // Mask to remove the sequence Flags
        final long localSSC = buffer.getShort(2) & 0x3FFF;

        final long segmentIndex;
        try {
            segmentIndex = this.segmentIndex.of(packet);
        } catch (MALException | RuntimeException ex) {
            LOGGER.log(Level.WARNING, "Discarding a segment whose header cannot be decoded", ex);
            return;
        }
        LOGGER.log(Level.FINE, "Segment index: {0} - Local SSC: {1}",
                new Object[]{segmentIndex, localSSC});

        // Cope with the transition zone: the key is taken modulo 16384
        final long segAssemblerIndex = Math.floorMod(localSSC - segmentIndex, (long) SSC_MODULUS);

        discardExpired(nowNanos);

        SPPSegmentsAssembler assembler = segmentsAssemblerMap.get(segAssemblerIndex);

        if (assembler != null) {
            final SPPSegment held = assembler.getSegment(segmentIndex);
            if (held != null) {
                if (Arrays.equals(held.getPacket(), packet)) {
                    LOGGER.log(Level.FINE, "Ignoring a duplicate segment (key {0}, index {1})",
                            new Object[]{segAssemblerIndex, segmentIndex});
                    return;
                }
                LOGGER.log(Level.WARNING,
                        "Discarding an incomplete segmented message (key {0}): a segment "
                        + "of another message arrived with the same key.", segAssemblerIndex);
                assembler = null;
            }
        }

        final SPPSegment segment = new SPPSegment(segmentIndex, segmentFlags, localSSC, packet);

        if (assembler != null && assembler.isRefused()) {
            if (!segment.isFirst()) {
                if (segment.isLast()) {
                    segmentsAssemblerMap.remove(segAssemblerIndex);
                }
                return;
            }
            assembler = null; // Another message that starts with the same key
        }

        if (assembler == null) {
            assembler = new SPPSegmentsAssembler(segAssemblerIndex, nowNanos);
            segmentsAssemblerMap.put(segAssemblerIndex, assembler);
        }

        assembler.addSegment(segmentIndex, segment);

        if (assembler.getHeldBytes() > maxMessageBytes) {
            LOGGER.log(Level.WARNING, "Refused a segmented message (key " + segAssemblerIndex
                    + ") after " + assembler.getHeldBytes() + " bytes: the maximum is "
                    + maxMessageBytes);
            if (segment.isLast()) {
                segmentsAssemblerMap.remove(segAssemblerIndex);
            } else {
                assembler.refuse();
            }
        }
    }

    private void discardExpired(final long nowNanos) {
        if (timeoutNanos <= 0) {
            return;
        }
        final Iterator<SPPSegmentsAssembler> it = segmentsAssemblerMap.values().iterator();
        while (it.hasNext()) {
            final SPPSegmentsAssembler assembler = it.next();
            if (nowNanos - assembler.getCreatedNanos() > timeoutNanos) {
                LOGGER.log(Level.WARNING,
                        "Discarding an incomplete segmented message (key {0}): not "
                        + "completed within the reassembly timeout.", assembler.getSequenceIndex());
                it.remove();
            }
        }
    }

    /**
     * Discards the incomplete messages older than the reassembly timeout.
     *
     * @param nowNanos The current {@link System#nanoTime()}.
     * @return True if no message remains in reassembly.
     */
    synchronized boolean expire(final long nowNanos) {
        discardExpired(nowNanos);
        return segmentsAssemblerMap.isEmpty();
    }

    /**
     * Checks if any of the assemblers contains all the segments of its message
     * and returns the assembled message. If none is ready, a null will be
     * returned. If the header of a segment is damaged, the exception will be
     * logged and the assembler will be removed from this handler.
     *
     * @return The assembled message or null if none available.
     */
    public synchronized byte[] getNextMessage() {
        final Iterator<SPPSegmentsAssembler> it = segmentsAssemblerMap.values().iterator();
        while (it.hasNext()) {
            final SPPSegmentsAssembler assembler = it.next();
            if (assembler.isReady()) {
                it.remove();
                try {
                    return assembler.getCompleteMessage(headerLength);
                } catch (MALException ex) {
                    LOGGER.log(Level.SEVERE,
                            "The message could not be assembled. One of "
                            + "the segments header could not be decoded. "
                            + "The whole message will be discarded.", ex);
                    return null;
                }
            }
        }

        return null;  // No messages found!
    }

    public synchronized boolean isEmpty() {
        return segmentsAssemblerMap.isEmpty();
    }
}
