/* ----------------------------------------------------------------------------
 * Copyright (C) 2014      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO TCP/IP Transport Framework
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
package esa.mo.mal.transport.tcpip;

import java.net.ServerSocket;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALRequestOperation;
import org.ccsds.moims.mo.mal.MOErrorException;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UInteger;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALMessageListener;
import org.junit.Assume;
import org.junit.Test;

/**
 * Manual throughput comparison of the existing socket plumbing and the chain
 * mode: the same request/response workload over real endpoints. Not part of the
 * normal build; run with
 * {@code mvn -pl transports/transport-tcpip test -Dtest=TCPIPChainModeBenchmark -Dchain.benchmark=true}.
 */
public class TCPIPChainModeBenchmark {

    private static final String ENCODING_PROPERTY = "org.ccsds.moims.mo.mal.encoding.protocol.maltcp";
    private static final String FIXED_BINARY = "esa.mo.mal.encoder.binary.fixed.FixedBinaryStreamFactory";
    private static final int WARMUP = 5000;
    private static final int REQUESTS = 20000;
    private static final int THREADS = 4;
    private static final int ROUNDS = 3;

    @Test(timeout = 600000)
    public void compareThroughput() throws Exception {
        Assume.assumeTrue("benchmark not requested", Boolean.getBoolean("chain.benchmark"));
        TestArea.register();
        System.setProperty(ENCODING_PROPERTY, FIXED_BINARY);
        // consumer mode / provider mode: locates which side carries a cost.
        final boolean[][] modes = {{false, false}, {true, true}, {true, false}, {false, true}};
        for (int round = 1; round <= ROUNDS; round++) {
            for (final boolean[] mode : modes) {
                run(mode[0], mode[1], WARMUP);
                final long nanos = run(mode[0], mode[1], REQUESTS);
                System.out.printf("BENCH round %d consumer=%-8s provider=%-8s %6d req/s%n",
                        round, mode[0] ? "chain" : "existing", mode[1] ? "chain" : "existing",
                        (long) (REQUESTS / (nanos / 1e9)));
            }
        }
    }

    private long run(final boolean consumerChain, final boolean providerChain,
            final int requests) throws Exception {
        final TCPIPTransport provider = transport(providerChain, freePort());
        final TCPIPTransport consumer = transport(consumerChain, -1);
        final ExecutorService senders = Executors.newFixedThreadPool(THREADS);
        try {
            final MALEndpoint providerEp = provider.createEndpoint("provider", null, null);
            providerEp.setMessageListener(new Listener() {
                @Override
                public void onMessage(final MALEndpoint ep, final MALMessage msg) {
                    try {
                        ep.sendMessage(ep.createMessage(new Blob(), msg.getHeader().getFromURI(),
                                null, InteractionType.REQUEST,
                                MALRequestOperation.REQUEST_RESPONSE_STAGE,
                                msg.getHeader().getTransactionId(), new UShort(TestArea.AREA),
                                new UShort(TestArea.SERVICE), new UShort(TestArea.REQUEST),
                                new UOctet(TestArea.AREA_VERSION), false, new NamedValueList(),
                                null, new Identifier("r")));
                    } catch (Exception ex) {
                        throw new RuntimeException(ex);
                    }
                }
            });
            providerEp.startMessageDelivery();

            final CountDownLatch done = new CountDownLatch(requests);
            final MALEndpoint consumerEp = consumer.createEndpoint("consumer", null, null);
            consumerEp.setMessageListener(new Listener() {
                @Override
                public void onMessage(final MALEndpoint ep, final MALMessage msg) {
                    done.countDown();
                }
            });
            consumerEp.startMessageDelivery();

            final URI to = providerEp.getURI();
            final long start = System.nanoTime();
            for (int t = 0; t < THREADS; t++) {
                final int offset = t;
                senders.submit(() -> {
                    for (int i = offset; i < requests; i += THREADS) {
                        consumerEp.sendMessage(consumerEp.createMessage(new Blob(), to,
                                new Time(System.currentTimeMillis()), InteractionType.REQUEST,
                                MALRequestOperation.REQUEST_STAGE, (long) i,
                                new UShort(TestArea.AREA), new UShort(TestArea.SERVICE),
                                new UShort(TestArea.REQUEST), new UOctet(TestArea.AREA_VERSION),
                                false, new NamedValueList(), null, new Identifier("q"),
                                new UInteger(i)));
                    }
                    return null;
                });
            }
            if (!done.await(300, TimeUnit.SECONDS)) {
                throw new AssertionError("only " + (requests - done.getCount()) + " replies");
            }
            return System.nanoTime() - start;
        } finally {
            senders.shutdownNow();
            consumer.close();
            provider.close();
        }
    }

    private static TCPIPTransport transport(final boolean chain, final int serverPort)
            throws MALException {
        final Map<String, String> props = new HashMap<String, String>();
        if (serverPort > 0) {
            props.put("org.ccsds.moims.mo.mal.transport.tcpip.host", "127.0.0.1");
            props.put("org.ccsds.moims.mo.mal.transport.tcpip.port", Integer.toString(serverPort));
        }
        if (chain) {
            props.put(TCPIPTransport.PROPERTY_CHAIN, "true");
        }
        final TCPIPTransport transport = new TCPIPTransport("maltcp", '/', true, props);
        transport.init();
        return transport;
    }

    private static int freePort() throws Exception {
        try (ServerSocket probe = new ServerSocket(0)) {
            return probe.getLocalPort();
        }
    }

    private abstract static class Listener implements MALMessageListener {

        @Override
        public void onMessages(final MALEndpoint ep, final MALMessage[] msgs) {
            for (final MALMessage m : msgs) {
                onMessage(ep, m);
            }
        }

        @Override
        public void onInternalError(final MALEndpoint ep, final Throwable err) {
        }

        @Override
        public void onTransmitError(final MALEndpoint ep, final MALMessageHeader header,
                final MOErrorException error, final Map qosMap) {
        }
    }
}
