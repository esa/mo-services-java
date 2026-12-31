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

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.chain.Link;

/**
 * One MAL/TCP connection as a {@link Link}: writes frames to the socket and reads
 * length-delimited frames from it on a dedicated reader thread.
 *
 * <p>
 * <b>Framing.</b> The MAL TCP/IP binding header begins with a 4-byte big-endian
 * total length (including those 4 bytes), written by the header encoding. The
 * link neither adds nor removes framing: it writes exactly the bytes it is
 * given, and on the way in it uses that length field to cut the byte stream into
 * whole frames, each handed up including its length field. The bytes on the
 * wire are therefore exactly those the encoder produced.
 *
 * <p>
 * <b>Defensive checks.</b> An outbound frame whose length field disagrees with
 * its size is rejected before anything is written, since it would desynchronise
 * the peer's reader for every later message. An inbound length below 4 (or
 * negative) is malformed and closes the connection. By default any positive
 * length the format allows is accepted, as in the existing transport, so large
 * messages work; an optional maximum closes the connection on anything larger.
 * The memory for a frame is reserved as its data arrives, so a peer that only
 * declares a large frame does not use it up.
 *
 * <p>
 * <b>Compression.</b> A link created with a compression level compresses what
 * it sends: it writes {@link #COMPRESSED_STREAM} (the octets
 * {@code 00 00 00 01}, a length that no frame can have), then a zlib stream
 * (RFC 1950) of its frames, flushed (Z_SYNC_FLUSH) after each frame so that the
 * peer can read the frame at once while the compression history carries
 * across frames. On the way in, a stream that starts with
 * {@link #COMPRESSED_STREAM} is decompressed; any other stream is read as is.
 * Each direction of a connection is compressed or not independently. A peer
 * that does not support compression rejects the marker as an invalid frame
 * length and closes the connection.
 *
 * <p>
 * {@link #send} is thread-safe (writes are serialised, so two frames never
 * interleave); in a {@code Chain} the egress writer is its only caller anyway.
 */
final class TCPIPLink implements Link {

    static final int LENGTH_FIELD_BYTES = 4;
    /**
     * The first four octets of a compressed stream, read as a length: below
     * {@link #LENGTH_FIELD_BYTES}, so no uncompressed stream starts with them.
     */
    static final int COMPRESSED_STREAM = 1;
    /**
     * The level of a link that does not compress.
     */
    static final int NO_COMPRESSION = -1;
    private static final int COMPRESSION_BUFFER_BYTES = 8192;
    /**
     * The memory reserved for a larger frame before any of its data arrives.
     */
    private static final int FIRST_READ_BYTES = 65536;
    private static final Logger LOGGER = Logger.getLogger(TCPIPLink.class.getName());

    private final Socket socket;
    private final DataOutputStream out;
    private final BufferedInputStream bufferedIn;
    private final Deflater deflater;
    /**
     * The stream frames are read from; read and replaced by the reader thread
     * only.
     */
    private DataInputStream in;
    private Inflater inflater;
    private boolean firstRead = true;
    private final URI remote;
    private final URI local;
    private final String localHostAddress;
    private final int maxFrameBytes;
    private final TCPIPLinkDriver driver;
    private final Object writeLock = new Object();
    private final AtomicBoolean closed = new AtomicBoolean(false);

    TCPIPLink(final Socket socket, final int maxFrameBytes, final TCPIPLinkDriver driver)
            throws IOException {
        this(socket, maxFrameBytes, NO_COMPRESSION, driver);
    }

    /**
     * @param socket The connected socket.
     * @param maxFrameBytes The largest frame accepted from the peer.
     * @param compressionLevel The level (1 to 9) at which the frames sent are
     * compressed, or {@link #NO_COMPRESSION}.
     * @param driver The driver of the link.
     * @throws IOException If the socket's streams cannot be opened.
     */
    TCPIPLink(final Socket socket, final int maxFrameBytes, final int compressionLevel,
            final TCPIPLinkDriver driver) throws IOException {
        this.socket = socket;
        this.maxFrameBytes = maxFrameBytes;
        this.driver = driver;
        final BufferedOutputStream bufferedOut = new BufferedOutputStream(socket.getOutputStream());
        if (compressionLevel == NO_COMPRESSION) {
            this.deflater = null;
            this.out = new DataOutputStream(bufferedOut);
        } else {
            // Sent with the first frame.
            new DataOutputStream(bufferedOut).writeInt(COMPRESSED_STREAM);
            this.deflater = new Deflater(compressionLevel);
            this.out = new DataOutputStream(new DeflaterOutputStream(bufferedOut, deflater,
                    COMPRESSION_BUFFER_BYTES, true));
        }
        this.bufferedIn = new BufferedInputStream(socket.getInputStream());
        this.in = new DataInputStream(bufferedIn);
        this.remote = new URI(TCPIPLinkDriver.SCHEME + socket.getInetAddress().getHostAddress()
                + ":" + socket.getPort());
        // Resolved once: the socket's address getters take its internal state
        // lock, which every read and write also takes.
        this.localHostAddress = socket.getLocalAddress().getHostAddress();
        this.local = new URI(TCPIPLinkDriver.SCHEME + localHostAddress + ":"
                + socket.getLocalPort());
    }

