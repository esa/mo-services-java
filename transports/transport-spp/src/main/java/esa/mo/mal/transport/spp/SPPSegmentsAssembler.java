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

import java.util.TreeMap;
import org.ccsds.moims.mo.mal.MALException;

/**
 * Reassembles the segments of one segmented MAL message, in segment order.
 *
 * <p>
 * Every segment is a complete Space Packet: the CCSDS primary header, the MAL
 * secondary header and a part of the body. The message is rebuilt as the whole
 * first segment (headers included, so that the message header can be decoded)
 * followed by the body part of each later segment, without its headers.
 *
 * <p>
 * Not thread-safe: the owning {@link SPPSegmentsHandler} serialises all access.
 *
 * @author Cesar Coelho
 */
public class SPPSegmentsAssembler {

    /**
     * Returns the length of the headers (primary and secondary) of a Space
     * Packet, that is, the offset at which its body part starts.
     */
    public interface HeaderLength {

        /**
         * Returns the length of the headers of the packet.
         *
         * @param packet The Space Packet.
         * @return The number of header octets at the start of the packet.
         * @throws MALException If the header cannot be decoded.
         */
        int of(byte[] packet) throws MALException;
    }

    // use TreeMap so that key is kept sorted
    private final TreeMap<Long, SPPSegment> segmentsMap = new TreeMap<>();
    private final long sequenceIndex;
    private final long createdNanos;
    private boolean receivedFirst = false;
    private boolean receivedLast = false;
    private long heldBytes = 0;
    private boolean refused = false;

    SPPSegmentsAssembler(final long sequenceIndex) {
        this(sequenceIndex, System.nanoTime());
    }

    SPPSegmentsAssembler(final long sequenceIndex, final long createdNanos) {
        this.sequenceIndex = sequenceIndex;
        this.createdNanos = createdNanos;
    }

    public long getSequenceIndex() {
        return sequenceIndex;
    }

    /**
     * Returns the time at which the first segment of this message arrived.
     *
     * @return The {@link System#nanoTime()} of creation.
     */
    long getCreatedNanos() {
        return createdNanos;
    }

    public boolean isReady() {
        if (!receivedLast) { // Most likely to occur
            return false;
        }

        if (!receivedFirst || refused) {
            return false;
        }

        int segChecker = 0;

        // check if we indeed have all of them without gaps...
        for (SPPSegment segment : segmentsMap.values()) {
            if (segment.getSegmentIndex() != segChecker++) {
                return false;
            }
        }

        return true;
    }

    /**
     * Returns the segment of the given index, if held. A different segment
     * arriving with the index of a held one belongs to another message: the
     * message held is then a stale one whose key the new message reuses (the
     * source sequence count wraps after 16384 packets).
     *
     * @param segmentIndex The segment index.
     * @return The segment held, or null.
     */
    SPPSegment getSegment(final long segmentIndex) {
        return segmentsMap.get(segmentIndex);
    }

    /**
     * @return The bytes of the segments added, each with its headers.
     */
    long getHeldBytes() {
        return heldBytes;
    }

    /**
     * Releases the segments of a message that is too long. The assembler then
     * only marks the segments that still arrive as belonging to it.
     */
    void refuse() {
        segmentsMap.clear();
        refused = true;
    }

    boolean isRefused() {
        return refused;
    }

    public void addSegment(long segmentIndex, SPPSegment segment) {
        segmentsMap.put(segmentIndex, segment);
        heldBytes += segment.getPacket().length;

        if (segment.isFirst()) {
            receivedFirst = true;
        }

        if (segment.isLast()) {
            receivedLast = true;
        }
    }

    /**
     * Returns the reassembled message: the first segment whole, followed by
     * the body part of every later segment. Call only when {@link #isReady()}.
     *
     * @param headerLength The length of the headers of a segment.
     * @return The reassembled message, or null if it is not complete.
     * @throws MALException If the header of a segment cannot be decoded.
     */
    public byte[] getCompleteMessage(final HeaderLength headerLength) throws MALException {
        if (!isReady()) {
            return null;
        }

        final byte[][] parts = new byte[segmentsMap.size()][];
        final int[] offsets = new int[parts.length];
        int total = 0;
        int i = 0;

        for (SPPSegment segment : segmentsMap.values()) { // Tree guarantees order
            final byte[] packet = segment.getPacket();
            final int offset = segment.isFirst() ? 0 : headerLength.of(packet);
            if (offset < 0 || offset > packet.length) {
                throw new MALException("Segment " + segment.getSegmentIndex()
                        + " has a header length of " + offset
                        + " for a packet of " + packet.length + " octets");
            }
            parts[i] = packet;
            offsets[i] = offset;
            total += packet.length - offset;
            i++;
        }

        final byte[] out = new byte[total];
        int index = 0;
        for (int j = 0; j < parts.length; j++) {
            final int length = parts[j].length - offsets[j];
            System.arraycopy(parts[j], offsets[j], out, index, length);
            index += length;
        }

        return out;
    }
}
