/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO Transport Testbed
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
package esa.mo.testbed.transport.perf;

import java.nio.ByteBuffer;

/**
 * The harness's message bytes: a fixed header, then zero padding up to the
 * message size. The header identifies the message and carries its intended send
 * time, so latency is computed from the message itself.
 *
 * <pre>
 *  0  int   magic
 *  4  short flow index
 *  6  byte  kind (0 = message, 1 = reply)
 *  7  byte  priority of replies
 *  8  long  sequence number within the flow
 * 16  long  intended send time (System.nanoTime of the sending JVM)
 * 24  short index: reply number, or subscriber number for a publish
 * 26  short replies the message expects
 * 28  int   size of each reply
 * 32  int   index of the node that sent the message
 * 36  int   reserved
 * </pre>
 */
final class Payload {

    static final int HEADER_BYTES = 40;
    static final int MAX_FLOWS = 4095;
    static final byte MESSAGE = 0;
    static final byte REPLY = 1;

    private static final int MAGIC = 0x4D4F5442;

    final int flow;
    final byte kind;
    final int replyPriority;
    final long sequence;
    final long intended;
    final int index;
    final int replies;
    final int replyBytes;
    final int origin;

    Payload(final int flow, final byte kind, final int replyPriority, final long sequence,
            final long intended, final int index, final int replies, final int replyBytes,
            final int origin) {
        this.flow = flow;
        this.kind = kind;
        this.replyPriority = replyPriority;
        this.sequence = sequence;
        this.intended = intended;
        this.index = index;
        this.replies = replies;
        this.replyBytes = replyBytes;
        this.origin = origin;
    }

    /**
     * @param size The total message size; at least {@link #HEADER_BYTES}.
     * @return The message bytes.
     */
    ByteBuffer encode(final int size) {
        final ByteBuffer buffer = ByteBuffer.allocate(Math.max(size, HEADER_BYTES));
        buffer.putInt(MAGIC);
        buffer.putShort((short) flow);
        buffer.put(kind);
        buffer.put((byte) replyPriority);
        buffer.putLong(sequence);
        buffer.putLong(intended);
        buffer.putShort((short) index);
        buffer.putShort((short) replies);
        buffer.putInt(replyBytes);
        buffer.putInt(origin);
        buffer.putInt(0);
        buffer.clear();
        return buffer;
    }

    /**
     * @param bytes Message bytes from position to limit; not consumed.
     * @return The header, or null if the bytes are not a harness message.
     */
    static Payload decode(final ByteBuffer bytes) {
        if (bytes.remaining() < HEADER_BYTES) {
            return null;
        }
        final int p = bytes.position();
        if (bytes.getInt(p) != MAGIC) {
            return null;
        }
        return new Payload(bytes.getShort(p + 4) & 0xffff, bytes.get(p + 6),
                bytes.get(p + 7) & 0xff, bytes.getLong(p + 8), bytes.getLong(p + 16),
                bytes.getShort(p + 24) & 0xffff, bytes.getShort(p + 26) & 0xffff,
                bytes.getInt(p + 28), bytes.getInt(p + 32));
    }

    /**
     * @return A key unique to one message (not reply) to one target.
     */
    long key() {
        return key(flow, sequence, index);
    }

    static long key(final int flow, final long sequence, final int index) {
        return ((long) flow << 52) | ((sequence & 0xFFFFFFFFFFL) << 12) | (index & 0xFFF);
    }

    /**
     * @return A key unique to one message, whatever its targets.
     */
    long exchangeKey() {
        return key(flow, sequence, 0);
    }
}