    /**
     * @return The connection's socket, for its settings.
     */
    Socket socket() {
        return socket;
    }

    @Override
    public void send(final ByteBuffer frame) throws MALException {
        if (closed.get()) {
            throw new MALException("TCP link to " + remote + " is closed");
        }
        final int size = frame.remaining();
        if (size < LENGTH_FIELD_BYTES) {
            throw new MALException("Frame of " + size + " bytes is shorter than its length field");
        }
        final int declared = frame.getInt(frame.position());
        if (declared != size) {
            throw new MALException("Frame length field says " + declared
                    + " bytes but the frame has " + size);
        }
        try {
            synchronized (writeLock) {
                if (frame.hasArray()) {
                    out.write(frame.array(), frame.arrayOffset() + frame.position(), size);
                } else {
                    final byte[] copy = new byte[size];
                    frame.duplicate().get(copy);
                    out.write(copy);
                }
                out.flush();
            }
        } catch (IOException ex) {
            close();
            throw new MALException("TCP write to " + remote + " failed", ex);
        }
    }

    @Override
    public URI remote() {
        return remote;
    }

    /**
     * @return The local endpoint of the connection, {@code maltcp://host:port}.
     */
    URI local() {
        return local;
    }

    /**
     * @return The local IP address of the connection.
     */
    String localHostAddress() {
        return localHostAddress;
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            try {
                socket.close();
            } catch (IOException ex) {
                LOGGER.log(Level.FINE, "Error closing TCP link to " + remote, ex);
            }
            if (deflater != null) {
                // After any write in progress, which the closed socket ends.
                synchronized (writeLock) {
                    deflater.end();
                }
            }
            driver.linkClosed(this);
        }
    }

    @Override
    public boolean isClosed() {
        return closed.get();
    }

    /**
     * Starts the reader thread, which hands every complete frame to the driver
     * until the connection ends.
     */
    void startReading() {
        final Thread reader = new Thread(this::readLoop, "maltcp-reader-" + remote);
        reader.setDaemon(true);
        reader.start();
    }

    private void readLoop() {
        try {
            ByteBuffer frame;
            while ((frame = readFrame()) != null) {
                driver.deliver(this, frame);
            }
        } catch (IOException ex) {
            if (!closed.get()) {
                LOGGER.log(Level.WARNING, "TCP link to " + remote + " failed while reading", ex);
            }
        } finally {
            close();
            if (inflater != null) {
                inflater.end();
            }
        }
    }

    /**
     * @return The next whole frame, or null at a clean end of stream (the peer
     * closed between frames).
     * @throws IOException On a read error, a stream that ends mid-frame, an
     * invalid length field, or a frame longer than the maximum.
     */
    private ByteBuffer readFrame() throws IOException {
        Integer read = readLength();
        if (firstRead) {
            firstRead = false;
            if (read != null && read == COMPRESSED_STREAM) {
                inflater = new Inflater();
                in = new DataInputStream(new InflaterInputStream(bufferedIn, inflater,
                        COMPRESSION_BUFFER_BYTES));
                read = readLength();
            }
        }
        if (read == null) {
            return null;
        }
        final int length = read;
        if (length < LENGTH_FIELD_BYTES) {
            throw new IOException("Invalid frame length " + length + " from " + remote);
        }
        if (length > maxFrameBytes) {
            throw new IOException("Refused a message of " + length + " bytes from " + remote
                    + ": the maximum is " + maxFrameBytes);
        }
        byte[] data = new byte[Math.min(length, FIRST_READ_BYTES)];
        data[0] = (byte) (length >>> 24);
        data[1] = (byte) (length >>> 16);
        data[2] = (byte) (length >>> 8);
        data[3] = (byte) length;
        int size = LENGTH_FIELD_BYTES;
        while (size < length) {
            if (size == data.length) {
                // The data keeps arriving, so make room for as much again
                data = Arrays.copyOf(data, (int) Math.min(length, 2L * size));
            }
            final int count = in.read(data, size, data.length - size);
            if (count < 0) {
                throw new EOFException("The stream ended after " + size + " of the " + length
                        + " bytes of a frame");
            }
            size += count;
        }
        return ByteBuffer.wrap(data);
    }

    /**
     * @return The next length field, or null at a clean end of stream.
     * @throws IOException On a read error.
     */
    private Integer readLength() throws IOException {
        try {
            return in.readInt();
        } catch (EOFException ex) {
            return null;
        }
    }
}
