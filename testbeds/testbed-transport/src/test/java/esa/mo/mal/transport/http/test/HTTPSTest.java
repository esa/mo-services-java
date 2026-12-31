/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO MAL Java Implementation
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
package esa.mo.mal.transport.http.test;

import com.sun.management.UnixOperatingSystemMXBean;
import esa.mo.mal.impl.transport.ChainTransport;
import esa.mo.mal.transport.http.HTTPBinding;
import esa.mo.mal.transport.http.api.jetty.JettyClient;
import esa.mo.mal.transport.http.api.jetty.JettyServer;
import esa.mo.mal.transport.http.connection.JdkClient;
import esa.mo.mal.transport.http.connection.JdkServer;
import esa.mo.mal.transport.http.util.SSLHelper;
import java.io.File;
import java.lang.management.ManagementFactory;
import java.lang.management.OperatingSystemMXBean;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALHelper;
import org.ccsds.moims.mo.mal.MALRequestOperation;
import org.ccsds.moims.mo.mal.MOErrorException;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UInteger;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALMessageListener;
import org.ccsds.moims.mo.mal.transport.MALTransmitErrorException;
import org.junit.After;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Tests the HTTP transport over TLS, with each pair of server and client.
 */
public class HTTPSTest {

    private static final String PREFIX = "org.ccsds.moims.mo.mal.transport.http.";
    private static final String ENCODING_PROPERTY
            = "org.ccsds.moims.mo.mal.encoding.protocol.malhttp";
    /** Limits the TLS versions of all the HttpsURLConnections of the JVM. */
    private static final String PROTOCOLS_PROPERTY = "https.protocols";
    private static final String PASSWORD = "changeit";
    private static final String[] MODES = {"RequestResponse", "NoResponse", "NoEncoding"};
    private static final Class<?>[] SERVERS = {JdkServer.class, JettyServer.class};
    private static final Class<?>[] CLIENTS = {JdkClient.class, JettyClient.class};

    @ClassRule
    public static final TemporaryFolder FOLDER = new TemporaryFolder();
    private static String keystore;
    private static String unknownKeystore;

    private final List<ChainTransport> transports = new ArrayList<>();

    @BeforeClass
    public static void setUpClass() throws Exception {
        TestArea.register();
        System.setProperty(ENCODING_PROPERTY,
                "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory");
        keystore = createKeystore("known");
        unknownKeystore = createKeystore("unknown");
    }

    @After
    public void tearDown() throws Exception {
        closeTransports();
    }

    @Test(timeout = 60000)
    public void requestsAreAnswered() throws Exception {
        for (final String mode : MODES) {
            for (final Class<?> server : SERVERS) {
                for (final Class<?> client : CLIENTS) {
                    final String label = mode + ", " + server.getSimpleName() + ", "
                            + client.getSimpleName();
                    final MALEndpoint provider = startProvider(mode, server, client, keystore);
                    final BlockingQueue<MALMessage> replies = new LinkedBlockingQueue<>();
                    final MALEndpoint consumer = startConsumer(mode, server, client, keystore,
                            replies);
                    try {
                        request(consumer, provider);
                    } catch (MALTransmitErrorException ex) {
                        throw new AssertionError(label + ": the request is not sent", ex);
                    }

                    final MALMessage reply = replies.poll(10, TimeUnit.SECONDS);
                    assertNotNull(label, reply);
                    assertEquals(label, new Identifier("reply"),
                            reply.getBody().getBodyElement(0, null));
                    assertEquals(label, provider.getURI(), reply.getHeader().getFromURI());
                    assertEquals(label, consumer.getURI(), reply.getHeader().getToURI());
                    closeTransports();
                }
            }
        }
    }

    @Test(timeout = 60000)
    public void aProviderWithAnUnknownCertificateIsRefused() throws Exception {
        for (final Class<?> client : CLIENTS) {
            final MALEndpoint provider = startProvider("RequestResponse", JdkServer.class,
                    client, unknownKeystore);
            final MALEndpoint consumer = startConsumer("RequestResponse", JdkServer.class,
                    client, keystore, new LinkedBlockingQueue<>());
            try {
                request(consumer, provider);
                fail(client.getSimpleName());
            } catch (MALTransmitErrorException ex) {
                assertEquals(client.getSimpleName(), MALHelper.DELIVERY_FAILED_ERROR_NUMBER,
                        ex.getStandardError().getErrorNumber());
            }
        }
    }

