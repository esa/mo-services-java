/* ----------------------------------------------------------------------------
 * Copyright (C) 2013      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO Binary encoder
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
package esa.mo.mal.encoder.binary.base;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.ref.Cleaner;
import java.nio.charset.Charset;
import java.util.Arrays;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.encoding.BufferHolder;
import org.ccsds.moims.mo.mal.encoding.Decoder;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Duration;
import org.ccsds.moims.mo.mal.structures.Element;
import org.ccsds.moims.mo.mal.structures.Enumeration;
import org.ccsds.moims.mo.mal.structures.FineTime;
import org.ccsds.moims.mo.mal.structures.Time;

/**
 * Implements the MALDecoder interface for a binary encoding.
 */
public abstract class BaseBinaryDecoder extends Decoder {

    private static final Logger LOGGER = Logger.getLogger(BaseBinaryDecoder.class.getName());
    protected static final Charset UTF8_CHARSET = Charset.forName("UTF-8");
    protected static final int BLOCK_SIZE = 65536;
    // The largest array the JVM will allocate: HotSpot rejects sizes within a
    // few bytes of Integer.MAX_VALUE with "Requested array size exceeds VM
    // limit", so a byte-array-backed Blob is capped here and larger ones spool.
    private static final int MAX_ARRAY_SIZE = Integer.MAX_VALUE - 8;
    // Deletes the temporary file of a spooled Blob once the Blob is collected.
    private static final Cleaner TEMPORARY_FILES = Cleaner.create();

    protected final BinaryTimeHandler timeHandler;

    /**
     * Constructor allowing child classes to use own BufferHolder
     *
     * @param src Source buffer holder to use.
     * @param timeHandler Time handler to use.
     */
    protected BaseBinaryDecoder(final BufferHolder src, final BinaryTimeHandler timeHandler) {
        super(src);
        this.timeHandler = timeHandler;
    }

    @Override
    public byte[] getRemainingEncodedData() throws MALException {
        BaseBinaryBufferHolder dSourceBuffer = (BaseBinaryBufferHolder) sourceBuffer;
        return Arrays.copyOfRange(dSourceBuffer.buf.buf, dSourceBuffer.buf.offset,
                dSourceBuffer.buf.contentLength);
    }

    @Override
    public byte[] takeRemainingEncodedData() throws MALException {
        return ((BaseBinaryBufferHolder) sourceBuffer).buf.takeRemaining();
    }

    @Override
    public Duration decodeDuration() throws MALException {
        return timeHandler.decodeDuration((BaseBinaryBufferHolder) sourceBuffer);
    }

    @Override
    public Time decodeTime() throws MALException {
        return timeHandler.decodeTime((BaseBinaryBufferHolder) sourceBuffer);
    }

    @Override
    public FineTime decodeFineTime() throws MALException {
        return timeHandler.decodeFineTime((BaseBinaryBufferHolder) sourceBuffer);
    }

    @Override
    public Element decodeEnumeration(Enumeration enumeration) throws MALException {
        int enumSize = enumeration.getEnumSize();

        if (enumSize < 256) {
            return enumeration.fromValue((int) this.decodeUOctet().getValue());
        } else if (enumSize < 65536) {
            return enumeration.fromValue(this.decodeUShort().getValue());
        }

        throw new MALException("The Enumeration could not be decoded!");
    }

    /**
     * Decodes a Blob whose body is preceded by a 64-bit length (see the matching
     * {@code writeStream} in the encoder). Bodies that fit in a single byte array
     * are returned as a byte-array-backed Blob; larger ones are spooled to a
     * temporary file and returned as a file-backed Blob, so a Blob above 2 GB is
     * never held in memory. The file is deleted once the Blob is garbage
     * collected, and at the latest when the JVM exits normally.
     *
     * @return the decoded Blob.
     * @throws MALException if the Blob could not be decoded.
     */
    @Override
    public Blob decodeBlob() throws MALException {
        final long length = sourceBuffer.readUnsignedLong();

        if (length <= MAX_ARRAY_SIZE) {
            return new Blob(sourceBuffer.readBytes((int) length));
        }

        // Too large for a single byte array: spool the body to a temporary file.
        final File tmp;
        try {
            tmp = File.createTempFile("mal-blob-", ".bin");
        } catch (IOException ex) {
            throw new MALException("Unable to spool a large Blob to a temporary file", ex);
        }
        tmp.deleteOnExit();
        try (OutputStream os = new java.io.BufferedOutputStream(new FileOutputStream(tmp))) {
            getBufferHolder().getBuf().readBytesInto(os, length);
        } catch (MALException | RuntimeException ex) {
            tmp.delete();
            throw ex;
        } catch (IOException ex) {
            tmp.delete();
            throw new MALException("Unable to spool a large Blob to a temporary file", ex);
        }
        final Blob blob = new Blob(tmp);
        TEMPORARY_FILES.register(blob, tmp::delete);
        return blob;
    }

    /**
     * Returns the source buffer.
     *
     * @return The source buffer.
     */
    public BaseBinaryBufferHolder getBufferHolder() {
        return (BaseBinaryBufferHolder) sourceBuffer;
    }

