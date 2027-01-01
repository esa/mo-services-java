/* ----------------------------------------------------------------------------
 * Copyright (C) 2027      European Space Agency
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
package esa.mo.mal.transport.http;

import esa.mo.mal.transport.http.api.IHttpResponse;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The HTTP response to a request that the MAL has not answered yet. The
 * received message carries it to its answer, which is written to it once.
 */
public final class OpenHttpResponse {

    private final Key key;
    private final AtomicReference<IHttpResponse> response;

    OpenHttpResponse(final Key key, final IHttpResponse response) {
        this.key = key;
        this.response = new AtomicReference<>(response);
    }

    Key key() {
        return key;
    }

    /**
     * @return The response, or null if it has been taken before.
     */
    IHttpResponse take() {
        return response.getAndSet(null);
    }

    /**
     * What an answer that is created from the header of its request alone has
     * in common with it. The sender of the request chooses all of it, so it
     * does not identify the request.
     */
    record Key(String consumer, String provider, Long transactionId) {

    }
}
