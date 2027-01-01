/* ----------------------------------------------------------------------------
 * Copyright (C) 2014      European Space Agency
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

import esa.mo.mal.impl.transport.ChainChannel;
import esa.mo.mal.impl.transport.PeerChannels;
import esa.mo.mal.impl.transport.TransportBinding;
import esa.mo.mal.impl.transport.TransportContext;
import esa.mo.mal.impl.transport.TransportMessage;
import esa.mo.mal.impl.transport.UnreadableMessageLog;
import esa.mo.mal.impl.transport.body.LazyMessageBody;
import esa.mo.mal.impl.transport.chain.ChainSettings;
import java.io.ByteArrayInputStream;
import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.encoding.MALElementInputStream;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.structures.QoSLevel;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.chain.Link;

/**
 * The binding of the MAL to files: each message is written as one
 * file to a directory, and the messages addressed to this transport are read
 * from a directory, which may be the same one. Two transports exchange messages
 * through a directory both can reach (shared, synchronised or carried between
 * them). See {@link FileLinkDriver} for the file names.
 *
 * <p>
 * A message file holds the whole message, header and body, in the encoding
 * configured for the protocol (for example a text encoding, so that message
 * files can be read and written by hand).
 *
 * <p>
 * The incoming directory is read once the first endpoint starts message
 * delivery; message files written before then wait in the directory. A message
 * file read before its own endpoint exists or delivers is discarded, as with
 * other transports, so a receiver should create and start all its endpoints
 * before messages for them arrive.
 *
 * <p>
 * URIs have the form {@code <protocol>://<address>/<endpoint>}. The address is
 * the process name ({@code <pid>@<host>}) unless set; a fixed address keeps the
 * URIs of a provider the same across restarts.
 *
 * <table>
 * <caption>Settings</caption>
 * <tr><th>Property</th><th>Meaning</th><th>Default</th></tr>
 * <tr><td>{@value #INCOMING_DIRECTORY_NAME}</td><td>the directory messages are
 * read from</td><td>the working directory</td></tr>
 * <tr><td>{@value #INCOMING_DIRECTORY_PROPERTY}</td><td>the name of a system
 * property that holds the incoming directory (when the directory itself is not
 * set)</td><td>none</td></tr>
 * <tr><td>{@value #OUTGOING_DIRECTORY_NAME}</td><td>the directory messages are
 * written to</td><td>the incoming directory</td></tr>
 * <tr><td>{@value #OUTGOING_DIRECTORY_PROPERTY}</td><td>the name of a system
 * property that holds the outgoing directory</td><td>none</td></tr>
 * <tr><td>{@value #DELETE_FILES}</td><td>{@code false} to keep each message file
 * once read</td><td>true</td></tr>
 * <tr><td>{@value #ADDRESS}</td><td>this transport's address</td><td>the
 * process name</td></tr>
 * <tr><td>{@value #POLL_INTERVAL}</td><td>the longest time, in milliseconds,
 * between two scans of the incoming directory</td><td>1000</td></tr>
 * </table>
 *
 * <p>
 * The chain settings of {@link ChainSettings} apply under the prefix
 * {@value #PROPERTY_PREFIX}.
 */
public final class FileBinding implements TransportBinding {

    /**
     * Logger
     */
    public static final java.util.logging.Logger RLOGGER
            = Logger.getLogger("org.ccsds.moims.mo.mal.transport.file");
    /**
     * The prefix of the file transport's settings.
     */
    public static final String PROPERTY_PREFIX = "ccsds.mal.transport.file.";
    /**
     * The name of a system property that holds the incoming directory.
     */
    public static final String INCOMING_DIRECTORY_PROPERTY
            = "ccsds.mal.transport.file.incoming.directory.property";
    /**
     * The incoming directory.
     */
    public static final String INCOMING_DIRECTORY_NAME
            = "ccsds.mal.transport.file.incoming.directory.name";
    /**
     * The name of a system property that holds the outgoing directory.
     */
    public static final String OUTGOING_DIRECTORY_PROPERTY
            = "ccsds.mal.transport.file.outgoing.directory.property";
    /**
     * The outgoing directory.
     */
    public static final String OUTGOING_DIRECTORY_NAME
            = "ccsds.mal.transport.file.outgoing.directory.name";
    /**
     * {@code false} to keep message files once read.
     */
    public static final String DELETE_FILES = "ccsds.mal.transport.file.qos.delete";
    /**
     * This transport's address.
     */
    public static final String ADDRESS = "ccsds.mal.transport.file.address";
    /**
     * The longest time, in milliseconds, between two scans of the incoming
     * directory.
     */
    public static final String POLL_INTERVAL = "ccsds.mal.transport.file.pollinterval";
    private static final long DEFAULT_POLL_INTERVAL_MILLIS = 1000;

    private final Path incomingDirectory;
    private final Path outgoingDirectory;
    private final boolean deleteFiles;
    private final String address;
    private final long pollMillis;
    private final ChainSettings chainSettings;
    private TransportContext context;
    private PeerChannels channels;
    private boolean reading;

