/* ----------------------------------------------------------------------------
 * Copyright (C) 2013      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO MAL Transport Bridge Application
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
package esa.mo.mal.transport.bridge;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.MALTransport;
import org.ccsds.moims.mo.mal.transport.MALTransportFactory;

/**
 * Runs a {@link TransportBridge} between the transports of two protocols, until
 * the process is stopped.
 *
 * <p>
 * The settings are read from the file {@code bridge.properties}, or the one that
 * the system property {@code provider.properties} names. Besides the settings of
 * the transports, it can have these, for {@code protocolA} and
 * {@code protocolB}:
 * <ul>
 * <li>{@code protocolA.uri.filename}: the file to write the URI of the bridge
 * to.
 * <li>{@code protocolA.wrap.filename}: a file with the URIs of a provider on the
 * other transport. The URIs that lead to it through the bridge are written to
 * the file of the same name, with the ending {@code .wrapped}.
 * </ul>
 */
public class Main {

    private static final Logger LOGGER = Logger.getLogger(Main.class.getName());

    /**
     * Starts the bridge.
     *
     * @param args The names of the two protocols, for example maltcp and rmi.
     * @throws Exception If the bridge cannot be started.
     */
    public static void main(final String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("Requires two arguments: the names of the two protocols");
            return;
        }
        loadProperties();

        final MALTransport transportA = createTransport(args[0]);
        final MALTransport transportB = createTransport(args[1]);
        final TransportBridge bridge = new TransportBridge(transportA, transportB);

        storeURIs("protocolA", bridge.getURIA());
        storeURIs("protocolB", bridge.getURIB());

        bridge.start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            close(transportA);
            close(transportB);
        }));
        // The threads of a transport do not keep the process running
        Thread.currentThread().join();
    }

    private static MALTransport createTransport(final String protocol) throws MALException {
        return MALTransportFactory.newFactory(protocol).createTransport(System.getProperties());
    }

    private static void close(final MALTransport transport) {
        try {
            transport.close();
        } catch (MALException ex) {
            LOGGER.log(Level.WARNING, "Could not close a transport", ex);
        }
    }

    private static void loadProperties() throws IOException {
        final File file = new File(System.getProperty("provider.properties", "bridge.properties"));
        if (file.exists()) {
            System.getProperties().putAll(load(file));
        } else {
            LOGGER.log(Level.WARNING, "There is no file {0}", file.getAbsolutePath());
        }
    }

    private static Properties load(final File file) throws IOException {
        final Properties properties = new Properties();
        try (InputStream input = new FileInputStream(file)) {
            properties.load(input);
        }
        return properties;
    }

    /**
     * Writes the URIs that the settings of one side of the bridge ask for.
     */
    private static void storeURIs(final String side, final URI bridge) throws IOException {
        final String filename = System.getProperty(side + ".uri.filename");
        if (filename != null) {
            store(filename, bridge, bridge);
        }

        final String wrapFilename = System.getProperty(side + ".wrap.filename");
        if (wrapFilename != null && new File(wrapFilename).exists()) {
            final Properties provider = load(new File(wrapFilename));
            store(wrapFilename + ".wrapped", wrap(bridge, provider.getProperty("uri")),
                    wrap(bridge, provider.getProperty("broker")));
        }
    }

    private static URI wrap(final URI bridge, final String uri) {
        return (uri == null) ? null : TransportBridge.wrap(bridge, new URI(uri));
    }

    private static void store(final String filename, final URI uri, final URI broker)
            throws IOException {
        try (BufferedWriter writer = new BufferedWriter(new FileWriter(filename))) {
            if (uri != null) {
                writer.append("uri=").append(uri.getValue());
                writer.newLine();
            }
            if (broker != null) {
                writer.append("broker=").append(broker.getValue());
                writer.newLine();
            }
        }
    }
}
