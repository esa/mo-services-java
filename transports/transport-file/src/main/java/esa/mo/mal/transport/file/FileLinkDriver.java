/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO File Transport Framework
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
package esa.mo.mal.transport.file;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.InboundSink;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.LinkDriver;

/**
 * A link driver whose frames are files: each frame sent is written to the
 * outgoing directory as one file, and each file addressed to this driver that
 * appears in the incoming directory is received as one frame.
 *
 * <p>
 * <b>File names.</b> A frame for the transport at address {@code D}, sent by
 * the transport at address {@code S}, is the file
 * {@code CCSDS_FILE_TRANSPORT_D#S#N.msg}, where {@code N} is the sender's
 * sequence number. Addresses cannot contain {@code #}, so a receiver selects
 * exactly the files whose name starts with {@code CCSDS_FILE_TRANSPORT_<own
 * address>#}. A file is first written under a temporary name ending in
 * {@code .tmp} and then renamed, so a receiver never reads a partly written
 * file.
 *
 * <p>
 * <b>Order.</b> A sender numbers its files from the time it started, in
 * microseconds, so its numbers keep increasing across restarts. The receiver
 * reads the files of each sender in that order.
 *
 * <p>
 * <b>Reception.</b> The incoming directory is scanned whenever the file system
 * reports a change in it, and at least once per poll interval, which covers
 * file systems that report no changes (for example network file systems). A
 * file is deleted once read, unless the transport keeps files; a kept file is
 * not read again by this driver.
 *
 * <p>
 * Capabilities: one file per frame (FRAMED); read in order per sender
 * (ORDERED); a written file stays until it is read (RELIABLE). A link is one
 * way: replies are written as files to the sender's address.
 */
final class FileLinkDriver implements LinkDriver {

    /**
     * The prefix of every message file name.
     */
    static final String FILE_PREFIX = "CCSDS_FILE_TRANSPORT_";
    /**
     * The separator between the parts of a message file name.
     */
    static final char SEPARATOR = '#';
    private static final String MESSAGE_SUFFIX = ".msg";
    private static final String TEMPORARY_SUFFIX = ".tmp";
    private static final Logger LOGGER = Logger.getLogger(FileLinkDriver.class.getName());

    private final Path incoming;
    private final Path outgoing;
    private final String address;
    private final String uriPrefix;
    private final boolean deleteFiles;
    private final long pollMillis;
    private final int maxMessageBytes;
    private final AtomicLong sequence = new AtomicLong(
            TimeUnit.MILLISECONDS.toMicros(System.currentTimeMillis()));
    private final Map<String, Link> senders = new ConcurrentHashMap<String, Link>();
    private final Set<String> kept = new HashSet<String>();
    private volatile WatchService watcher;
    private volatile Thread reader;
    private volatile boolean closed;

    /**
     * @param incoming The directory files addressed to this driver appear in.
     * @param outgoing The directory files are written to.
     * @param address This driver's address; must not contain {@code #} or a
     * path separator.
     * @param uriPrefix The prefix of the transport's URIs before an address
     * (for example {@code malfile://}).
     * @param deleteFiles True to delete each file once read.
     * @param pollMillis The longest time between two scans of the incoming
     * directory, in milliseconds.
     * @param maxMessageBytes The bytes of the longest message to receive; the
     * file of a longer one is not read.
     * @throws MALException If the address is not valid.
     */
    FileLinkDriver(final Path incoming, final Path outgoing, final String address,
            final String uriPrefix, final boolean deleteFiles, final long pollMillis,
            final int maxMessageBytes) throws MALException {
        checkAddress(address);
        this.incoming = incoming;
        this.outgoing = outgoing;
        this.address = address;
        this.uriPrefix = uriPrefix;
        this.deleteFiles = deleteFiles;
        this.pollMillis = pollMillis;
        this.maxMessageBytes = maxMessageBytes;
    }

    /**
     * Checks that an address can be part of a file name.
     *
     * @param address The address.
     * @throws MALException If it is empty or contains {@code #}, {@code /} or
     * {@code \}.
     */
    static void checkAddress(final String address) throws MALException {
        if (address == null || address.isEmpty() || address.indexOf(SEPARATOR) >= 0
                || address.indexOf('/') >= 0 || address.indexOf('\\') >= 0) {
            throw new MALException("Invalid file transport address (it must be non-empty and"
                    + " contain no '#', '/' or '\\'): " + address);
        }
    }