    /**
     * Returns the time handler.
     *
     * @return The time handler.
     */
    public BinaryTimeHandler getTimeHandler() {
        return timeHandler;
    }

    /**
     * Internal class that is used to hold the byte buffer. Derived classes
     * should extend this (and replace it in the constructors).
     */
    public static abstract class BaseBinaryBufferHolder extends BufferHolder {

        protected final BaseBinaryInputReader buf;

        /**
         * Constructor.
         *
         * @param is Input stream to read from.
         * @param buf Source buffer to use.
         * @param offset Buffer offset to read from next.
         * @param length Length of readable data held in the array, which may be
         * larger.
         */
        public BaseBinaryBufferHolder(final java.io.InputStream is,
                final byte[] buf, final int offset, final int length) {
            super();
            this.buf = new BaseBinaryInputReader(is, buf, offset, length);
        }

        /**
         * Constructor allowing child classes to introduce its own input reader
         *
         * @param buf Source buffer to use.
         */
        protected BaseBinaryBufferHolder(final BaseBinaryInputReader buf) {
            super();
            this.buf = buf;
        }

        public BaseBinaryInputReader getBuf() {
            return buf;
        }

        @Override
        public String readString() throws MALException {
            final int len = readUnsignedInt();

            if (len >= 0) {
                buf.checkBuffer(len);

                final String s = new String(buf.buf, buf.offset, len, UTF8_CHARSET);
                buf.offset += len;
                return s;
            }
            throw new MALException("The text cannot be read, its length is " + len);
        }

        @Override
        public byte read8() throws MALException {
            return buf.get8();
        }

        @Override
        public byte[] readBytes() throws MALException {
            return readBytes(readUnsignedInt());
        }

        @Override
        public boolean readBool() throws MALException {
            return !(read8() == 0);
        }

        @Override
        public boolean readIsNotNull() throws MALException {
            return readBool();
        }

        @Override
        public float readFloat() throws MALException {
            return Float.intBitsToFloat(readSignedInt());
        }

        @Override
        public double readDouble() throws MALException {
            return Double.longBitsToDouble(readSignedLong());
        }

        @Override
        public byte[] readBytes(final int size) throws MALException {
            return buf.directGetBytes(size);
        }
    }

    protected static class BaseBinaryInputReader {

        protected final java.io.InputStream inputStream;
        protected byte[] buf;
        protected int offset;
        protected int contentLength;
        protected boolean forceRealloc = false;

        /**
         * Constructor.
         *
         * @param is Input stream to read from.
         * @param buf Source buffer to use.
         * @param offset Buffer offset to read from next.
         * @param length Length of readable data held in the array, which may be
         * larger.
         */
        public BaseBinaryInputReader(final java.io.InputStream is,
                final byte[] buf, final int offset, final int length) {
            super();
            this.inputStream = is;
            this.buf = buf;
            this.offset = offset;
            this.contentLength = length;
        }

        public void setForceRealloc(boolean forceRealloc) {
            this.forceRealloc = forceRealloc;
        }

        public byte get8() throws MALException {
            checkBuffer(1);

            return buf[offset++];
        }

        public byte[] directGetBytes(final int size) throws MALException {
            if (size >= 0) {
                checkBuffer(size);

                final byte[] v = Arrays.copyOfRange(buf, offset, offset + size);
                offset += size;
                return v;
            }

            throw new IllegalArgumentException("Size must not be negative");
        }

        /**
         * Takes the data that is not read yet: the loaded data, and the rest of
         * the input stream.
         *
         * @return The data.
         * @throws MALException If the input stream cannot be read.
         */
        byte[] takeRemaining() throws MALException {
            final ByteArrayOutputStream remaining = new ByteArrayOutputStream();
            if (buf != null) {
                remaining.write(buf, offset, contentLength - offset);
                offset = contentLength;
            }
            if (inputStream != null) {
                try {
                    inputStream.transferTo(remaining);
                } catch (IOException ex) {
                    throw new MALException("Unable to read the rest of the source stream", ex);
                }
            }
            return remaining.toByteArray();
        }

        /**
         * Streams exactly {@code length} bytes to the given output without holding
         * them all in memory. Any bytes already buffered are drained first, then
         * the remainder is read straight from the input stream in chunks. Used to
         * spool a Blob that is too large to fit in a single byte array.
         *
         * @param out the output to write the bytes to.
         * @param length the number of bytes to stream.
         * @throws MALException if the bytes could not be read or written.
         */
        public void readBytesInto(final OutputStream out, final long length) throws MALException {
            long remaining = length;
            try {
                // Drain whatever is already buffered.
                if (buf != null && offset < contentLength) {
                    final int fromBuf = (int) Math.min(contentLength - offset, remaining);
                    out.write(buf, offset, fromBuf);
                    offset += fromBuf;
                    remaining -= fromBuf;
                }

                if (remaining > 0 && inputStream == null) {
                    throw new MALException("Unable to read " + remaining + " more bytes: "
                            + "the buffer is exhausted and there is no input stream");
                }

                // Stream the rest straight from the input stream in fixed chunks.
                final byte[] chunk = new byte[BLOCK_SIZE];
                while (remaining > 0) {
                    final int toRead = (int) Math.min(chunk.length, remaining);
                    final int read = inputStream.read(chunk, 0, toRead);
                    if (read < 0) {
                        throw new MALException("End of stream while reading the Blob body; "
                                + remaining + " bytes were missing");
                    }
                    out.write(chunk, 0, read);
                    remaining -= read;
                }
            } catch (IOException ex) {
                throw new MALException("Unable to stream the Blob body from the source", ex);
            }
        }

