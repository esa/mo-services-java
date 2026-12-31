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
package esa.mo.mal.transport.http.receiving;

import esa.mo.mal.transport.http.HTTPBinding;
import static esa.mo.mal.transport.http.HTTPBinding.RLOGGER;
import esa.mo.mal.transport.http.api.IPostClient;
import esa.mo.mal.transport.http.util.HttpApiImplException;
import esa.mo.mal.transport.http.util.StatusCodeHelper;
import java.util.logging.Level;
import org.ccsds.moims.mo.mal.MALHelper;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;

/**
 * Implementation of the Runnable interface. Allows shutting down the HTTP
 * client in a separate thread in case non-blocking wait for the HTTP response
 * is needed. If the exchange fails, the sender of the message is told.
 */
public class HTTPClientShutDown implements Runnable {

    protected final IPostClient client;
    protected final MALMessageHeader sent;
    protected final HTTPBinding transport;
    private volatile boolean cancelled = false;

    /**
     * Constructor.
     *
     * @param client the AbstractPostClient
     * @param sent the header of the message sent
     * @param transport The parent HTTP transport.
     */
    public HTTPClientShutDown(IPostClient client, MALMessageHeader sent, HTTPBinding transport) {
        this.client = client;
        this.sent = sent;
        this.transport = transport;
    }

    @Override
    public void run() {
        try {
            processHttpResponse(client);
        } catch (HttpApiImplException ex) {
            // The connection broke, or the response is not a MAL message
            if (!cancelled) {
                transport.exchangeFailed(sent, MALHelper.DELIVERY_FAILED_ERROR_NUMBER,
                        (ex.getCause() == null) ? ex.getMessage() : ex.getCause().toString());
            }
        } catch (Throwable ex) {
            if (!cancelled) {
                RLOGGER.log(Level.SEVERE, "Could not process an HTTP response", ex);
                transport.exchangeFailed(sent, MALHelper.INTERNAL_ERROR_NUMBER, ex.toString());
            }
        } finally {
            shutDownClient();
        }
    }

    /**
     * Stops waiting for the HTTP response, because the transport closes. This
     * is not reported as a failure of the exchange.
     */
    public void cancel() {
        cancelled = true;
        shutDownClient();
    }

    private synchronized void shutDownClient() {
        try {
            client.shutDown();
        } catch (HttpApiImplException ex) {
            RLOGGER.log(Level.WARNING, "Could not shut down an HTTP client", ex);
        }
    }

    /**
     * Processes the HTTP response after submitting the request
     *
     * @param client the AbstractPostClient
     * @throws HttpApiImplException in case an error occurs when trying to read
     * the response from the HTTP client
     */
    protected void processHttpResponse(IPostClient client) throws HttpApiImplException {
        int statusCode = client.getStatusCode(); // should always be "204 No Content"

        if (statusCode >= 300) {
            failWithStatus(statusCode);
        }
    }

    /**
     * Ends the interaction of the message sent, because the HTTP response has
     * only a status, and carries no MAL message.
     *
     * @param statusCode The status code of the response.
     */
    protected void failWithStatus(int statusCode) {
        transport.exchangeFailed(sent, (statusCode >= 400)
                ? StatusCodeHelper.getMALErrorFromStatusCode(statusCode)
                : MALHelper.DELIVERY_FAILED_ERROR_NUMBER,
                "The HTTP status " + statusCode + " came back, without a MAL message");
    }
}
