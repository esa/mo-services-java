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

import static esa.mo.mal.transport.http.HTTPBinding.RLOGGER;
import esa.mo.mal.transport.http.api.IPostClient;
import esa.mo.mal.transport.http.util.HttpApiImplException;
import java.util.logging.Level;
import org.ccsds.moims.mo.mal.structures.Identifier;

/**
 * Implementation of the Runnable interface. Allows shutting down the HTTP
 * client in a separate thread in case non-blocking wait for the HTTP response
 * is needed.
 */
public class HTTPClientShutDown implements Runnable {

    protected final IPostClient client;
    private final Identifier uriTo;

    /**
     * Constructor.
     *
     * @param client the AbstractPostClient
     * @param uriTo the destination of the message sent, for the log
     */
    public HTTPClientShutDown(IPostClient client, Identifier uriTo) {
        this.client = client;
        this.uriTo = uriTo;
    }

    @Override
    public void run() {
        try {
            int statusCode = client.getStatusCode(); // should always be "204 No Content"
            client.shutDown();
            if (statusCode >= 400) {
                RLOGGER.log(Level.WARNING, "The HTTP status {0} came back for a message to {1}",
                        new Object[]{statusCode, uriTo});
            }
        } catch (HttpApiImplException ex) {
            throw new RuntimeException("HTTPClientShutDown: HttpApiImplException at run()", ex);
        }
    }
}
