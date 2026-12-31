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
import esa.mo.mal.transport.http.api.jetty.JettyClient;
import esa.mo.mal.transport.http.api.jetty.JettyHttpResponse;
import esa.mo.mal.transport.http.api.jetty.JettyServer;
import esa.mo.mal.transport.http.util.BodyTooLargeException;
import esa.mo.mal.transport.http.util.HttpApiImplException;
import esa.mo.mal.transport.http.util.SSLHelper;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import javax.servlet.AsyncContext;
import javax.servlet.http.HttpServletResponse;
import org.junit.After;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Tests what the MAL needs from the server and the client of Jetty, where the
 * defaults of the Jetty versions differ: which requests the server accepts, that
 * it answers each of them, how long the client waits, and how much memory it needs.
 */
public class HTTPJettyExchangeTest {

    private static final String PASSWORD = "changeit";
    private static final String ERROR = "HTTP/1.1 500 Server Error";
    private static final String CLOSED = "closed";

    /** A server that did not answer after this time, in ms, does not answer. */
    private static final int NO_ANSWER = 5000;

    @ClassRule
    public static final TemporaryFolder FOLDER = new TemporaryFolder();

    private JettyServer server;
    private String keystore;
    private int port;

    /** Answers each request with its address, or fails where the address says. */
    private static final class Handler implements IContextHandler {

        private String url;

        @Override
        public IContextHandler forRequest() {
            return new Handler();
        }

        @Override
        public void processRequest(final IHttpRequest request) throws HttpApiImplException {
            request.readFullBody();
            url = request.getRequestUrl();
            if (url.endsWith("/fail-in-the-request")) {
                throw new HttpApiImplException("on purpose", new IOException("on purpose"));
            }
        }

        @Override
        public void processResponse(final IHttpResponse response) throws HttpApiImplException {
            if (url.endsWith("/fail-in-the-response")) {
                throw new IllegalStateException("on purpose");
            }
            if (url.endsWith("/fail-later")) {
                return;
            }
            if (url.endsWith("/fail-in-the-reply")) {
                new Thread(() -> replyWithALongHeader(response), "replying").start();
                return;
            }
            response.setStatusCode(200);
            response.writeFullResponseBody(url.getBytes(StandardCharsets.US_ASCII));
            response.send();
        }

        @Override
        public void finishHandling() {
            if (url.endsWith("/fail-later")) {
                throw new IllegalStateException("on purpose");
            }
        }

        /** Sends a reply that no server writes, as the transport would do it. */
        private static void replyWithALongHeader(final IHttpResponse response) {
            try {
                response.setStatusCode(200);
                response.setResponseHeader("X-Long", "x".repeat(100000));
                response.writeFullResponseBody(new byte[]{1});
                response.send();
            } catch (HttpApiImplException ex) {
                throw new IllegalStateException(ex);
            } catch (RuntimeException expected) {
                // The header is too long
            }
        }
    }

    @After
    public void stopServer() throws Exception {
        if (server != null) {
            server.stopServer();
        }
    }

    /**
     * An exception while a request is handled, such as for a request without the
     * headers of the MAL, does not leave the client without an answer.
     */
    @Test(timeout = 60000)
    public void anExceptionIsAnswered() throws Exception {
        startServer(false);
        for (final String where : new String[]{"/fail-in-the-request", "/fail-in-the-response",
            "/fail-later"}) {
            try (Socket socket = connect()) {
                assertEquals(where, ERROR, post(socket, where, "127.0.0.1"));
            }
        }
    }

    /**
     * A reply that cannot be written does not leave the next request on its
     * connection without an answer.
     */
    @Test(timeout = 60000)
    public void aReplyThatFailsDoesNotBlockItsConnection() throws Exception {
        startServer(false);
        try (Socket socket = connect()) {
            assertEquals(ERROR, post(socket, "/fail-in-the-reply", "127.0.0.1"));
            final String next = post(socket, "/next", "127.0.0.1");
            if (!CLOSED.equals(next)) {
                assertEquals(address("http", "127.0.0.1", "/next"), next);
            }
        }
    }

    /**
     * A reply that cannot be written ends its request all the same. Otherwise
     * the server would not read the next request on the connection.
     */
    @Test
    public void aReplyThatCannotBeWrittenEndsItsRequest() throws Exception {
        final AtomicInteger ended = new AtomicInteger();
        final AsyncContext request = proxy(AsyncContext.class, (proxy, method, args) -> {
            if ("complete".equals(method.getName())) {
                ended.incrementAndGet();
            }
            return null;
        });
        final HttpServletResponse closed = proxy(HttpServletResponse.class, (proxy, method, args) -> {
            if ("getOutputStream".equals(method.getName()) || "flushBuffer".equals(method.getName())) {
                throw new IOException("on purpose");
            }
            return null;
        });

        try {
            new JettyHttpResponse(closed, request).writeFullResponseBody(new byte[]{1});
            fail("The body cannot be written");
        } catch (HttpApiImplException expected) {
            assertEquals("The body cannot be written", 1, ended.getAndSet(0));
        }
        try {
            new JettyHttpResponse(closed, request).send();
            fail("The reply cannot be sent");
        } catch (HttpApiImplException expected) {
            assertEquals("The reply cannot be sent", 1, ended.get());
        }
    }