    /**
     * Other code in the same JVM can use HTTPS too.
     */
    @Test(timeout = 60000)
    public void theProtocolsOfOtherConnectionsStayTheSame() throws Exception {
        System.clearProperty(PROTOCOLS_PROPERTY);
        startProvider("RequestResponse", JdkServer.class, JdkClient.class, keystore);
        assertNull(System.getProperty(PROTOCOLS_PROPERTY));
    }

    /**
     * Each server and each client of Jetty reads the keystore.
     */
    @Test(timeout = 60000)
    public void theKeystoreIsClosedAfterReading() throws Exception {
        final long opened = openedFiles(100,
                () -> SSLHelper.createSSLContext(keystore, PASSWORD));
        assertTrue(opened + " more files are open", opened < 20);
    }

    /**
     * Java keeps a connection open after a response without a body, to use it for
     * the next request.
     */
    @Test(timeout = 60000)
    public void aRequestLeavesNoConnectionOpen() throws Exception {
        for (final String mode : MODES) {
            final MALEndpoint provider = startProvider(mode, JdkServer.class, JdkClient.class,
                    keystore);
            final BlockingQueue<MALMessage> replies = new LinkedBlockingQueue<>();
            final MALEndpoint consumer = startConsumer(mode, JdkServer.class, JdkClient.class,
                    keystore, replies);
            final long opened = openedFiles(30, () -> {
                request(consumer, provider);
                assertNotNull(mode, replies.poll(10, TimeUnit.SECONDS));
                return null;
            });
            assertTrue(mode + ": " + opened + " more files are open", opened < 20);
            closeTransports();
        }
    }

    @Test(timeout = 60000)
    public void aConnectionIsNotUsedWithAnotherKeystore() throws Exception {
        final MALEndpoint provider = startProvider("NoResponse", JdkServer.class,
                JdkClient.class, keystore);
        final BlockingQueue<MALMessage> replies = new LinkedBlockingQueue<>();
        request(startConsumer("NoResponse", JdkServer.class, JdkClient.class, keystore,
                replies), provider);
        assertNotNull(replies.poll(10, TimeUnit.SECONDS));

        // The connection is still open, but this consumer does not know the provider
        final MALEndpoint other = startConsumer("NoResponse", JdkServer.class, JdkClient.class,
                unknownKeystore, replies);
        try {
            request(other, provider);
            fail("The request is sent");
        } catch (MALTransmitErrorException ex) {
            assertEquals(MALHelper.DELIVERY_FAILED_ERROR_NUMBER,
                    ex.getStandardError().getErrorNumber());
        }
    }

    /**
     * @return How far the number of open files, which includes the connections,
     * rises while an action is repeated. When too many are open, requests fail.
     */
    private static long openedFiles(final int times, final Callable<?> action) throws Exception {
        final OperatingSystemMXBean system = ManagementFactory.getOperatingSystemMXBean();
        assumeTrue(system instanceof UnixOperatingSystemMXBean);
        long lowest = Long.MAX_VALUE;
        long opened = 0;
        for (int i = 0; i < times; i++) {
            action.call();
            // The garbage collector closes forgotten files at some point
            final long open = ((UnixOperatingSystemMXBean) system).getOpenFileDescriptorCount();
            lowest = Math.min(lowest, open);
            opened = Math.max(opened, open - lowest);
        }
        return opened;
    }

