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

import esa.mo.mal.encoder.binary.fixed.FixedBinaryElementOutputStream;
import esa.mo.mal.impl.transport.TransportMessage;
import esa.mo.mal.impl.transport.body.LazyMessageBody;
import static esa.mo.mal.transport.spp.SPPBinding.LOGGER;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.logging.Level;
import org.ccsds.moims.mo.mal.InternalException;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALInteractionException;
import org.ccsds.moims.mo.mal.encoding.MALElementOutputStream;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;

/**
 * SPP message class.
 */
public class SPPMessage extends TransportMessage {

    private final MALElementStreamFactory hdrStreamFactory;
    private final SPPConfiguration configuration;
    private final SPPSegmentCounter segmentCounter;

    /**
     * Constructor.
     *
     * @param hdrStreamFactory The header stream factory.
     * @param configuration The SPP configuration to use for this message.
     * @param segmentCounter The segment counter.
     * @param header The message header to use.
     * @param qosProperties The QoS properties for this message.
     * @param encFactory The encoding factory.
     * @param body the body of the message.
     */
    public SPPMessage(final MALElementStreamFactory hdrStreamFactory,
            final SPPConfiguration configuration,
            final SPPSegmentCounter segmentCounter,
            final MALMessageHeader header,
            final LazyMessageBody body,
            final MALElementStreamFactory encFactory,
            final Map qosProperties) {
        super(header, body, encFactory, qosProperties);

        this.hdrStreamFactory = hdrStreamFactory;
        this.configuration = configuration;
        this.segmentCounter = segmentCounter;
    }

    /**
     * Constructor.
     *
     * @param hdrStreamFactory The header stream factory.
     * @param configuration The SPP configuration to use for this message.
     * @param segmentCounter The segment counter.
     * @param header The message header to use.
     * @param qosProperties The QoS properties for this message.
     * @param encFactory The encoding factory.
     * @param body the body of the message.
     * @throws org.ccsds.moims.mo.mal.MALInteractionException If the operation
     * is unknown.
     */
    public SPPMessage(final MALElementStreamFactory hdrStreamFactory,
            final SPPConfiguration configuration, final SPPSegmentCounter segmentCounter,
            MALMessageHeader header, Map qosProperties, MALElementStreamFactory encFactory,
            Object... body) throws MALInteractionException {
        super(header, LazyMessageBody.createMessageBody(header, encFactory, body), encFactory,
                qosProperties);

        this.hdrStreamFactory = hdrStreamFactory;
        this.configuration = configuration;
        this.segmentCounter = segmentCounter;
    }

    @Override
    public void encodeMessage(final MALElementStreamFactory streamFactory,
            final MALElementOutputStream enc,
            final OutputStream lowLevelOutputStream,
            final boolean writeHeader) throws MALException {
        try {
            MALElementStreamFactory localBodyStreamFactory = hdrStreamFactory;
            if (!configuration.isFixedBody()) {
                localBodyStreamFactory = streamFactory;
            }

            final ByteArrayOutputStream hdrBaos = new ByteArrayOutputStream();
            FixedBinaryElementOutputStream hdrEnc
                    = (FixedBinaryElementOutputStream) hdrStreamFactory.createOutputStream(hdrBaos);
            final ByteArrayOutputStream bodyBaos = new ByteArrayOutputStream();
            final MALElementOutputStream bodyEnc = localBodyStreamFactory.createOutputStream(bodyBaos);

            super.encodeMessage(localBodyStreamFactory, bodyEnc, bodyBaos, false);

            // First encoding: only to measure the header, so it takes no
            // source sequence count; the encoding sent takes exactly one.
            final SPPMessageHeader sppHeader = (SPPMessageHeader) this.getHeader();
            sppHeader.setTakeSourceSequenceCount(false);
            try {
                hdrEnc.writeHeader(sppHeader);
            } finally {
                sppHeader.setTakeSourceSequenceCount(true);
            }
            byte[] hdrBuf = hdrBaos.toByteArray();
            byte[] bodyBuf = bodyBaos.toByteArray();

            LOGGER.log(Level.FINE,
                    "Check segmenting: Segment size is {0} and required length is {1}",
                    new Object[]{
                        configuration.getSegmentSize(), bodyBuf.length + hdrBuf.length - 6
                    });
            if ((bodyBuf.length + hdrBuf.length - 6) > configuration.getSegmentSize()) {
                // The segments of one message take consecutive source sequence
                // counts (the receiver identifies the message by the count less
                // the segment index), so the counts are taken under the
                // counter's lock, which SPPSourceSequenceCounterSimple holds
                // while counting.
                final SPPSourceSequenceCounter counter
                        = ((SPPMessageHeader) this.getHeader()).getSourceSequenceCounter();
                synchronized ((counter != null) ? counter : this) {
                    // encode segmented header
                    ((SPPMessageHeader) this.getHeader()).setSegmentFlags((byte) 0x40);
                    hdrBaos.reset();
                    hdrEnc = (FixedBinaryElementOutputStream) hdrStreamFactory.createOutputStream(hdrBaos);
                    hdrEnc.writeHeader(this.getHeader());
                    hdrBuf = hdrBaos.toByteArray();

                    final int adjustedSegmentSize = configuration.getSegmentSize() - (hdrBuf.length - 6);
                    // first check to see if we can actually fit any data in the
                    // body when we have a large header and small segment size
                    if (adjustedSegmentSize <= 0) {
                        throw new MALException(
                                "SPP Segment size of " + configuration.getSegmentSize()
                                + " is too small for encoded MAL Message header or size "
                                + (hdrBuf.length - 6),
                                new MALInteractionException(
                                        new InternalException()));
                    }

                    writeSegments(hdrBuf, sppHeader.segmentCounterOffset(hdrBuf), bodyBuf,
                            adjustedSegmentSize, counter, lowLevelOutputStream);
                }
            } else {
                hdrBaos.reset();
                hdrEnc = (FixedBinaryElementOutputStream) hdrStreamFactory.createOutputStream(hdrBaos);
                hdrEnc.writeHeader(sppHeader);
                hdrBuf = hdrBaos.toByteArray();
                java.nio.ByteBuffer.wrap(hdrBuf).putShort(4, (short) (bodyBuf.length + hdrBuf.length - 7));
                lowLevelOutputStream.write(hdrBuf);
                lowLevelOutputStream.write(bodyBuf);
            }
        } catch (IOException ex) {
            throw new MALException("Internal error encoding message", ex);
        }
    }

