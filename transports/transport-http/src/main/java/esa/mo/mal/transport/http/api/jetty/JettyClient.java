/* ----------------------------------------------------------------------------
 * Copyright (C) 2014      European Space Agency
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
package esa.mo.mal.transport.http.api.jetty;

import esa.mo.mal.transport.http.api.IPostClient;
import esa.mo.mal.transport.http.util.BodyTooLargeException;
import esa.mo.mal.transport.http.util.HttpApiImplException;
import esa.mo.mal.transport.http.util.HttpCompression;
import esa.mo.mal.transport.http.util.MALHttpHeaders;
import esa.mo.mal.transport.http.util.SSLHelper;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.SSLContext;
import org.eclipse.jetty.client.BytesRequestContent;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.InputStreamResponseListener;
import org.eclipse.jetty.client.Request;
import org.eclipse.jetty.client.Response;
import org.eclipse.jetty.util.ssl.SslContextFactory;
import org.eclipse.jetty.util.thread.QueuedThreadPool;
import org.eclipse.jetty.util.thread.ScheduledExecutorScheduler;

/**
 * An implementation of the AbstractPostClient interface based on
 * org.eclipse.jetty.client.HttpClient.
 */
public class JettyClient implements IPostClient {

    protected HttpClient client;
    protected Request request;
    protected Response response;
    /** How long the client tries to connect, in milliseconds. */
    private static final long CONNECT_TIMEOUT = 15000;
    private int maxResponseBytes = Integer.MAX_VALUE;
    private InputStreamResponseListener listener;

    @Override
    public void initAndConnectClient(String remoteUrl, boolean useHttps,
            String keystoreFilename, String keystorePassword) throws HttpApiImplException {
        try {
            if (useHttps) {
                remoteUrl = remoteUrl.replaceAll("http://", "https://");
                SSLContext sslContext = SSLHelper.createSSLContext(keystoreFilename, keystorePassword);
                SslContextFactory.Client sslFactory = new SslContextFactory.Client();
                sslFactory.setSslContext(sslContext);
                client = new HttpClient();
                client.setSslContextFactory(sslFactory);
            } else {
                remoteUrl = remoteUrl.replaceAll("https://", "http://");
                client = new HttpClient();
            }
            // Fails for an invalid address, before the client starts its threads
            request = client.POST(remoteUrl);
            // Each request that waits for its response has a client of its own, which
            // starts with one thread instead of 8. The threads do not keep the Java
            // process alive.
            String name = "HttpClient@" + Integer.toHexString(client.hashCode());
            QueuedThreadPool threads = new QueuedThreadPool(200, 1);
            threads.setName(name);
            threads.setDaemon(true);
            client.setExecutor(threads);
            client.setScheduler(new ScheduledExecutorScheduler(name + "-scheduler", true));
            client.setConnectTimeout(CONNECT_TIMEOUT);
            // No limit: a reply can come at any time after its request
            client.setIdleTimeout(0);
            client.start();
            // The transport codes the bodies itself (HttpCompression), as with
            // the JDK client: no automatic Accept-Encoding or decoding. Cleared
            // after start, which installs the default decoders.
            client.getContentDecoderFactories().clear();
        } catch (Exception ex) {
            throw new HttpApiImplException("JettyClient: Exception at initAndConnectClient()", ex);
        }
    }

    @Override
    public void setMaxResponseBytes(int bytes) {
        maxResponseBytes = bytes;
    }

    @Override
    public void setRequestReferer(String referer) {
        setRequestHeader(MALHttpHeaders.FROM, referer);
    }

    @Override
    public void setRequestHeader(String headerName, String headerValue) {
        if (headerValue == null || headerValue.isEmpty()) {
            // A header with no value is left out rather than given one that
            // the MAL HTTP binding does not define.
            return;
        }
        if ("Host".equalsIgnoreCase(headerName)) {
            // The client sets the Host header from the URL it posts to, with
            // the port; the value given here carries the host only. The JDK
            // client ignores a Host header set by the caller in the same way.
            return;
        }
        request.headers(headers -> headers.add(headerName,
                MALHttpHeaders.encodeValue(headerName, headerValue)));
    }

    @Override
    public void writeFullRequestBody(byte[] data) throws HttpApiImplException {
        request.headers(headers -> headers.add("Content-Length", String.valueOf(data.length)))
                .body(new BytesRequestContent(data));
    }

    @Override
    public void sendRequest() throws HttpApiImplException {
        // Does not wait for the response, unlike request.send(): the next message
        // to the same provider is only sent after this one
        final CompletableFuture<Void> sent = new CompletableFuture<>();
        listener = new InputStreamResponseListener();
        request.onRequestSuccess(all -> sent.complete(null))
                .onRequestFailure((all, failure) -> sent.completeExceptionally(failure))
                // The provider can refuse a request before it has read all of it
                .onResponseHeaders(early -> sent.complete(null))
                .send(listener);
        try {
            sent.get();
        } catch (InterruptedException ex) {
            throw new HttpApiImplException("JettyClient: InterruptedException at sendRequest()", ex);
        } catch (ExecutionException ex) {
            throw new HttpApiImplException("JettyClient: ExecutionException at sendRequest()", ex);
        }
    }

    /** Waits until the response begins, however long it takes. */
    private void awaitResponse() throws HttpApiImplException {
        try {
            response = listener.get(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
        } catch (InterruptedException ex) {
            throw new HttpApiImplException("JettyClient: InterruptedException at awaitResponse()", ex);
        } catch (TimeoutException ex) {
            throw new HttpApiImplException("JettyClient: TimeoutException at awaitResponse()", ex);
        } catch (ExecutionException ex) {
            throw new HttpApiImplException("JettyClient: ExecutionException at awaitResponse()", ex);
        }
    }

    private long contentLength() {
        return response.getHeaders().getLongField(HttpCompression.CONTENT_LENGTH);
    }

    @Override
    public int getStatusCode() throws HttpApiImplException {
        awaitResponse();
        return response.getStatus();
    }

    @Override
    public String getResponseReferer() {
        return getResponseHeader(MALHttpHeaders.FROM);
    }

    @Override
    public String getResponseHeader(String headerName) {
        return MALHttpHeaders.decodeValue(headerName, response.getHeaders().get(headerName));
    }

    @Override
    public byte[] readFullResponseBody() throws HttpApiImplException {
        awaitResponse();
        if (contentLength() > maxResponseBytes) {
            throw new BodyTooLargeException("Refused a message of " + contentLength()
                    + " bytes: the maximum is " + maxResponseBytes);
        }
        try {
            final InputStream in = listener.getInputStream();
            final byte[] body = in.readNBytes(maxResponseBytes);
            if (in.read() >= 0) {
                // Not every response declares its length
                throw new BodyTooLargeException("Refused a message of more than "
                        + maxResponseBytes + " bytes");
            }
            return body;
        } catch (IOException ex) {
            throw new HttpApiImplException("JettyClient: IOException at readFullResponseBody()", ex);
        }
    }

    @Override
    public void shutDown() throws HttpApiImplException {
        try {
            client.stop();
        } catch (Exception ex) {
            throw new HttpApiImplException("JettyClient: Exception at shutDown()", ex);
        }
    }
}
