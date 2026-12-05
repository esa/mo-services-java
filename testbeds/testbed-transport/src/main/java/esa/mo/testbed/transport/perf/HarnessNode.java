/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO Transport Testbed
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
package esa.mo.testbed.transport.perf;

import esa.mo.mal.impl.transport.chain.Chain;
import esa.mo.mal.impl.transport.chain.ChainBuilder;
import esa.mo.testbed.transport.adapter.TransportAdapter;
import esa.mo.testbed.transport.adapter.TransportNode;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.InboundSink;
import org.ccsds.moims.mo.mal.transport.chain.Link;

/**
 * One node of a run, set up as a transport in chain mode sets itself up: one
 * {@link Chain} per link, outgoing or incoming, with the scenario's egress
 * capacity, delivering directly on the receiving thread. Every link is
 * instrumented.
 */
final class HarnessNode implements InboundSink {

    /**
     * Receives what the node's chains deliver.
     */
    interface Handler {

        void delivered(HarnessNode node, Link link, ByteBuffer payload, long now);
    }

    private static final Logger LOGGER = Logger.getLogger(HarnessNode.class.getName());

    final int index;
    private final TransportAdapter adapter;
    private final Scenario scenario;
    private final StepTimes steps;
    private final InstrumentedLink.Wire wire;
    private final Recorders recorders;
    private final Handler handler;
    private final Map<Link, Chain> chains = new ConcurrentHashMap<Link, Chain>();
    private final Map<Integer, Chain> back = new ConcurrentHashMap<Integer, Chain>();
    private final AtomicLong linksLost = new AtomicLong();
    private volatile boolean closing;
    private TransportNode node;
    private CapabilitySet capabilities;

    HarnessNode(final int index, final TransportAdapter adapter, final Scenario scenario,
            final StepTimes steps, final InstrumentedLink.Wire wire, final Recorders recorders,
            final Handler handler) {
        this.index = index;
        this.adapter = adapter;
        this.scenario = scenario;
        this.steps = steps;
        this.wire = wire;
        this.recorders = recorders;
        this.handler = handler;
    }

    void open() throws Exception {
        node = adapter.openNode(this);
        capabilities = node.driver().capabilities();
    }

    URI address() {
        return node.address();
    }

    CapabilitySet capabilities() {
        return capabilities;
    }

    long linksLost() {
        return linksLost.get();
    }

    /**
     * Opens a new link to another node, with its own chain.
     */
    Chain connect(final URI remote) throws MALException {
        final Link link = node.driver().connect(remote, Collections.<String, Object>emptyMap());
        return chainOf(link);
    }

    /**
     * The chain to reply through when links only send: one link back to each
     * node that sent to this one, opened on first use.
     */
    Chain chainBackTo(final int nodeIndex, final URI address) throws MALException {
        final Chain existing = back.get(nodeIndex);
        if (existing != null) {
            return existing;
        }
        synchronized (back) {
            final Chain again = back.get(nodeIndex);
            if (again != null) {
                return again;
            }
            final Chain chain = connect(address);
            back.put(nodeIndex, chain);
            return chain;
        }
    }

    /**
     * The chain of a link, built on first use.
     */
    Chain chainOf(final Link link) throws MALException {
        final Chain existing = chains.get(link);
        if (existing != null) {
            return existing;
        }
        synchronized (chains) {
            final Chain again = chains.get(link);
            if (again != null) {
                return again;
            }
            final Chain chain = ChainBuilder
                    .overLink(new InstrumentedLink(link, adapter, steps, wire, recorders), capabilities)
                    .egressCapacity(scenario.egressCapacity())
                    .egressBytes(scenario.egressBytes())
                    .directDelivery()
                    .deliveringTo(x -> deliver(link, x))
                    .build();
            chains.put(link, chain);
            return chain;
        }
    }

    private void deliver(final Link link, final Exchange exchange) {
        handler.delivered(this, link, adapter.payload(exchange.bytes()), System.nanoTime());
    }

    @Override
    public void onFrame(final Link link, final ByteBuffer frame) {
        if (closing) {
            return;
        }
        final long now = System.nanoTime();
        final Payload payload = Payload.decode(adapter.payload(frame));
        if (payload != null) {
            recorders.arrived(payload, now);
        }
        try {
            chainOf(link).inbound(link, frame);
        } catch (MALException | RuntimeException ex) {
            LOGGER.log(Level.WARNING, "Could not process a frame", ex);
        }
    }

    @Override
    public void onClosed(final Link link) {
        final Chain chain = chains.remove(link);
        if (chain != null) {
            back.values().remove(chain);
            if (!closing) {
                linksLost.incrementAndGet();
            }
            chain.close();
        }
    }

    void close() {
        closing = true;
        for (final Chain chain : new ArrayList<Chain>(chains.values())) {
            chain.close();
        }
        chains.clear();
        back.clear();
        if (node != null) {
            node.close();
        }
    }
}