        /**
         * Ensures that we have loaded enough buffer from the input stream (if
         * we are stream based) for the next read.
         *
         * @param requiredLength number of bytes required.
         * @throws MALException if there is an error reading from the stream
         */
        public void checkBuffer(final int requiredLength) throws MALException {
            if (null != inputStream) {
                int existingContentRemaining = 0;
                int existingBufferLength = 0;

                // have we got any loaded data currently
                if (null != this.buf) {
                    existingContentRemaining = this.contentLength - this.offset;
                    existingBufferLength = this.buf.length;
                }

                // check to see if currently loaded data covers the required data size
                if (existingContentRemaining < requiredLength) {
                    LOGGER.log(Level.FINER,
                            "Not enought bytes available. Expecting {0}",
                            requiredLength);

                    // ok, check to see if we have enough space left in the 
                    // current buffer for what we need to load
                    if ((existingBufferLength - this.offset) < requiredLength) {
                        byte[] destBuf = this.buf;

                        // its not big enough, we need to check if we need a 
                        // bigger buffer or in case we know the existing
                        // buffer is still required.
                        if (forceRealloc || (existingBufferLength < requiredLength)) {
                            // we do, so allocate one
                            bufferRealloced(existingBufferLength);
                            destBuf = new byte[nextBufferSize(requiredLength, existingContentRemaining)];
                        }

                        // this either shifts the existing contents to the start 
                        // of the old buffer, or copies it into the new buffer
                        // NOTE: this is faster than System.arraycopy, as that 
                        // performs argument type checks
                        for (int i = 0; i < existingContentRemaining; ++i) {
                            destBuf[i] = this.buf[this.offset + i];
                        }

                        // the start of the data in the buffer has moved to zero now
                        this.buf = destBuf;
                        this.offset = 0;
                        this.contentLength = existingContentRemaining;
                    }

                    try {
                        // A stream read may return fewer bytes than requested.
                        while (this.contentLength - this.offset < requiredLength) {
                            if (this.contentLength == this.buf.length) {
                                // The data keeps arriving, so make room for more of it
                                this.buf = Arrays.copyOf(this.buf,
                                        nextBufferSize(requiredLength, this.contentLength));
                            }
                            LOGGER.log(Level.FINER, "Reading from input stream: {0}",
                                    (this.buf.length - this.contentLength));
                            final int read = inputStream.read(this.buf, this.contentLength,
                                    this.buf.length - this.contentLength);
                            LOGGER.log(Level.FINER, "Read from input stream: {0}", read);
                            if (read <= 0) {
                                throw new MALException(
                                        "(1) Unable to read required amount from source stream: no more data.");
                            }
                            this.contentLength += read;
                        }
                    } catch (IOException ex) {
                        throw new MALException(
                                "(2) Unable to read required amount from source stream", ex);
                    }
                }
            } else if (requiredLength > this.contentLength - this.offset) {
                throw new MALException("Unable to read required amount from source buffer");
            }
        }

        /**
         * Returns the size of the next buffer. The sender of the message declares
         * the required length, so the buffer only has room for the data that has
         * arrived, or for twice the data that was read already if that is more.
         *
         * @param requiredLength number of bytes required.
         * @param alreadyRead number of these bytes that were read already.
         * @return the size, which is at least one block.
         * @throws MALException if there is an error reading from the stream
         */
        private int nextBufferSize(final int requiredLength, final int alreadyRead) throws MALException {
            try {
                final long arrived = (long) alreadyRead + inputStream.available();
                final long size = Math.min(requiredLength, Math.max(arrived, 2L * alreadyRead));
                return (int) Math.max(size, BLOCK_SIZE);
            } catch (IOException ex) {
                throw new MALException(
                        "(3) Unable to read required amount from source stream", ex);
            }
        }

        /**
         * Returns the internal byte buffer.
         *
         * @return the byte buffer
         */
        public byte[] getBuf() {
            return buf;
        }

        /**
         * Returns the offset.
         *
         * @return The offset.
         */
        public int getOffset() {
            return offset;
        }

        /**
         * Adds a delta to the internal offset and returns the previous offset
         *
         * @param delta the delta to apply
         * @return the previous offset
         */
        public int shiftOffsetAndReturnPrevious(int delta) {
            int i = offset;
            offset += delta;
            return i;
        }

        /**
         * Notification method that can be used by derived classes to notify
         * them that the internal buffer has been reallocated.
         *
         * @param oldSize the old buffer size
         */
        public void bufferRealloced(int oldSize) {
            // no implementation for standard decoder
        }
    }
}
