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

import esa.mo.mal.impl.transport.ChainTransport;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALRequestOperation;
import org.ccsds.moims.mo.mal.MALSendOperation;
import org.ccsds.moims.mo.mal.MOErrorException;
import org.ccsds.moims.mo.mal.encoding.MALElementStreamFactory;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UInteger;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALMessageListener;
import org.junit.After;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Two file transports exchanging MAL messages through directories: requests
 * and replies, order, files written before their receiver starts, kept files,
 * a text encoding, and the files a receiver must not read.
 */
public class FileTransportTest {

    private static final String PROTOCOL = "malfile";
    private static final String TEXT_PROTOCOL = "malfiletext";

    private final List<ChainTransport> transports = new ArrayList<ChainTransport>();
    private Path directory;

    @BeforeClass
    public static void registerTestArea() throws MALException {
        TestArea.register();
        System.setProperty(MALElementStreamFactory.FACTORY_PROP_NAME_PREFIX + "." + PROTOCOL,
                "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory");
        System.setProperty(MALElementStreamFactory.FACTORY_PROP_NAME_PREFIX + "." + TEXT_PROTOCOL,
                "esa.mo.mal.encoder.string.StringStreamFactory");
    }

    @Before
    public void createDirectory() throws IOException {
        directory = Files.createTempDirectory("file-transport-test");
    }

