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
package esa.mo.testbed.transport;

import java.nio.ByteBuffer;
import java.util.SplittableRandom;

/**
 * Test frames whose content can be checked on arrival: an 8-byte header
 * (sender, sequence) followed by bytes derived from the header, so a frame that
 * is truncated, corrupted or mixed with another is detected.
 */
final class TestBytes {

    static final int HEADER_BYTES = 8;

    private TestBytes() {
    }

    /**
     * @return Bytes of the given size derived from a seed (no header).
     */
    static byte[] pattern(final int size, final long seed) {
        final byte[] bytes = new byte[size];
        new SplittableRandom(seed).nextBytes(bytes);
        return bytes;
    }

    /**
     * @return A checkable frame of at least {@link #HEADER_BYTES} bytes.
     */
    static byte[] tagged(final int sender, final int sequence, final int size) {
        final int total = Math.max(size, HEADER_BYTES);
        final ByteBuffer buffer = ByteBuffer.allocate(total);
        buffer.putInt(sender).putInt(sequence);
        buffer.put(pattern(total - HEADER_BYTES, seed(sender, sequence)));
        return buffer.array();
    }

    static int sender(final byte[] bytes) {
        return ByteBuffer.wrap(bytes).getInt(0);
    }

    static int sequence(final byte[] bytes) {
        return ByteBuffer.wrap(bytes).getInt(4);
    }

    /**
     * @return True if the bytes after the header match the header.
     */
    static boolean intact(final byte[] bytes) {
        if (bytes.length < HEADER_BYTES) {
            return false;
        }
        final byte[] expected = pattern(bytes.length - HEADER_BYTES,
                seed(sender(bytes), sequence(bytes)));
        for (int i = 0; i < expected.length; i++) {
            if (bytes[HEADER_BYTES + i] != expected[i]) {
                return false;
            }
        }
        return true;
    }

    private static long seed(final int sender, final int sequence) {
        return ((long) sender << 32) ^ (sequence & 0xffffffffL) ^ 0x5DEECE66DL;
    }
}