    /**
     * @param properties The transport's properties (see the settings above);
     * may be null.
     * @throws MALException If a setting has an invalid value.
     */
    public FileBinding(final Map properties) throws MALException {
        this.incomingDirectory = directory(properties, INCOMING_DIRECTORY_NAME,
                INCOMING_DIRECTORY_PROPERTY, Paths.get(System.getProperty("user.dir")));
        this.outgoingDirectory = directory(properties, OUTGOING_DIRECTORY_NAME,
                OUTGOING_DIRECTORY_PROPERTY, incomingDirectory);
        this.deleteFiles = !"false".equalsIgnoreCase(text(properties, DELETE_FILES));
        final String configured = text(properties, ADDRESS);
        this.address = (configured != null) ? configured
                : ManagementFactory.getRuntimeMXBean().getName();
        FileLinkDriver.checkAddress(address);
        final String poll = text(properties, POLL_INTERVAL);
        try {
            this.pollMillis = (poll != null) ? Long.parseLong(poll) : DEFAULT_POLL_INTERVAL_MILLIS;
        } catch (NumberFormatException ex) {
            throw new MALException("Property " + POLL_INTERVAL + " is not a number: " + poll, ex);
        }
        if (pollMillis <= 0) {
            throw new MALException("Property " + POLL_INTERVAL + " must be positive: " + poll);
        }
        this.chainSettings = ChainSettings.parse(properties, PROPERTY_PREFIX);
    }

    @Override
    public char serviceDelimiter() {
        return '/';
    }

    @Override
    public ChainSettings chainSettings() {
        return chainSettings;
    }

    @Override
    public boolean supportsRouting() {
        return false;
    }

    @Override
    public void open(final TransportContext transportContext) throws MALException {
        this.context = transportContext;
        final FileLinkDriver driver = new FileLinkDriver(incomingDirectory, outgoingDirectory,
                address, transportContext.getAddressing().getProtocol()
                + transportContext.getAddressing().getProtocolDelim(),
                deleteFiles, pollMillis, chainSettings.maxMessageBytes());
        synchronized (this) {
            channels = new PeerChannels(transportContext, driver, chainSettings,
                    this::decodeReceived);
        }
    }

    @Override
    public String address() {
        return address;
    }

    /**
     * Starts reading the incoming directory when the first endpoint starts
     * message delivery, not when the transport starts: a message file waiting
     * in the directory stays there until an endpoint can receive it.
     */
    @Override
    public synchronized void deliveryStarted() throws MALException {
        if (reading || channels == null) {
            return;
        }
        channels.start();
        reading = true;
        RLOGGER.log(Level.INFO, "File transport {0}: reading {1}, writing {2}, {3} files read ({4})",
                new Object[]{address, incomingDirectory, outgoingDirectory,
                    deleteFiles ? "deleting" : "keeping", chainSettings.describe()});
    }

    @Override
    public ChainChannel connect(final MALMessageHeader msgHeader,
            final String remoteRootURI) throws MALException {
        final PeerChannels current = channels;
        if (current == null) {
            throw new MALException("The file transport is not open");
        }
        return current.connect(remoteRootURI);
    }

    @Override
    public byte[] encode(final String destinationRootURI, final String destinationURI,
            final String targetURI, final TransportMessage msg) throws Exception {
        return msg.internalEncodeByteMessage();
    }

    /**
     * Decodes a received message file: the header, then the body, lazily.
     *
     * @param data The file's content.
     * @return The message.
     * @throws MALException If the header cannot be decoded.
     */
    public TransportMessage decodeMessage(final byte[] data) throws MALException {
        final MALElementStreamFactory encFactory = context.getStreamFactory();
        final MALElementInputStream enc = encFactory.createInputStream(new ByteArrayInputStream(data));
        final MALMessageHeader header = enc.readHeader(new MALMessageHeader());
        final LazyMessageBody lazyBody = LazyMessageBody.createMessageBody(header, encFactory, enc);
        return new TransportMessage(header, lazyBody, encFactory, context.getProperties());
    }

    /**
     * Decodes a received file for the inbound chain: a file that cannot be
     * decoded is logged and dropped.
     */
    private TransportMessage decodeReceived(final byte[] data, final Link source) {
        try {
            return decodeMessage(data);
        } catch (MALException | RuntimeException ex) {
            UnreadableMessageLog.log(source.remote(), "its header", ex);
            return null;
        }
    }

    @Override
    public boolean isSupportedQoSLevel(final QoSLevel qos) {
        return QoSLevel.BESTEFFORT.equals(qos);
    }

    @Override
    public void close() throws MALException {
        final PeerChannels current;
        synchronized (this) {
            current = channels;
            channels = null;
        }
        if (current != null) {
            current.close();
        }
    }

    /**
     * @return This transport's address.
     */
    public String getAddress() {
        return address;
    }

    private static Path directory(final Map properties, final String nameProperty,
            final String indirectProperty, final Path dflt) {
        final String name = text(properties, nameProperty);
        if (name != null) {
            return Paths.get(name);
        }
        final String systemProperty = text(properties, indirectProperty);
        if (systemProperty != null) {
            final String value = System.getProperty(systemProperty);
            if (value != null && !value.trim().isEmpty()) {
                return Paths.get(value.trim());
            }
            RLOGGER.log(Level.WARNING, "System property {0} (named by {1}) is not set",
                    new Object[]{systemProperty, indirectProperty});
        }
        return dflt;
    }

    private static String text(final Map properties, final String name) {
        final Object value = (properties != null) ? properties.get(name) : null;
        if (value == null || value.toString().trim().isEmpty()) {
            return null;
        }
        return value.toString().trim();
    }
}
