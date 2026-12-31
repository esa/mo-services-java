/* ----------------------------------------------------------------------------
 * Copyright (C) 2024      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO Transport - HTTP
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
package esa.mo.mal.transport.http.connection;

import esa.mo.mal.transport.http.api.IPostClient;
import static esa.mo.mal.transport.http.HTTPBinding.RLOGGER;
import esa.mo.mal.transport.http.util.HttpApiImplException;
import esa.mo.mal.transport.http.util.HttpBody;
import esa.mo.mal.transport.http.util.MALHttpHeaders;
import esa.mo.mal.transport.http.util.SSLHelper;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.concurrent.locks.ReentrantLock;
import javax.net.ssl.HttpsURLConnection;

/**
 * An implementation of the AbstractPostClient interface based on
 * java.net.HttpURLConnection.
 *
 * Logging property to see the HTTP messages being sent:
 * sun.net.www.protocol.http.HttpURLConnection.level=ALL
 */
public class JdkClient implements IPostClient {

    protected HttpURLConnection connection;

    /**
     * Held while the response body is read.
     */
    private final ReentrantLock reading = new ReentrantLock();

    @Override
    public void initAndConnectClient(String remoteUrl, boolean useHttps,
            String keystoreFilename, String keystorePassword) throws HttpApiImplException {
        try {
            if (useHttps) {
                remoteUrl = remoteUrl.replaceAll("http://", "https://");
                URL url = new URI(remoteUrl).toURL();
                HttpsURLConnection httpsConnection = (HttpsURLConnection) url.openConnection();
                httpsConnection.setSSLSocketFactory(
                        SSLHelper.getSocketFactory(keystoreFilename, keystorePassword));
                connection = httpsConnection;
            } else {
                remoteUrl = remoteUrl.replaceAll("https://", "http://");
                URL url = new URI(remoteUrl).toURL();
                HttpURLConnection httpConnection = (HttpURLConnection) url.openConnection();
                connection = httpConnection;
            }
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
        } catch (MalformedURLException | URISyntaxException | IllegalArgumentException ex) {
            throw new HttpApiImplException("JdkClient: invalid URL at initAndConnectClient(): "
                    + remoteUrl, ex);
        } catch (IOException ex) {
            throw new HttpApiImplException("JdkClient: IOException at initAndConnectClient()", ex);
        }
    }

    @Override
    public void setRequestReferer(String referer) { // US-ASCII encoding
        setRequestHeader(MALHttpHeaders.FROM, referer);
    }

    @Override
    public void setRequestHeader(String headerName, String headerValue) {
        if (headerValue == null || headerValue.isEmpty()) {
            // A header with no value is left out rather than given one that
            // the MAL HTTP binding does not define.
            return;
        }

        headerValue = MALHttpHeaders.encodeValue(headerName, headerValue);
        connection.setRequestProperty(headerName, headerValue);
    }

    @Override
    public void writeFullRequestBody(byte[] data) throws HttpApiImplException {
        // Without a fixed length, the JDK sends the request a second time by
        // itself when the connection ends without an answer, and the provider
        // would run the operation twice
        connection.setFixedLengthStreamingMode(data.length);
        try {
            DataOutputStream os = new DataOutputStream(connection.getOutputStream());
            os.write(data);
            os.flush();
        } catch (IOException ex) {
            RLOGGER.severe(ex.getMessage());
            throw new HttpApiImplException("JdkClient: IOException at writeFullRequestBody()", ex);
        }
    }

    @Override
    public void sendRequest() throws HttpApiImplException {
        // do nothing
    }

    @Override
    public int getStatusCode() throws HttpApiImplException {
        try {
            return connection.getResponseCode();
        } catch (IOException ex) {
            throw new HttpApiImplException("JdkClient: IOException at getStatusCode()", ex);
        }
    }

    @Override
    public String getResponseReferer() {
        return getResponseHeader(MALHttpHeaders.FROM);
    }

    @Override
    public String getResponseHeader(String headerName) {
        String headerValue = connection.getHeaderField(headerName);
        return MALHttpHeaders.decodeValue(headerName, headerValue);
    }

    @Override
    public byte[] readFullResponseBody() throws HttpApiImplException {
        reading.lock();
        try {
            int statusCode = connection.getResponseCode();
            int packetSize = connection.getContentLength();
            if (packetSize < 0) {
                packetSize = 0;
            }
            if (statusCode < 300) {
                return HttpBody.read(connection.getInputStream(), packetSize);
            } else {
                return new byte[0];
            }
        } catch (IOException ex) {
            throw new HttpApiImplException("JdkClient: IOException at readFullResponseBody()", ex);
        } finally {
            reading.unlock();
        }
    }

    @Override
    public void shutDown() throws HttpApiImplException {
        // A thread that waits for the response can connect again after the
        // disconnect. With these timeouts, it then gives up at once.
        connection.setConnectTimeout(1);
        connection.setReadTimeout(1);
        if (!reading.tryLock()) {
            // The disconnect would wait until the other thread has read the body
            return;
        }
        try {
            connection.disconnect();
        } catch (RuntimeException ex) {
            // The other thread closed the connection in this moment
            throw new HttpApiImplException("JdkClient: RuntimeException at shutDown()", ex);
        } finally {
            reading.unlock();
        }
    }

    @Override
    public String toString() {
        return "headers: " + (connection != null && !connection.getHeaderFields().isEmpty()
                ? connection.getHeaderFields().toString() : "");
    }
}
