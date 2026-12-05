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

import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.transport.chain.Capability;
import org.ccsds.moims.mo.mal.transport.chain.CapabilitySet;
import org.ccsds.moims.mo.mal.transport.chain.ConcurrencyClass;
import org.ccsds.moims.mo.mal.transport.chain.Exchange;
import org.ccsds.moims.mo.mal.transport.chain.Inbound;
import org.ccsds.moims.mo.mal.transport.chain.InboundSink;
import org.ccsds.moims.mo.mal.transport.chain.Link;
import org.ccsds.moims.mo.mal.transport.chain.LinkDriver;
import org.ccsds.moims.mo.mal.transport.chain.Outbound;
import org.ccsds.moims.mo.mal.transport.chain.Stage;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import org.junit.Test;

/**
 * Tests the write outcome returned by {@link Chain#send}: completed once the
 * frame is written, and completed exceptionally — with the real cause — when a
 * stage drops or fails on the message or the link write fails. Also tests a
 * chain built over an already-open link.
 */
public class ChainWriteOutcomeTest {

    @Test(timeout = 30000)
    public void completesOnceWritten() throws Exception {
        final RecordingLinkDriver link = new RecordingLinkDriver(0, false);
        final Chain chain = ChainBuilder.over(link).stage(new IntCodecStage())
                .deliveringTo(e -> {
                }).build();
        try {
            final CompletableFuture<Void> written = chain.send(chain.outbound(null, 5));
            written.get(10, TimeUnit.SECONDS);
            assertEquals("[5]", link.sent.toString());
        } finally {
            chain.close();
        }
    }

    @Test(timeout = 30000)
    public void failsWhenAStageDropsTheMessage() throws Exception {
        assertSendFails(new FilterStage(false), "dropped");
    }

    @Test(timeout = 30000)
    public void failsWithTheStagesExceptionWhenAStageThrows() throws Exception {
        assertSendFails(new FilterStage(true), "injected");
    }

    /**
     * Same, on a worker pool, where the stage runs on another thread than the
     * sender: the outcome still reaches the sender.
     */
    @Test(timeout = 30000)
    public void outcomeReachesTheSenderFromAWorker() throws Exception {
        final ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            final Chain chain = ChainBuilder.over(new RecordingLinkDriver(0, false))
                    .stage(new FilterStage(true)).stage(new IntCodecStage())
                    .scheduler(pool).deliveringTo(e -> {
                    }).build();
            try {
                expectFailure(chain.send(chain.outbound(null, 1)), "injected");
            } finally {
                chain.close();
            }
        } finally {
            pool.shutdown();
        }
    }

    @Test(timeout = 30000)
    public void failsWithTheLinkErrorWhenTheWriteFails() throws Exception {
        final Chain chain = ChainBuilder.over(new FailingLinkDriver()).stage(new IntCodecStage())
                .deliveringTo(e -> {
                }).build();
        try {
            expectFailure(chain.send(chain.outbound(null, 1)), "link down");
        } finally {
            chain.close();
        }
    }

    /**
     * A chain over an already-open link: sending writes to that link, and frames
     * the caller feeds in are delivered.
     */
    @Test(timeout = 30000)
    public void chainOverAnExistingLink() throws Exception {
        final RecordingLinkDriver driver = new RecordingLinkDriver(0, false);
        final Link link = driver.connect(null, Collections.<String, Object>emptyMap());
        final List<Object> delivered = new CopyOnWriteArrayList<Object>();
        final CountDownLatch done = new CountDownLatch(1);
        final Chain chain = ChainBuilder.overLink(link, driver.capabilities())
                .stage(new IntCodecStage())
                .deliveringTo(e -> {
                    delivered.add(e.body());
                    done.countDown();
                }).build();
        try {
            chain.send(chain.outbound(null, 9)).get(10, TimeUnit.SECONDS);
            assertEquals("[9]", driver.sent.toString());

            final ByteBuffer frame = ByteBuffer.allocate(4).putInt(0, 77);
            chain.inbound(link, frame);
            assertTrue(done.await(10, TimeUnit.SECONDS));
            assertEquals("[77]", delivered.toString());
        } finally {
            chain.close();
        }
    }

    private static void assertSendFails(final Stage stage, final String messagePart)
            throws Exception {
        final Chain chain = ChainBuilder.over(new RecordingLinkDriver(0, false))
                .stage(stage).stage(new IntCodecStage())
                .deliveringTo(e -> {
                }).build();
        try {
            final CompletableFuture<Void> written;
            try {
                written = chain.send(chain.outbound(null, 1));
            } catch (MALException synchronous) {
                // Without a pool, a stage failure before the first gate is also
                // thrown to the sender directly; the outcome must agree.
                assertTrue(synchronous.getMessage(), synchronous.getMessage().contains(messagePart));
                return;
            }
            expectFailure(written, messagePart);
        } finally {
            chain.close();
        }
    }

    private static void expectFailure(final CompletableFuture<Void> written,
            final String messagePart) throws Exception {
        try {
            written.get(10, TimeUnit.SECONDS);
            fail("the write outcome should have failed");
        } catch (ExecutionException expected) {
            final String message = String.valueOf(expected.getCause().getMessage());
            assertTrue("cause: " + message, message.contains(messagePart));
        }
    }

    /**
     * STATELESS: either drops every message or throws on every message.
     */
    private static final class FilterStage implements Stage {

        private final boolean throwing;

        FilterStage(final boolean throwing) {
            this.throwing = throwing;
        }

        @Override
        public ConcurrencyClass concurrency() {
            return ConcurrencyClass.STATELESS;
        }

        @Override
        public CapabilitySet requires() {
            return CapabilitySet.EMPTY;
        }

        @Override
        public CapabilitySet provides() {
            return CapabilitySet.EMPTY;
        }

        @Override
        public void outbound(final Exchange x, final Outbound next) throws MALException {
            if (throwing) {
                throw new MALException("injected failure");
            }
            // drop: return without forwarding
        }

        @Override
        public void inbound(final Exchange x, final Inbound next) throws MALException {
            next.deliver(x);
        }
    }

    /**
     * A driver whose link fails every write.
     */
    private static final class FailingLinkDriver implements LinkDriver {

        @Override
        public String protocol() {
            return "failing";
        }

        @Override
        public CapabilitySet capabilities() {
            return CapabilitySet.of(Capability.FRAMED);
        }

        @Override
        public Link connect(final URI remote, final Map<String, ?> properties) {
            return new Link() {
                @Override
                public void send(final ByteBuffer frame) throws MALException {
                    throw new MALException("link down");
                }

                @Override
                public URI remote() {
                    return new URI("failing://peer");
                }

                @Override
                public void close() {
                }
            };
        }

        @Override
        public void listen(final InboundSink sink) {
        }

        @Override
        public void close() {
        }
    }
}
