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

import esa.mo.mal.transport.http.HTTPBinding;
import static esa.mo.mal.transport.http.HTTPBinding.RLOGGER;
import esa.mo.mal.transport.http.api.IHttpRequest;
import esa.mo.mal.transport.http.util.HttpApiImplException;
import esa.mo.mal.transport.http.util.HttpBody;
import esa.mo.mal.transport.http.util.MALHttpHeaders;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsExchange;
import java.io.IOException;
import java.io.OutputStream;
import java.util.logging.Level;

/**
 * An implementation of the AbstractHttpRequest interface based on
 * com.sun.net.httpserver.HttpExchange.
 */
public class JdkHttpRequest implements IHttpRequest {

    protected final HttpExchange httpExchange;

    /**
     * Constructor.
     *
     * @param httpExchange the HttpExchange object for initialisation of the
     * final field
     */
    public JdkHttpRequest(HttpExchange httpExchange) {
        this.httpExchange = httpExchange;
    }

    @Override
    public String getRequestUrl() {
        String host = getRequestHeader("Host");
        String path = httpExchange.getRequestURI().getPath();

        StringBuilder sb = new StringBuilder();
        if (!host.startsWith("http")) {
            if (httpExchange instanceof HttpsExchange) {
                sb.append("https://");
            } else {
                sb.append("http://");
            }
        }
        sb.append(host);
        sb.append(path);
        return sb.toString();
    }

    @Override
    public String getReferer() {
        return getRequestHeader(MALHttpHeaders.FROM);
    }

    @SuppressWarnings("restriction")
    @Override
    public String getRequestHeader(String headerName) {
        String headerValue = httpExchange.getRequestHeaders().getFirst(headerName);
        // A header carrying no value is left out by this transport, and older
        // versions of it sent a placeholder instead. Both mean an empty value.
        if (MALHttpHeaders.carriesNoValue(headerValue)) {
            HTTPBinding.RLOGGER.log(Level.FINE, "Header not set: {0}", headerName);
            headerValue = "";
        }

        return MALHttpHeaders.decodeValue(headerName, headerValue);
    }

    @Override
    public byte[] readFullBody() throws HttpApiImplException {
        try {
            int packetSize = 0;
            String contentLength = httpExchange.getRequestHeaders().getFirst("Content-Length");
            if (contentLength != null) {
                packetSize = Integer.parseInt(contentLength);
            }
            return HttpBody.read(httpExchange.getRequestBody(), packetSize);
        } catch (IOException ex) {
            RLOGGER.severe(ex.getMessage());
            throw new HttpApiImplException("JdkHttpRequest: IOException at readFullBody()", ex);
        }
    }

    @Override
    public void discardBody() throws HttpApiImplException {
        try {
            httpExchange.getRequestBody().transferTo(OutputStream.nullOutputStream());
        } catch (IOException ex) {
            throw new HttpApiImplException("JdkHttpRequest: IOException at discardBody()", ex);
        }
    }
}
