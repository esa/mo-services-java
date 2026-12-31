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
import java.util.concurrent.ExecutionException;
import javax.net.ssl.SSLContext;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.api.Request;
import org.eclipse.jetty.client.api.Response;
import org.eclipse.jetty.client.util.BytesContentProvider;
import org.eclipse.jetty.client.util.FutureResponseListener;
import org.eclipse.jetty.util.ssl.SslContextFactory;

/**
 * An implementation of the AbstractPostClient interface based on
 * org.eclipse.jetty.client.HttpClient.
 */
public class JettyClient implements IPostClient {

    protected HttpClient client;
    protected Request request;
    protected Response response;
    /**
     * Jetty cannot grow its response buffer beyond 1 GiB, and the request for a
     * longer response would never end.
     */
    private static final int MAX_BUFFER_BYTES = (1 << 30) - 1;
    private int maxResponseBytes = MAX_BUFFER_BYTES;
    private byte[] responseBody;

    @Override
    public void initAndConnectClient(String remoteUrl, boolean useHttps,
            String keystoreFilename, String keystorePassword) throws HttpApiImplException {
        try {
            if (useHttps) {
                remoteUrl = remoteUrl.replaceAll("http://", "https://");
                SSLContext sslContext = SSLHelper.createSSLContext(keystoreFilename, keystorePassword);
                SslContextFactory.Client sslFactory = new SslContextFactory.Client();
                sslFactory.setSslContext(sslContext);
                client = new HttpClient(sslFactory);
            } else {
                remoteUrl = remoteUrl.replaceAll("https://", "http://");
                client = new HttpClient();
            }
            client.start();
            // The transport codes the bodies itself (HttpCompression), as with
            // the JDK client: no automatic Accept-Encoding or decoding. Cleared
            // after start, which installs the default decoders.
            client.getContentDecoderFactories().clear();
            request = client.POST(remoteUrl);
        } catch (Exception ex) {
            throw new HttpApiImplException("JettyClient: Exception at initAndConnectClient()", ex);
        }
    }

    @Override
    public void setMaxResponseBytes(int bytes) {
        maxResponseBytes = Math.min(bytes, MAX_BUFFER_BYTES);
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
        request.header(headerName, MALHttpHeaders.encodeValue(headerName, headerValue));
    }

    @Override
    public void writeFullRequestBody(byte[] data) throws HttpApiImplException {
        request.header("Content-Length", String.valueOf(data.length)).content(new BytesContentProvider(data));
    }

    @Override
    public void sendRequest() throws HttpApiImplException {
        // request.send() would accept a response of at most 2 MiB
        final FutureResponseListener listener = new FutureResponseListener(request,
                maxResponseBytes) {
            @Override
            public void onHeaders(Response received) {
                response = received;
                super.onHeaders(received);
            }
        };
        try {
            request.send(listener);
            responseBody = listener.get().getContent();
        } catch (InterruptedException ex) {
            throw new HttpApiImplException("JettyClient: InterruptedException at sendRequest()", ex);
        } catch (ExecutionException ex) {
            if (response == null || contentLength() <= maxResponseBytes) {
                throw new HttpApiImplException("JettyClient: ExecutionException at sendRequest()", ex);
            }
            // The response is too long: readFullResponseBody() refuses it
        }
    }

    private long contentLength() {
        return response.getHeaders().getLongField(HttpCompression.CONTENT_LENGTH);
    }

    @Override
    public int getStatusCode() throws HttpApiImplException {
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
        if (responseBody == null) {
            throw new BodyTooLargeException("Refused a message of " + contentLength()
                    + " bytes: the maximum is " + maxResponseBytes);
        }
        return responseBody;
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
