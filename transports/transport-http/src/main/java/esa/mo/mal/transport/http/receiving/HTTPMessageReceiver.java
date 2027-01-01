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

import esa.mo.mal.impl.transport.TransportMessage;
import esa.mo.mal.impl.transport.UnreadableMessageLog;
import esa.mo.mal.transport.http.HTTPBinding;
import esa.mo.mal.transport.http.OpenHttpResponse;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;

/**
 * The HTTP message receiver. Holds a reference to the transport instance that
 * created it and defines a single method for the reception of an encoded
 * message.
 */
public class HTTPMessageReceiver {

    private final HTTPBinding transport;
    private final MALMessageHeader header;
    private final int statusCode;
    private final int bodyEncodingId;
    private final OpenHttpResponse replyHandle;

    /**
     * Creates a new instance of HTTPMessageReceiver
     *
     * @param transport The transport instance to pass received messages to.
     * @param header The message header.
     * @param statusCode The status code.
     * @param bodyEncodingId The body encoding identifier named by the HTTP
     * headers.
     * @param replyHandle The open HTTP response to the message, or null.
     */
    public HTTPMessageReceiver(HTTPBinding transport, MALMessageHeader header, int statusCode,
            int bodyEncodingId, OpenHttpResponse replyHandle) {
        this.transport = transport;
        this.header = header;
        this.statusCode = statusCode;
        this.bodyEncodingId = bodyEncodingId;
        this.replyHandle = replyHandle;
    }

    /**
     * Used to pass an encoded message to a HTTP Transport instance.
     *
     * @param packet The encoded message.
     */
    public void receive(final byte[] packet) {
        try {
            TransportMessage malMsg = transport.decodeMessage(new HTTPHeaderAndBody(
                    header, packet, statusCode, bodyEncodingId, replyHandle));
            transport.receiveMessage(malMsg);
        } catch (MALException ex) {
            UnreadableMessageLog.log(header.getFrom(), "its encoding", ex);
        }
    }
}
