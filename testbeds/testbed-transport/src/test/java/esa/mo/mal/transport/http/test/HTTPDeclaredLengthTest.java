/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO HTTP Transport Framework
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

import esa.mo.mal.transport.http.api.IContextHandler;
import esa.mo.mal.transport.http.api.IHttpRequest;
import esa.mo.mal.transport.http.api.IHttpResponse;
import esa.mo.mal.transport.http.api.IHttpServer;
import esa.mo.mal.transport.http.api.jetty.JettyServer;
import esa.mo.mal.transport.http.connection.JdkClient;
import esa.mo.mal.transport.http.connection.JdkServer;
import esa.mo.mal.transport.http.util.HttpApiImplException;
import esa.mo.testbed.transport.AllocatedMemory;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import org.junit.Test;

/**
 * Tests that the length which an HTTP message declares (its Content-Length) is
 * not reserved before the body arrives, in the servers and in the client, and
 * that a long body still arrives complete.
 */
public class HTTPDeclaredLengthTest {

    /** A length that no test sends the data of. */
    private static final int DECLARED = 500000000;

    /**
     * Much less than the declared length, and more than loading the classes and
     * writing the logs of a failed read may reserve.
     */
    private static final int LIMIT = 10000000;

    /**
     * Reads the body of one request, and records the body or the error, and the
     * memory that reading it reserved.
     */
    private static final class BodyReader implements IContextHandler {

        private final CountDownLatch read = new CountDownLatch(1);
        private byte[] body;
        private HttpApiImplException error;
        private long reserved;

        @Override
        public void processRequest(final IHttpRequest request) {
            final long before = AllocatedMemory.ofThisThread();
            try {
                body = request.readFullBody();
            } catch (HttpApiImplException ex) {
                error = ex;
            }
            reserved = AllocatedMemory.ofThisThread() - before;
            read.countDown();
        }

        @Override
        public void processResponse(final IHttpResponse response) throws HttpApiImplException {
            response.setStatusCode(204);
            response.send();
        }

        @Override
        public void finishHandling() {
        }
    }

    @Test(timeout = 60000)
    public void aDeclaredLengthIsNotReservedByTheJdkServer() throws Exception {
        aDeclaredLengthIsNotReserved(new JdkServer());
    }

    @Test(timeout = 60000)
    public void aDeclaredLengthIsNotReservedByTheJettyServer() throws Exception {
        aDeclaredLengthIsNotReserved(new JettyServer());
    }

    @Test(timeout = 60000)
    public void aLongBodyArrivesCompleteAtTheJdkServer() throws Exception {
        aLongBodyArrivesComplete(new JdkServer());
    }

    @Test(timeout = 60000)
    public void aLongBodyArrivesCompleteAtTheJettyServer() throws Exception {
        aLongBodyArrivesComplete(new JettyServer());
    }

    private static void aDeclaredLengthIsNotReserved(final IHttpServer server) throws Exception {
        final BodyReader reader = post(server, DECLARED, new byte[]{1, 2, 3});
        assertNotNull("the body was accepted without its data", reader.error);
        assertTrue("reserved " + reader.reserved + " bytes", reader.reserved < LIMIT);
    }

    private static void aLongBodyArrivesComplete(final IHttpServer server) throws Exception {
        final byte[] body = longBody();
        final BodyReader reader = post(server, body.length, body);
        assertNull(reader.error);
        assertArrayEquals(body, reader.body);
    }

    private static byte[] longBody() {
        final byte[] body = new byte[300001];
        for (int i = 0; i < body.length; i++) {
            body[i] = (byte) (i * 31 + i / 251);
        }
        return body;
    }

    /**
     * Posts a body with the given declared length to a server, and disconnects.
     */
    private static BodyReader post(final IHttpServer server, final int declared, final byte[] body)
            throws Exception {
        final int port = freePort();
        final BodyReader reader = new BodyReader();
        server.initServer(new InetSocketAddress("127.0.0.1", port), false, null, null);
        server.addContextHandler(reader);
        server.startServer();
        try {
            try (Socket socket = new Socket("127.0.0.1", port)) {
                final OutputStream out = socket.getOutputStream();
                out.write(("POST / HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: " + declared
                        + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                // In two parts, so that the first read cannot return all of it
                out.write(body, 0, body.length / 2);
                out.flush();
                out.write(body, body.length / 2, body.length - body.length / 2);
                out.flush();
            }
            assertTrue("the request was not handled", reader.read.await(30, TimeUnit.SECONDS));
        } finally {
            server.stopServer();
        }
        return reader;
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            return socket.getLocalPort();
        }
    }

    @Test(timeout = 60000)
    public void aDeclaredLengthIsNotReservedByTheClient() throws Exception {
        final long before = AllocatedMemory.ofThisThread();
        try {
            responseOf(DECLARED, new byte[]{1, 2, 3});
            fail("the body was accepted without its data");
        } catch (HttpApiImplException expected) {
            final long reserved = AllocatedMemory.ofThisThread() - before;
            assertTrue("reserved " + reserved + " bytes", reserved < LIMIT);
        }
    }

    @Test(timeout = 60000)
    public void aLongBodyArrivesCompleteAtTheClient() throws Exception {
        final byte[] body = longBody();
        assertArrayEquals(body, responseOf(body.length, body));
    }

    /**
     * Reads, with the client, a response that declares the given length.
     */
    private static byte[] responseOf(final int declared, final byte[] body) throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            final Thread answering = new Thread(() -> answer(server, declared, body), "answering");
            answering.start();
            final JdkClient client = new JdkClient();
            client.initAndConnectClient("http://127.0.0.1:" + server.getLocalPort() + "/", false,
                    null, null);
            client.writeFullRequestBody(new byte[]{1});
            try {
                return client.readFullResponseBody();
            } finally {
                client.shutDown();
                answering.join();
            }
        }
    }

    private static void answer(final ServerSocket server, final int declared, final byte[] body) {
        try (Socket socket = server.accept()) {
            // The request ends with the only byte of its body, after an empty line
            final InputStream in = socket.getInputStream();
            final byte[] end = {'\r', '\n', '\r', '\n', 1};
            final byte[] last = new byte[end.length];
            while (!Arrays.equals(last, end)) {
                final int next = in.read();
                if (next < 0) {
                    return;
                }
                System.arraycopy(last, 1, last, 0, last.length - 1);
                last[last.length - 1] = (byte) next;
            }
            final OutputStream out = socket.getOutputStream();
            out.write(("HTTP/1.1 200 OK\r\nContent-Length: " + declared + "\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            out.write(body);
            out.flush();
        } catch (IOException ex) {
            throw new IllegalStateException("The answer could not be sent", ex);
        }
    }
}