    /**
     * Writes a message as segments: each is the header followed by the next
     * part of the body, with the segment's sequence flags, packet length,
     * source sequence count and segment counter set in the header.
     *
     * <p>
     * The source sequence counts are consecutive from the one already in the
     * header, so that every segment of the message has the same count less
     * segment index; the counter, if any, is advanced past them. Call with the
     * counter's lock held, so that no other message takes a count in between.
     *
     * @param hdrBuf The encoded segmented header (sequence flags first), in
     * the layout of CCSDS 524.1-B-1; modified.
     * @param bodyBuf The encoded body.
     * @param adjustedSegmentSize The body octets per segment.
     * @param counter The source sequence counter, or null.
     * @param out The stream to write the segments to.
     * @throws IOException If the stream fails.
     */
    static void writeSegments(final byte[] hdrBuf, final byte[] bodyBuf,
            final int adjustedSegmentSize, final SPPSourceSequenceCounter counter,
            final OutputStream out) throws IOException {
        writeSegments(hdrBuf, SPPMessageHeader.segmentCounterOffsetB1(hdrBuf), bodyBuf,
                adjustedSegmentSize, counter, out);
    }

    /**
     * Writes a message as segments, as {@link #writeSegments(byte[], byte[],
     * int, SPPSourceSequenceCounter, OutputStream)} does, for a header in
     * either layout.
     *
     * @param hdrBuf The encoded segmented header (sequence flags first);
     * modified.
     * @param segmentCounterOffset The offset of the Segment Counter in the
     * header.
     * @param bodyBuf The encoded body.
     * @param adjustedSegmentSize The body octets per segment.
     * @param counter The source sequence counter, or null.
     * @param out The stream to write the segments to.
     * @throws IOException If the stream fails.
     */
    static void writeSegments(final byte[] hdrBuf, final int segmentCounterOffset,
            final byte[] bodyBuf, final int adjustedSegmentSize,
            final SPPSourceSequenceCounter counter, final OutputStream out) throws IOException {
        final ByteBuffer hdrBytes = ByteBuffer.wrap(hdrBuf);
        final int firstSsc = hdrBytes.getShort(2) & 0x3FFF;
        int index = 0;
        int count = 0;

        while (index < bodyBuf.length) {
            final int packetSize = Math.min(adjustedSegmentSize, bodyBuf.length - index);
            final int flags;

            if (count == 0) {
                flags = 0x40; // first
            } else if ((index + packetSize) >= bodyBuf.length) {
                flags = 0x80; // last
            } else {
                flags = 0x00; // continuation
            }

            if (count > 0 && counter != null) {
                counter.getNextSourceSequenceCount(); // reserve the count used below
            }
            final int ssc = (firstSsc + count) & 0x3FFF;
            hdrBytes.putShort(2, (short) (flags << 8 | ssc));
            hdrBytes.putShort(4, (short) (packetSize + hdrBuf.length - 7));
            hdrBytes.putInt(segmentCounterOffset, count);

            LOGGER.log(Level.FINE, "Segment: {0} : {1} : {2} : {3} : {4}", new Object[]{
                flags, packetSize + hdrBuf.length - 7, count, ssc, index
            });
            out.write(hdrBuf);
            out.write(bodyBuf, index, packetSize);
            index += packetSize;
            count++;
        }
    }
}