    @After
    public void closeTransports() throws Exception {
        for (final ChainTransport transport : transports) {
            transport.close();
        }
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
            for (final Path entry : entries) {
                Files.delete(entry);
            }
        }
        Files.delete(directory);
    }

    @Test(timeout = 30000)
    public void aRequestIsAnsweredThroughOneSharedDirectory() throws Exception {
        final ChainTransport provider = transport(PROTOCOL, "provider", directory, directory, true);
        final ChainTransport consumer = transport(PROTOCOL, "consumer", directory, directory, true);
        assertReplied(provider, consumer, "q");
        waitUntil(() -> messageFiles(directory).isEmpty());
    }

    @Test(timeout = 30000)
    public void aRequestIsAnsweredThroughCrossedDirectories() throws Exception {
        final Path toProvider = Files.createDirectory(directory.resolve("to-provider"));
        final Path toConsumer = Files.createDirectory(directory.resolve("to-consumer"));
        final ChainTransport provider = transport(PROTOCOL, "provider", toProvider, toConsumer, true);
        final ChainTransport consumer = transport(PROTOCOL, "consumer", toConsumer, toProvider, true);
        assertReplied(provider, consumer, "q");
        provider.close();
        consumer.close();
        transports.clear();
        Files.delete(toProvider);
        Files.delete(toConsumer);
    }

    @Test(timeout = 30000)
    public void messagesArriveInTheOrderTheyWereSent() throws Exception {
        final ChainTransport provider = transport(PROTOCOL, "provider", directory, directory, true);
        final ChainTransport consumer = transport(PROTOCOL, "consumer", directory, directory, true);
        final List<String> received = new CopyOnWriteArrayList<String>();
        final MALEndpoint providerEp = listening(provider, "ep", received);
        final MALEndpoint consumerEp = consumer.createEndpoint("ep", null, null);
        for (int i = 0; i < 200; i++) {
            consumerEp.sendMessage(ping(consumerEp, providerEp.getURI(), "m" + i));
        }
        waitUntil(() -> received.size() == 200);
        for (int i = 0; i < 200; i++) {
            assertEquals("m" + i, received.get(i));
        }
    }

    @Test(timeout = 30000)
    public void aMessageWrittenBeforeItsReceiverStartsIsDelivered() throws Exception {
        final ChainTransport consumer = transport(PROTOCOL, "consumer", directory, directory, true);
        final MALEndpoint consumerEp = consumer.createEndpoint("ep", null, null);
        consumerEp.sendMessage(ping(consumerEp, new URI(PROTOCOL + "://later/ep"), "waiting"));
        assertEquals(1, messageFiles(directory).size());

        final List<String> received = new CopyOnWriteArrayList<String>();
        listening(transport(PROTOCOL, "later", directory, directory, true), "ep", received);
        waitUntil(() -> received.size() == 1);
        assertEquals("waiting", received.get(0));
    }

    @Test(timeout = 30000)
    public void keptFilesAreDeliveredOnce() throws Exception {
        final ChainTransport provider = transport(PROTOCOL, "provider", directory, directory, false);
        final ChainTransport consumer = transport(PROTOCOL, "consumer", directory, directory, true);
        final List<String> received = new CopyOnWriteArrayList<String>();
        final MALEndpoint providerEp = listening(provider, "ep", received);
        final MALEndpoint consumerEp = consumer.createEndpoint("ep", null, null);
        for (int i = 0; i < 3; i++) {
            consumerEp.sendMessage(ping(consumerEp, providerEp.getURI(), "k" + i));
        }
        waitUntil(() -> received.size() == 3);
        Thread.sleep(400); // several scans of the directory
        assertEquals(3, received.size());
        assertEquals("the files are kept", 3, messageFiles(directory).size());
    }

    @Test(timeout = 30000)
    public void aTextEncodingGivesReadableMessageFiles() throws Exception {
        final ChainTransport provider = transport(TEXT_PROTOCOL, "provider", directory, directory, false);
        final ChainTransport consumer = transport(TEXT_PROTOCOL, "consumer", directory, directory, true);
        final List<String> received = new CopyOnWriteArrayList<String>();
        final MALEndpoint providerEp = listening(provider, "ep", received);
        final MALEndpoint consumerEp = consumer.createEndpoint("ep", null, null);
        consumerEp.sendMessage(ping(consumerEp, providerEp.getURI(), "readable-name"));
        waitUntil(() -> received.size() == 1);
        final String content = new String(Files.readAllBytes(messageFiles(directory).get(0)),
                StandardCharsets.UTF_8);
        assertTrue(content, content.contains("readable-name"));
        assertTrue(content, content.contains(TEXT_PROTOCOL + "://provider/ep"));
    }

    @Test(timeout = 30000)
    public void temporaryAndForeignFilesAreNotRead() throws Exception {
        final String prefix = FileLinkDriver.FILE_PREFIX + "provider" + FileLinkDriver.SEPARATOR;
        Files.write(directory.resolve(prefix + "x#1.msg.tmp"), new byte[]{1});
        Files.write(directory.resolve(prefix + "no-sequence.msg"), new byte[]{1});
        Files.write(directory.resolve(FileLinkDriver.FILE_PREFIX + "other#x#1.msg"), new byte[]{1});
        final ChainTransport provider = transport(PROTOCOL, "provider", directory, directory, true);
        final ChainTransport consumer = transport(PROTOCOL, "consumer", directory, directory, true);
        assertReplied(provider, consumer, "q");
        assertEquals("unread files stay", 3, countFiles(directory));
    }

    @Test
    public void anAddressThatCannotNameAFileIsRejected() {
        for (final String address : new String[]{"a#b", "a/b", "a\\b"}) {
            try {
                transport(PROTOCOL, address, directory, directory, true);
                fail("address " + address + " must be rejected");
            } catch (MALException expected) {
                assertTrue(expected.getMessage().contains("address"));
            }
        }
    }

    @Test
    public void theAddressIsPartOfEveryEndpointURI() throws Exception {
        final ChainTransport transport = transport(PROTOCOL, "fixed-name", directory, directory, true);
        assertEquals(PROTOCOL + "://fixed-name/ep",
                transport.createEndpoint("ep", null, null).getURI().getValue());
    }

    private void assertReplied(final ChainTransport provider, final ChainTransport consumer,
            final String name) throws Exception {
        final MALEndpoint providerEp = provider.createEndpoint("provider", null, null);
        providerEp.setMessageListener(new Listener() {
            @Override
            public void onMessage(final MALEndpoint ep, final MALMessage msg) {
                try {
                    final UInteger value = (UInteger) msg.getBody().getBodyElement(1, null);
                    ep.sendMessage(ep.createMessage(new Blob(new byte[0]),
                            new URI(msg.getHeader().getFrom().getValue()), Time.now(), InteractionType.REQUEST,
                            MALRequestOperation.REQUEST_RESPONSE_STAGE,
                            msg.getHeader().getTransactionId(), new UShort(TestArea.AREA),
                            new UShort(TestArea.SERVICE), new UShort(TestArea.REQUEST),
                            new UOctet((short) TestArea.AREA_VERSION), false, new NamedValueList(),
                            null, new Identifier("reply-" + value.getValue())));
                } catch (Exception ex) {
                    throw new IllegalStateException(ex);
                }
            }
        });
        providerEp.startMessageDelivery();

        final CountDownLatch replied = new CountDownLatch(1);
        final List<String> replies = new CopyOnWriteArrayList<String>();
        final MALEndpoint consumerEp = consumer.createEndpoint("consumer", null, null);
        consumerEp.setMessageListener(new Listener() {
            @Override
            public void onMessage(final MALEndpoint ep, final MALMessage msg) {
                try {
                    replies.add(((Identifier) msg.getBody().getBodyElement(0, null)).getValue());
                } catch (MALException ex) {
                    throw new IllegalStateException(ex);
                }
                replied.countDown();
            }
        });
        consumerEp.startMessageDelivery();
        consumerEp.sendMessage(consumerEp.createMessage(new Blob(new byte[0]), providerEp.getURI(),
                Time.now(), InteractionType.REQUEST, MALRequestOperation.REQUEST_STAGE, 42L,
                new UShort(TestArea.AREA), new UShort(TestArea.SERVICE), new UShort(TestArea.REQUEST),
                new UOctet((short) TestArea.AREA_VERSION), false, new NamedValueList(), null,
                new Identifier(name), new UInteger(7)));
        assertTrue("no reply", replied.await(20, TimeUnit.SECONDS));
        assertEquals("reply-7", replies.get(0));
    }

    private ChainTransport transport(final String protocol, final String address,
            final Path incoming, final Path outgoing, final boolean deleteFiles)
            throws MALException {
        final Map<String, String> properties = new HashMap<String, String>();
        properties.put(FileBinding.ADDRESS, address);
        properties.put(FileBinding.INCOMING_DIRECTORY_NAME, incoming.toString());
        properties.put(FileBinding.OUTGOING_DIRECTORY_NAME, outgoing.toString());
        properties.put(FileBinding.DELETE_FILES, Boolean.toString(deleteFiles));
        properties.put(FileBinding.POLL_INTERVAL, "100");
        final ChainTransport transport = new ChainTransport(protocol,
                new FileBinding(properties), properties);
        transport.init();
        transports.add(transport);
        return transport;
    }

    private static MALEndpoint listening(final ChainTransport transport, final String name,
            final List<String> received) throws MALException {
        final MALEndpoint ep = transport.createEndpoint(name, null, null);
        ep.setMessageListener(new Listener() {
            @Override
            public void onMessage(final MALEndpoint endpoint, final MALMessage msg) {
                try {
                    received.add(((Identifier) msg.getBody().getBodyElement(0, null)).getValue());
                } catch (MALException ex) {
                    throw new IllegalStateException(ex);
                }
            }
        });
        ep.startMessageDelivery();
        return ep;
    }

    private static MALMessage ping(final MALEndpoint from, final URI to, final String name)
            throws MALException {
        return from.createMessage(new Blob(new byte[0]), to, Time.now(), InteractionType.SEND,
                MALSendOperation.SEND_STAGE, 1L, new UShort(TestArea.AREA), new UShort(TestArea.SERVICE),
                new UShort(TestArea.PING), new UOctet((short) TestArea.AREA_VERSION), false,
                new NamedValueList(), null, new Identifier(name));
    }

    private static List<Path> messageFiles(final Path dir) throws IOException {
        final List<Path> files = new ArrayList<Path>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(dir,
                FileLinkDriver.FILE_PREFIX + "*.msg")) {
            for (final Path entry : entries) {
                files.add(entry);
            }
        }
        return files;
    }

    private static int countFiles(final Path dir) throws IOException {
        int count = 0;
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(dir)) {
            for (final Path ignored : entries) {
                count++;
            }
        }
        return count;
    }

    private static void waitUntil(final Condition condition) throws Exception {
        final long deadline = System.currentTimeMillis() + 20000;
        while (!condition.holds()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("condition not reached in time");
            }
            Thread.sleep(20);
        }
    }

    private interface Condition {

        boolean holds() throws Exception;
    }

    /**
     * A listener that ignores everything not overridden.
     */
    private static class Listener implements MALMessageListener {

        @Override
        public void onMessage(final MALEndpoint endpoint, final MALMessage msg) {
        }

        @Override
        public void onMessages(final MALEndpoint endpoint, final MALMessage[] msgList) {
        }

        @Override
        public void onInternalError(final MALEndpoint endpoint, final Throwable err) {
        }

        @Override
        public void onTransmitError(final MALEndpoint endpoint, final MALMessageHeader header,
                final MOErrorException err, final Map qosMap) {
        }
    }
}