    @Override
    public String protocol() {
        return "file";
    }

    @Override
    public CapabilitySet capabilities() {
        return CapabilitySet.of(Capability.FRAMED, Capability.ORDERED, Capability.RELIABLE);
    }

    @Override
    public Link connect(final URI remote, final Map<String, ?> properties) throws MALException {
        final String value = remote.getValue();
        if (value == null || !value.startsWith(uriPrefix)) {
            throw new MALException("Not a file transport URI: " + value);
        }
        String destination = value.substring(uriPrefix.length());
        final int slash = destination.indexOf('/');
        if (slash >= 0) {
            destination = destination.substring(0, slash);
        }
        checkAddress(destination);
        return new OutgoingLink(remote, destination);
    }

    @Override
    public synchronized void listen(final InboundSink sink) throws MALException {
        if (reader != null) {
            throw new MALException("The file link driver is already listening");
        }
        try {
            Files.createDirectories(incoming);
            Files.createDirectories(outgoing);
            watcher = incoming.getFileSystem().newWatchService();
            incoming.register(watcher, StandardWatchEventKinds.ENTRY_CREATE,
                    StandardWatchEventKinds.ENTRY_MODIFY);
        } catch (IOException ex) {
            throw new MALException("Cannot watch the directory " + incoming, ex);
        }
        final Thread thread = new Thread(() -> read(sink), "File_Link_Reader");
        thread.setDaemon(true);
        reader = thread;
        thread.start();
    }

    @Override
    public synchronized void close() {
        closed = true;
        final WatchService service = watcher;
        if (service != null) {
            try {
                service.close();
            } catch (IOException ex) {
                LOGGER.log(Level.FINE, "Error closing the directory watcher", ex);
            }
        }
        final Thread thread = reader;
        if (thread != null) {
            thread.interrupt();
        }
    }

    /**
     * The reader thread: scans the incoming directory, then waits for a change
     * in it or for the poll interval to pass.
     */
    private void read(final InboundSink sink) {
        while (!closed) {
            scan(sink);
            try {
                final WatchKey key = watcher.poll(pollMillis, TimeUnit.MILLISECONDS);
                if (key != null) {
                    key.pollEvents();
                    key.reset();
                }
            } catch (InterruptedException ex) {
                return;
            } catch (RuntimeException ex) {
                // The watch service was closed.
                return;
            }
        }
    }

