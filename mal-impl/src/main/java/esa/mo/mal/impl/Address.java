/* ----------------------------------------------------------------------------
 * Copyright (C) 2013      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO MAL Java Implementation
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
package esa.mo.mal.impl;

import esa.mo.mal.impl.transport.ChainChannel;
import esa.mo.mal.impl.transport.TransportMessage;
import org.ccsds.moims.mo.mal.provider.MALInteractionHandler;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;

/**
 * Simple struct style class for holding an endpoint and its details.
 */
public final class Address {

    /**
     * The endpoint to use with this Address.
     */
    private final MALEndpoint endpoint;
    /**
     * The authentication Id of this Address.
     */
    private final Blob authenticationId;
    /**
     * The internal interaction handler that uses this address.
     */
    private final MALInteractionHandler handler;
    /**
     * The message to answer; null to answer by address.
     */
    private final TransportMessage received;

    /**
     * Constructor.
     *
     * @param endpoint Endpoint.
     * @param authenticationId Authentication identifier.
     * @param handler Interaction handler.
     */
    public Address(MALEndpoint endpoint, Blob authenticationId, MALInteractionHandler handler) {
        this(endpoint, authenticationId, handler, null);
    }

    private Address(MALEndpoint endpoint, Blob authenticationId, MALInteractionHandler handler,
            TransportMessage received) {
        this.endpoint = endpoint;
        this.authenticationId = authenticationId;
        this.handler = handler;
        this.received = received;
    }

    /**
     * Returns this address for the answers to one message.
     *
     * @param message The received message, or null if it is not known.
     * @return The address that answers that message.
     */
    Address answering(final TransportMessage message) {
        return (message == null) ? this : new Address(endpoint, authenticationId, handler, message);
    }

    /**
     * Returns the message to answer.
     *
     * @return The received message, or null to answer by address.
     */
    TransportMessage getReceived() {
        return received;
    }

    /**
     * Returns the connection to answer over.
     *
     * @return The connection, or null if there is none.
     */
    public ChainChannel getConnection() {
        return (received == null) ? null : received.getConnection();
    }

    /**
     * Returns the endpoint of this address.
     *
     * @return The endpoint of this address.
     */
    public MALEndpoint getEndpoint() {
        return endpoint;
    }

    /**
     * Returns the authentication id.
     *
     * @return The authentication id.
     */
    public Blob getAuthenticationId() {
        return authenticationId;
    }

    /**
     * Returns the handler.
     *
     * @return The handler.
     */
    public MALInteractionHandler getHandler() {
        return handler;
    }

    @Override
    public String toString() {
        return "Address(uri=" + endpoint.getURI() + " - authenticationId=" + authenticationId + ")";
    }
}