    private static <T> T proxy(final Class<T> type, final InvocationHandler calls) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, calls));
    }

    /**
     * The name of a provider can hold characters with a special meaning in an
     * address.
     */
    @Test(timeout = 60000)
    public void theAddressOfAServiceIsNotRestricted() throws Exception {
        startServer(false);
        for (final String path : new String[]{"/a%20b", "/a%2Fb", "/a%25b", "/a%5Cb", "/a;b", "/a//b",
            "//a", "/%C3%A4"}) {
            try (Socket socket = connect()) {
                assertEquals(address("http", "127.0.0.1", path), post(socket, path, "127.0.0.1"));
            }
        }
    }

    /**
     * Whether the certificate is the one of the server is checked by the client,
     * which may reach the server under a name that is not in the certificate.
     */
    @Test(timeout = 60000)
    public void theServerIsReachedUnderANameThatIsNotInItsCertificate() throws Exception {
        startServer(true);
        for (final String host : new String[]{"127.0.0.1", "localhost", "another.host"}) {
            try (Socket socket = SSLHelper.createSSLContext(keystore, PASSWORD).getSocketFactory()
                    .createSocket(InetAddress.getByName("127.0.0.1"), port)) {
                socket.setSoTimeout(NO_ANSWER);
                assertEquals(address("https", host, "/service"), post(socket, "/service", host));
            }
        }
    }

    /**
     * A reply can come at any time after the request, so the client sets no
     * limit for it.
     */
    @Test(timeout = 60000)
    public void theClientWaitsForAReplyWithoutALimit() throws Exception {
        final TimeoutsOfAClient client = new TimeoutsOfAClient();
        client.initAndConnectClient("http://127.0.0.1:1/", false, null, null);
        try {
            assertEquals("limit for the reply, none if 0", 0, client.forTheReply());
            assertEquals("limit for the connection", 15000, client.forTheConnection());
        } finally {
            client.shutDown();
        }
    }

    /**
     * The memory for a reply depends on its length, and not on the number of
     * pieces in which it arrives.
     */
    @Test(timeout = 60000)
    public void aReplyInSmallPiecesNeedsLittleMemory() throws Exception {
        final int pieces = 3000;
        final AtomicLong memory = new AtomicLong();
        final byte[] body = request(pieces, out -> {
            out.write(("HTTP/1.1 200 OK\r\nContent-Length: " + pieces + "\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            final long before = memoryOfTheNetworkBuffers();
            for (int i = 1; i < pieces; i++) {
                out.write(1);
                LockSupport.parkNanos(50000);
            }
            memory.set(memoryOfTheNetworkBuffers() - before);
            out.write(1);
        });
        assertEquals(pieces, body.length);
        assertTrue("The client needs " + memory.get() + " bytes for a reply of " + pieces,
                memory.get() < 10000000);
    }

    /**
     * A reply that does not declare its length is refused when it is too long,
     * and never cut.
     */
    @Test(timeout = 60000)
    public void aReplyWithoutALengthIsNotCut() throws Exception {
        final Reply reply = out -> out.write(("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n"
                + "5\r\nreply\r\n0\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        assertEquals("reply", new String(request(5, reply), StandardCharsets.US_ASCII));
        try {
            request(4, reply);
            fail("The reply is longer than the maximum");
        } catch (BodyTooLargeException expected) {
            // Refused
        }
    }

    /**
     * A provider can refuse a request before it has read all of it, because it is
     * too long for example. The client does not wait until the rest is sent.
     */
    @Test(timeout = 60000)
    public void aRequestCanBeRefusedBeforeItsEnd() throws Exception {
        final Semaphore end = new Semaphore(0);
        try (ServerSocket provider = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            final JettyClient client = send(new byte[20000000], provider, out -> {
                out.write("HTTP/1.1 413 Content Too Large\r\nContent-Length: 0\r\n\r\n"
                        .getBytes(StandardCharsets.US_ASCII));
                // Does not read the rest of the request
                end.acquireUninterruptibly();
            });
            assertEquals(413, client.getStatusCode());
            client.shutDown();
        } finally {
            end.release();
        }
    }

    /**
     * Each request that waits for its reply has a client of its own, so a client
     * must not have many threads.
     */
    @Test(timeout = 60000)
    public void aRequestThatWaitsHasFewThreads() throws Exception {
        final Set<Thread> before = Thread.getAllStackTraces().keySet();
        final Semaphore end = new Semaphore(0);
        try (ServerSocket provider = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            final JettyClient client = send(new byte[]{1}, provider, out -> end.acquireUninterruptibly());
            final long threads = Thread.getAllStackTraces().keySet().stream()
                    .filter(thread -> !before.contains(thread))
                    .filter(thread -> thread.getName().startsWith("HttpClient@")).count();
            client.shutDown();
            assertTrue("The client has " + threads + " threads", threads > 0 && threads <= 4);
        } finally {
            end.release();
        }
    }

    /** Writes the reply of a provider. */
    private interface Reply {

        void write(OutputStream out) throws IOException;
    }

    /** Sends a request to a provider, and returns the body of its reply. */
    private static byte[] request(final int maximum, final Reply reply) throws Exception {
        try (ServerSocket provider = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            final JettyClient client = send(new byte[]{1}, provider, reply);
            client.setMaxResponseBytes(maximum);
            try {
                return client.readFullResponseBody();
            } finally {
                client.shutDown();
            }
        }
    }

    /** Sends a request to a provider, and returns the client that gets the reply. */
    private static JettyClient send(final byte[] request, final ServerSocket provider,
            final Reply reply) throws HttpApiImplException {
        new Thread(() -> answer(provider, reply), "replying").start();
        final JettyClient client = new JettyClient();
        client.initAndConnectClient("http://127.0.0.1:" + provider.getLocalPort() + "/", false,
                null, null);
        client.writeFullRequestBody(request);
        client.sendRequest();
        return client;
    }

    private static void answer(final ServerSocket provider, final Reply reply) {
        try (Socket socket = provider.accept()) {
            socket.setTcpNoDelay(true);
            socket.getInputStream().read(new byte[1000]);
            reply.write(socket.getOutputStream());
            // Until the client closes the connection
            socket.getInputStream().transferTo(OutputStream.nullOutputStream());
        } catch (IOException ex) {
            // The client gets no reply, and the test fails
        }
    }

    private static long memoryOfTheNetworkBuffers() {
        for (final BufferPoolMXBean pool : ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class)) {
            if ("direct".equals(pool.getName())) {
                return pool.getMemoryUsed();
            }
        }
        throw new IllegalStateException("The JVM does not tell the memory of the network buffers");
    }

    private static final class TimeoutsOfAClient extends JettyClient {

        private long forTheReply() {
            return client.getIdleTimeout();
        }

        private long forTheConnection() {
            return client.getConnectTimeout();
        }
    }

    private void startServer(final boolean useHttps) throws Exception {
        if (useHttps) {
            keystore = createKeystore();
        }
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = socket.getLocalPort();
        }
        server = new JettyServer();
        server.initServer(new InetSocketAddress("127.0.0.1", port), useHttps, keystore, PASSWORD);
        server.addContextHandler(new Handler());
        server.startServer();
    }

    private static String createKeystore() throws Exception {
        final File file = new File(FOLDER.getRoot(), "server.jks");
        final Process keytool = new ProcessBuilder(
                System.getProperty("java.home") + File.separator + "bin" + File.separator + "keytool",
                "-genkeypair", "-alias", "server", "-keyalg", "EC", "-dname", "CN=the.server",
                "-keystore", file.getPath(), "-storepass", PASSWORD, "-keypass", PASSWORD)
                .inheritIO().start();
        assertEquals(0, keytool.waitFor());
        return file.getPath();
    }

    private Socket connect() throws IOException {
        final Socket socket = new Socket("127.0.0.1", port);
        socket.setSoTimeout(NO_ANSWER);
        return socket;
    }

    private String address(final String scheme, final String host, final String path) {
        return scheme + "://" + host + ":" + port + path;
    }

    /**
     * Posts a request, and returns the body of the answer, or its status line if
     * it is an error.
     */
    private String post(final Socket socket, final String path, final String host) throws IOException {
        try {
            socket.getOutputStream().write(("POST " + path + " HTTP/1.1\r\nHost: " + host + ":" + port
                    + "\r\nContent-Length: 1\r\n\r\nx").getBytes(StandardCharsets.US_ASCII));
            final InputStream in = socket.getInputStream();
            final StringBuilder head = new StringBuilder();
            while (head.indexOf("\r\n\r\n") < 0) {
                final int next = in.read();
                if (next < 0) {
                    return CLOSED;
                }
                head.append((char) next);
            }
            int length = 0;
            for (final String line : head.toString().split("\r\n")) {
                if (line.toLowerCase().startsWith("content-length:")) {
                    length = Integer.parseInt(line.substring(line.indexOf(':') + 1).trim());
                }
            }
            final String body = new String(in.readNBytes(length), StandardCharsets.UTF_8);
            final String status = head.substring(0, head.indexOf("\r\n"));
            return status.startsWith("HTTP/1.1 200 ") ? body : status;
        } catch (SocketTimeoutException ex) {
            return "no answer after " + NO_ANSWER + " ms";
        }
    }
}