    /**
     * Receives every complete file addressed to this driver, each sender's
     * files in their sequence order.
     */
    private void scan(final InboundSink sink) {
        final String ownPrefix = FILE_PREFIX + address + SEPARATOR;
        final List<MessageFile> found = new ArrayList<MessageFile>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(incoming,
                FILE_PREFIX + "*" + MESSAGE_SUFFIX)) {
            for (final Path entry : entries) {
                final String name = entry.getFileName().toString();
                if (name.startsWith(ownPrefix) && !isKept(name)) {
                    final MessageFile file = MessageFile.parse(entry, name, ownPrefix.length());
                    if (file != null) {
                        found.add(file);
                    } else {
                        // Reported once: it is then skipped like a kept file.
                        LOGGER.log(Level.WARNING, "Ignoring a file with a malformed name: {0}", name);
                        keep(name);
                    }
                }
            }
        } catch (IOException ex) {
            LOGGER.log(Level.WARNING, "Cannot list the directory " + incoming, ex);
            return;
        }
        found.sort(null);
        for (final MessageFile file : found) {
            if (closed) {
                return;
            }
            receive(sink, file);
        }
    }

    private void receive(final InboundSink sink, final MessageFile file) {
        final byte[] frame;
        try {
            final long size = Files.size(file.path);
            if (size > maxMessageBytes) {
                LOGGER.log(Level.WARNING, "Refused a message of " + size + " bytes from "
                        + file.sender + ": the maximum is " + maxMessageBytes);
                frame = null;
            } else {
                frame = Files.readAllBytes(file.path);
            }
        } catch (IOException ex) {
            LOGGER.log(Level.WARNING, "Cannot read " + file.path, ex);
            return;
        }
        if (deleteFiles) {
            try {
                Files.deleteIfExists(file.path);
            } catch (IOException ex) {
                // Delivered all the same; it is kept rather than read twice.
                LOGGER.log(Level.WARNING, "Cannot delete " + file.path, ex);
                keep(file.name);
            }
        } else {
            keep(file.name);
        }
        if (frame == null) {
            return;
        }
        final Link source = senders.computeIfAbsent(file.sender,
                sender -> new IncomingLink(new URI(uriPrefix + sender)));
        sink.onFrame(source, ByteBuffer.wrap(frame));
    }

    private synchronized boolean isKept(final String name) {
        return kept.contains(name);
    }

    private synchronized void keep(final String name) {
        kept.add(name);
    }

    /**
     * A message file found in the incoming directory, ordered by sender and
     * sequence number.
     */
    private static final class MessageFile implements Comparable<MessageFile> {

        final Path path;
        final String name;
        final String sender;
        final long sequence;

        private MessageFile(final Path path, final String name, final String sender,
                final long sequence) {
            this.path = path;
            this.name = name;
            this.sender = sender;
            this.sequence = sequence;
        }

        /**
         * @return The file, or null if its name after the receiver's prefix is
         * not {@code <sender>#<sequence>.msg}.
         */
        static MessageFile parse(final Path path, final String name, final int prefixLength) {
            final String rest = name.substring(prefixLength, name.length() - MESSAGE_SUFFIX.length());
            final int separator = rest.lastIndexOf(SEPARATOR);
            if (separator <= 0) {
                return null;
            }
            try {
                return new MessageFile(path, name, rest.substring(0, separator),
                        Long.parseLong(rest.substring(separator + 1)));
            } catch (NumberFormatException ex) {
                return null;
            }
        }

        @Override
        public int compareTo(final MessageFile other) {
            final int bySender = sender.compareTo(other.sender);
            return (bySender != 0) ? bySender : Long.compare(sequence, other.sequence);
        }

        @Override
        public boolean equals(final Object other) {
            return (other instanceof MessageFile) && name.equals(((MessageFile) other).name);
        }

        @Override
        public int hashCode() {
            return name.hashCode();
        }
    }

    /**
     * The link to one destination: each frame becomes one file.
     */
    private final class OutgoingLink implements Link {

        private final URI remote;
        private final String destination;

        OutgoingLink(final URI remote, final String destination) {
            this.remote = remote;
            this.destination = destination;
        }

        @Override
        public void send(final ByteBuffer frame) throws MALException {
            if (closed) {
                throw new MALException("The file link driver is closed");
            }
            final String name = FILE_PREFIX + destination + SEPARATOR + address + SEPARATOR
                    + sequence.getAndIncrement();
            final Path temporary = outgoing.resolve(name + TEMPORARY_SUFFIX);
            final Path target = outgoing.resolve(name + MESSAGE_SUFFIX);
            try {
                Files.write(temporary, toBytes(frame), StandardOpenOption.CREATE_NEW,
                        StandardOpenOption.WRITE);
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (FileAlreadyExistsException ex) {
                throw new MALException("A message file of the same name exists: " + target, ex);
            } catch (IOException ex) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ignored) {
                    // the original failure is reported
                }
                throw new MALException("Cannot write the message file " + target, ex);
            }
        }

        @Override
        public URI remote() {
            return remote;
        }

        @Override
        public void close() {
            // nothing held open
        }
    }

    /**
     * Stands for a sender of received files.
     */
    private static final class IncomingLink implements Link {

        private final URI remote;

        IncomingLink(final URI remote) {
            this.remote = remote;
        }

        @Override
        public void send(final ByteBuffer frame) throws MALException {
            throw new MALException("Files are sent through a link to the destination");
        }

        @Override
        public URI remote() {
            return remote;
        }

        @Override
        public void close() {
            // nothing held open
        }
    }

    private static byte[] toBytes(final ByteBuffer frame) {
        final byte[] bytes = new byte[frame.remaining()];
        frame.duplicate().get(bytes);
        return bytes;
    }
}
