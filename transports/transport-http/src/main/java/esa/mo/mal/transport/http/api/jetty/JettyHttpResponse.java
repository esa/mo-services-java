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

import esa.mo.mal.transport.http.api.IHttpResponse;
import esa.mo.mal.transport.http.util.HttpApiImplException;
import esa.mo.mal.transport.http.util.MALHttpHeaders;
import java.io.DataOutputStream;
import java.io.IOException;
import javax.servlet.AsyncContext;
import javax.servlet.http.HttpServletResponse;

/**
 * An implementation of the AbstractHttpResponse interface based on
 * javax.servlet.http.HttpServletResponse.
 */
public class JettyHttpResponse implements IHttpResponse {

    protected final HttpServletResponse response;
    protected final AsyncContext async;

    /**
     * Constructor.
     *
     * @param response the HttpServletResponse object for initialisation of the
     * final field
     * @param async the asynchronous context that keeps the response open
     * until it is sent
     */
    public JettyHttpResponse(HttpServletResponse response, AsyncContext async) {
        this.response = response;
        this.async = async;
    }

    @Override
    public void setStatusCode(int statusCode) {
        response.setStatus(statusCode);
    }

    @Override
    public void setReferer(String referer) {
        setResponseHeader(MALHttpHeaders.FROM, referer);
    }

    @Override
    public void setResponseHeader(String headerName, String headerValue) {
        if (headerValue == null || headerValue.isEmpty()) {
            // A header with no value is left out rather than given one that
            // the MAL HTTP binding does not define.
            return;
        }
        response.setHeader(headerName, MALHttpHeaders.encodeValue(headerName, headerValue));
    }

    @Override
    public void writeFullResponseBody(byte[] data) throws HttpApiImplException {
        boolean written = false;
        try {
            response.setContentLength(data.length);
            DataOutputStream os = new DataOutputStream(response.getOutputStream());
            os.write(data);
            os.flush();
            written = true;
        } catch (IOException ex) {
            throw new HttpApiImplException("JettyHttpResponse: IOException at writeFullBody()", ex);
        } finally {
            if (!written) {
                // send() is not called any more. Without the end of this request,
                // the server would not read the next one on the connection.
                async.complete();
            }
        }
    }

    @Override
    public void send() throws HttpApiImplException {
        try {
            response.flushBuffer();
        } catch (IOException ex) {
            throw new HttpApiImplException("JettyHttpResponse: IOException at send()", ex);
        } finally {
            async.complete();
        }
    }
}
