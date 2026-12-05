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
package esa.mo.mal.impl.transport.chain;

import java.util.Objects;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;

/**
 * The ordered-flow identity: {@code (from, to, service area, service,
 * operation)}, with no session (descoped in MALv3). It is both the ordering
 * context (the sender's {@code orderSeq} counter and the receiver's reorder
 * buffer are namespaced per flow) and the fairness/back-pressure unit at the
 * egress scheduler, so independent flows never block one another. The area is
 * included because a service number is only unique within its area.
 *
 * <p>
 * Immutable and value-equal, so it is usable as a map key. It is derived
 * entirely from existing header fields, so nothing new rides the wire to carry
 * it.
 */
public final class Flow {

    private final URI from;
    private final URI to;
    private final UShort area;
    private final UShort service;
    private final UShort operation;

    Flow(final URI from, final URI to, final UShort area, final UShort service,
            final UShort operation) {
        this.from = from;
        this.to = to;
        this.area = area;
        this.service = service;
        this.operation = operation;
    }

    /**
     * The flow of a message that has no header (framework-internal traffic).
     */
    static final Flow ANONYMOUS = new Flow(null, null, null, null, null);

    /**
     * Derives the flow of a message from its header.
     *
     * @param header The MAL message header, or null.
     * @return The flow the message belongs to; {@link #ANONYMOUS} if the header
     * is null.
     */
    public static Flow of(final MALMessageHeader header) {
        if (header == null) {
            return ANONYMOUS;
        }
        final Identifier from = header.getFrom();
        final Identifier to = header.getTo();
        return new Flow((from != null) ? new URI(from.getValue()) : null,
                (to != null) ? new URI(to.getValue()) : null,
                header.getServiceArea(), header.getService(), header.getOperation());
    }

    @Override
    public boolean equals(final Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof Flow)) {
            return false;
        }
        final Flow other = (Flow) obj;
        return Objects.equals(from, other.from)
                && Objects.equals(to, other.to)
                && Objects.equals(area, other.area)
                && Objects.equals(service, other.service)
                && Objects.equals(operation, other.operation);
    }

    @Override
    public int hashCode() {
        return Objects.hash(from, to, area, service, operation);
    }

    @Override
    public String toString() {
        return "Flow[" + from + "->" + to + " " + area + "/" + service + "/" + operation + "]";
    }
}