    private MALEndpoint startProvider(final String mode, final Class<?> server,
            final Class<?> client, final String providerKeystore) throws Exception {
        final MALEndpoint provider = start(mode, server, client, providerKeystore)
                .createEndpoint("provider", null, null);
        provider.setMessageListener(new Listener() {
            @Override
            public void onMessage(final MALEndpoint endpoint, final MALMessage message) {
                final MALMessageHeader header = message.getHeader();
                try {
                    endpoint.sendMessage(endpoint.createMessage(new Blob(new byte[0]),
                            header.getFromURI(), Time.now(), InteractionType.REQUEST,
                            MALRequestOperation.REQUEST_RESPONSE_STAGE,
                            header.getTransactionId(), header.getServiceArea(),
                            header.getService(), header.getOperation(),
                            header.getAreaVersion(), false, new NamedValueList(), null,
                            new Identifier("reply")));
                } catch (MALException ex) {
                    throw new IllegalStateException(ex);
                } catch (MALTransmitErrorException ex) {
                    throw new IllegalStateException(ex);
                }
            }
        });
        provider.startMessageDelivery();
        return provider;
    }

    private MALEndpoint startConsumer(final String mode, final Class<?> server,
            final Class<?> client, final String consumerKeystore,
            final BlockingQueue<MALMessage> replies) throws Exception {
        final MALEndpoint consumer = start(mode, server, client, consumerKeystore)
                .createEndpoint("consumer", null, null);
        consumer.setMessageListener(new Listener() {
            @Override
            public void onMessage(final MALEndpoint endpoint, final MALMessage message) {
                replies.add(message);
            }
        });
        consumer.startMessageDelivery();
        return consumer;
    }

    private static void request(final MALEndpoint consumer, final MALEndpoint provider)
            throws MALException, MALTransmitErrorException {
        consumer.sendMessage(consumer.createMessage(new Blob(new byte[0]), provider.getURI(),
                Time.now(), InteractionType.REQUEST, MALRequestOperation.REQUEST_STAGE, 1L,
                new UShort(TestArea.AREA), new UShort(TestArea.SERVICE),
                new UShort(TestArea.REQUEST), new UOctet((short) TestArea.AREA_VERSION),
                false, new NamedValueList(), null, new Identifier("name"), new UInteger(1)));
    }

    private ChainTransport start(final String mode, final Class<?> server,
            final Class<?> client, final String ownKeystore) throws MALException {
        final Map<String, String> properties = new HashMap<>();
        properties.put(PREFIX + "host", "127.0.0.1");
        properties.put(PREFIX + "bindingmode", mode);
        properties.put(PREFIX + "serverimpl", server.getName());
        properties.put(PREFIX + "clientimpl", client.getName());
        properties.put(PREFIX + "usehttps", "true");
        properties.put(PREFIX + "keystore.filename", ownKeystore);
        properties.put(PREFIX + "keystore.password", PASSWORD);
        final ChainTransport transport = new ChainTransport("malhttp",
                new HTTPBinding('/', false, properties), properties);
        transports.add(transport);
        transport.init();
        return transport;
    }

    private void closeTransports() throws MALException {
        for (final ChainTransport transport : transports) {
            transport.close();
        }
        transports.clear();
    }

    /**
     * Creates a keystore with a new key and its certificate. Who uses it trusts
     * only this certificate.
     */
    private static String createKeystore(final String name) throws Exception {
        final File file = new File(FOLDER.getRoot(), name + ".jks");
        final Process keytool = new ProcessBuilder(
                System.getProperty("java.home") + File.separator + "bin" + File.separator + "keytool",
                "-genkeypair", "-alias", name, "-keyalg", "EC", "-dname", "CN=" + name,
                "-ext", "san=ip:127.0.0.1", "-keystore", file.getPath(),
                "-storepass", PASSWORD, "-keypass", PASSWORD).inheritIO().start();
        assertEquals(0, keytool.waitFor());
        return file.getPath();
    }

    private abstract static class Listener implements MALMessageListener {

        @Override
        public void onMessages(final MALEndpoint endpoint, final MALMessage[] messages) {
            for (final MALMessage message : messages) {
                onMessage(endpoint, message);
            }
        }

        @Override
        public void onInternalError(final MALEndpoint endpoint, final Throwable error) {
        }

        @Override
        public void onTransmitError(final MALEndpoint endpoint, final MALMessageHeader header,
                final MOErrorException error, final Map properties) {
        }
    }
}
