/* ----------------------------------------------------------------------------
 * Copyright (C) 2026      European Space Agency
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

import java.util.Map;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.transport.chain.Stage;

/**
 * A transport's chain settings, read from its properties under the
 * transport's own prefix (for example
 * {@code org.ccsds.moims.mo.mal.transport.tcpip.}). Every setting is optional:
 * a property that is not set takes its default, so a transport works without
 * any of them.
 *
 * <table>
 * <caption>Settings</caption>
 * <tr><th>Property (after the prefix)</th><th>Meaning</th><th>Default</th></tr>
 * <tr><td>{@value #EGRESS_CAPACITY}</td><td>outgoing frames per priority class
 * and connection before senders of that class wait</td><td>32</td></tr>
 * <tr><td>{@value #EGRESS_BYTES}</td><td>bytes per priority class and
 * connection queued before senders of that class wait (a high-water
 * mark)</td><td>4194304 (4 MiB)</td></tr>
 * <tr><td>{@value #ADMISSION_TIMEOUT}</td><td>milliseconds a send waits for
 * room in its class before failing; zero or negative waits
 * indefinitely</td><td>10000</td></tr>
 * <tr><td>{@value #MAX_MESSAGE_BYTES}</td><td>bytes of the longest message
 * that the transport receives, counted after decompression; a longer one is
 * refused, and over TCP/IP and ZMTP its connection is closed. The property
 * {@value #GLOBAL_PREFIX}{@value #MAX_MESSAGE_BYTES} sets the default of every
 * transport</td><td>no maximum</td></tr>
 * <tr><td>{@value #ORDERING}</td><td>{@code true} to stamp each outgoing
 * message with its flow's order sequence (an {@code orderSeq} supplement, see
 * {@link OrderingStage}), so that a receiver can restore each flow's order;
 * the messages then differ on the wire from the released code's</td>
 * <td>false</td></tr>
 * <tr><td>{@value #REORDER_TIMEOUT}</td><td>with ordering on, milliseconds a
 * received flow waits for its next expected message before resuming from the
 * lowest message held (recovers from a restart of either end, or a lost
 * message); zero or negative waits indefinitely</td><td>1000; with
 * reliability on, the time the sender takes to give up on a message (see
 * {@link #retransmissionSpanMillis()})</td></tr>
 * <tr><td>{@value #REORDER_FLOWS}</td><td>with ordering on, the most flows
 * the ordering stage tracks in each direction; a new flow beyond it replaces
 * the least recently active one (see {@link OrderingStage})</td>
 * <td>4096</td></tr>
 * <tr><td>{@value #REORDER_HELD}</td><td>with ordering on, the most received
 * messages held for reordering, in all flows; a message beyond it makes its
 * flow resume from the lowest message held</td><td>1024</td></tr>
 * <tr><td>{@value #RELIABILITY}</td><td>{@code true} to acknowledge each
 * received message and retransmit each sent message until it is acknowledged
 * (see {@code esa.mo.mal.impl.transport.Reliability}); both ends need it. The
 * messages then differ on the wire from the released code's</td>
 * <td>false</td></tr>
 * <tr><td>{@value #RTO}</td><td>with reliability on, milliseconds a sent
 * message waits for its acknowledgement before it is sent again</td>
 * <td>2000</td></tr>
 * <tr><td>{@value #MAX_ATTEMPTS}</td><td>with reliability on, the most times
 * a message is sent, the first time included, before the sender gives up on
 * it</td><td>5</td></tr>
 * <tr><td>{@value #BACKOFF}</td><td>with reliability on, the factor by which
 * the wait for an acknowledgement grows after each attempt; at least 1</td>
 * <td>2</td></tr>
 * <tr><td>{@value #WINDOW}</td><td>with reliability on, how many sequences
 * past the oldest unacknowledged message of a flow a message may be sent;
 * a further send waits. At most 64, the reach of an acknowledgement</td>
 * <td>32</td></tr>
 * <tr><td>{@value #ACK_DELAY}</td><td>with reliability on, milliseconds a
 * receiver waits before acknowledging, so that one acknowledgement covers the
 * messages received meanwhile; zero acknowledges at once</td><td>0</td></tr>
 * <tr><td>{@value #SNIFF}</td><td>{@code true} to log each message and frame
 * that the transport sends and receives (see {@link SniffTap}); the property
 * {@value #GLOBAL_PREFIX}{@value #SNIFF} sets the default of every
 * transport</td><td>false</td></tr>
 * <tr><td>{@value #SNIFF_BYTES}</td><td>with sniffing on, the octets of each
 * frame logged; zero logs only its length. The property
 * {@value #GLOBAL_PREFIX}{@value #SNIFF_BYTES} sets the default of every
 * transport</td><td>256</td></tr>
 * </table>
 *
 * <p>
 * With reliability on, the transport restores the order of each flow itself
 * when ordering is on, so the chains carry no ordering stage; the reorder
 * timeout must then be positive, since a flow whose sender gave up on a
 * message would otherwise wait for it indefinitely.
 *
 * <p>
 * The former setting {@value #CHAIN}, which selected between transport chains
 * and the socket plumbing they replaced, is ignored: every transport runs on
 * transport chains. Setting it to anything but {@code true} logs a warning.
 */
public final class ChainSettings {

    private static final Logger LOGGER = Logger.getLogger(ChainSettings.class.getName());

    /**
     * The former chain-mode switch; ignored.
     */
    public static final String CHAIN = "chain";
    /**
     * The setting of the outgoing frames per priority class.
     */
    public static final String EGRESS_CAPACITY = "egresscapacity";
    /**
     * The setting of the outgoing bytes per priority class.
     */
    public static final String EGRESS_BYTES = "egressbytes";
    /**
     * The setting of the longest wait for room in a priority class.
     */
    public static final String ADMISSION_TIMEOUT = "admissiontimeout";
    /**
     * The setting of the bytes of the longest message received.
     */
    public static final String MAX_MESSAGE_BYTES = "maxmessagebytes";
    /**
     * The setting that stamps outgoing messages with their order sequence.
     */
    public static final String ORDERING = "ordering";
    /**
     * The setting of the longest wait for the next message of a flow.
     */
    public static final String REORDER_TIMEOUT = "reordertimeout";
    /**
     * The setting of the most flows tracked for ordering.
     */
    public static final String REORDER_FLOWS = "reorderflows";
    /**
     * The setting of the most received messages held for ordering.
     */
    public static final String REORDER_HELD = "reorderheld";
    /**
     * The setting that acknowledges and retransmits messages.
     */
    public static final String RELIABILITY = "reliability";
    /**
     * The setting of the retransmission timeout.
     */
    public static final String RTO = "rto";
    /**
     * The setting of the most transmissions of a message.
     */
    public static final String MAX_ATTEMPTS = "maxattempts";
    /**
     * The setting of the growth factor of the retransmission timeout.
     */
    public static final String BACKOFF = "backoff";
    /**
     * The setting of the send window of a flow.
     */
    public static final String WINDOW = "window";
    /**
     * The setting of the delay before acknowledging.
     */
    public static final String ACK_DELAY = "ackdelay";
    /**
     * The setting that logs each message and frame.
     */
    public static final String SNIFF = "sniff";
    /**
     * The setting of the octets of each frame logged.
     */
    public static final String SNIFF_BYTES = "sniffbytes";
    /**
     * The prefix of the settings that apply to every transport, unless the
     * transport's own setting is present: {@value #MAX_MESSAGE_BYTES},
     * {@value #SNIFF} and {@value #SNIFF_BYTES}.
     */
    public static final String GLOBAL_PREFIX = "org.ccsds.moims.mo.mal.transport.";
    /**
     * The default octets of each frame logged.
     */
    public static final int DEFAULT_SNIFF_BYTES = 256;

    /**
     * The default reorder timeout in milliseconds.
     */
    public static final long DEFAULT_REORDER_TIMEOUT_MILLIS = 1000;

    /**
     * The default admission timeout in milliseconds.
     */
    public static final long DEFAULT_ADMISSION_TIMEOUT_MILLIS = 10000;

    /**
     * The default bytes of the longest message received: no maximum.
     */
    public static final int DEFAULT_MAX_MESSAGE_BYTES = Integer.MAX_VALUE;

    /**
     * The default retransmission timeout in milliseconds.
     */
    public static final long DEFAULT_RTO_MILLIS = 2000;

    /**
     * The default number of times a message is sent before the sender gives
     * up on it.
     */
    public static final int DEFAULT_MAX_ATTEMPTS = 5;

    /**
     * The default factor by which the retransmission timeout grows.
     */
    public static final double DEFAULT_BACKOFF = 2;

    /**
     * The default number of unacknowledged messages per flow.
     */
    public static final int DEFAULT_WINDOW = 32;

    /**
     * The largest window: the sequences an acknowledgement's mask covers.
     */
    public static final int MAX_WINDOW = 64;

    private final int framesPerClass;
    private final long bytesPerClass;
    private final long admissionTimeoutMillis;
    private final int maxMessageBytes;
    private final boolean ordering;
    private final long reorderTimeoutMillis;
    private final int reorderFlows;
    private final int reorderHeld;
    private final boolean reliability;
    private final long rtoMillis;
    private final int maxAttempts;
    private final double backoff;
    private final int window;
    private final long ackDelayMillis;
    private final boolean sniff;
    private final int sniffBytes;

    private ChainSettings(final Builder b) {
        this.framesPerClass = b.framesPerClass;
        this.bytesPerClass = b.bytesPerClass;
        this.admissionTimeoutMillis = b.admissionTimeoutMillis;
        this.maxMessageBytes = b.maxMessageBytes;
        this.ordering = b.ordering;
        this.reorderTimeoutMillis = b.reorderTimeoutMillis;
        this.reorderFlows = b.reorderFlows;
        this.reorderHeld = b.reorderHeld;
        this.reliability = b.reliability;
        this.rtoMillis = b.rtoMillis;
        this.maxAttempts = b.maxAttempts;
        this.backoff = b.backoff;
        this.window = b.window;
        this.ackDelayMillis = b.ackDelayMillis;
        this.sniff = b.sniff;
        this.sniffBytes = b.sniffBytes;
    }

    /**
     * @param properties The transport's properties; may be null.
     * @param prefix The transport's property prefix, ending in a dot.
     * @return The settings, with defaults for every property not set.
     * @throws MALException If a set property has an invalid value; the message
     * names the property.
     */
    public static ChainSettings parse(final Map<?, ?> properties, final String prefix)
            throws MALException {
        final Object chain = value(properties, prefix + CHAIN);
        if (chain != null && !"true".equalsIgnoreCase(chain.toString().trim())) {
            LOGGER.warning("Property " + prefix + CHAIN + " is ignored: the transport always"
                    + " runs on transport chains");
        }
        final Builder b = new Builder();
        b.framesPerClass = positiveInt(properties, prefix + EGRESS_CAPACITY,
                PriorityEgress.DEFAULT_FRAMES_PER_CLASS);
        b.bytesPerClass = positive(properties, prefix + EGRESS_BYTES,
                PriorityEgress.DEFAULT_BYTES_PER_CLASS);
        b.admissionTimeoutMillis = timeout(properties, prefix + ADMISSION_TIMEOUT,
                DEFAULT_ADMISSION_TIMEOUT_MILLIS);
        b.maxMessageBytes = (int) Math.min(Integer.MAX_VALUE, positive(properties,
                prefix + MAX_MESSAGE_BYTES, positive(properties,
                        GLOBAL_PREFIX + MAX_MESSAGE_BYTES, DEFAULT_MAX_MESSAGE_BYTES)));
        b.ordering = bool(properties, prefix + ORDERING, false);
        b.reorderFlows = positiveInt(properties, prefix + REORDER_FLOWS,
                OrderingStage.DEFAULT_MAX_FLOWS);
        b.reorderHeld = positiveInt(properties, prefix + REORDER_HELD,
                OrderingStage.DEFAULT_MAX_HELD);
        b.reliability = bool(properties, prefix + RELIABILITY, false);
        b.rtoMillis = positive(properties, prefix + RTO, DEFAULT_RTO_MILLIS);
        b.maxAttempts = positiveInt(properties, prefix + MAX_ATTEMPTS, DEFAULT_MAX_ATTEMPTS);
        b.backoff = factor(properties, prefix + BACKOFF, DEFAULT_BACKOFF);
        b.window = positiveInt(properties, prefix + WINDOW, DEFAULT_WINDOW);
        if (b.window > MAX_WINDOW) {
            throw new MALException("Property " + prefix + WINDOW + " must be at most "
                    + MAX_WINDOW + ": " + b.window);
        }
        b.ackDelayMillis = nonNegative(properties, prefix + ACK_DELAY, 0);
        b.sniff = bool(properties, prefix + SNIFF,
                bool(properties, GLOBAL_PREFIX + SNIFF, false));
        b.sniffBytes = (int) Math.min(Integer.MAX_VALUE, nonNegative(properties,
                prefix + SNIFF_BYTES, nonNegative(properties, GLOBAL_PREFIX + SNIFF_BYTES,
                        DEFAULT_SNIFF_BYTES)));
        if (!b.reliability) {
            b.reorderTimeoutMillis = timeout(properties, prefix + REORDER_TIMEOUT,
                    DEFAULT_REORDER_TIMEOUT_MILLIS);
        } else {
            final long span = span(b.rtoMillis, b.maxAttempts, b.backoff);
            b.reorderTimeoutMillis = timeout(properties, prefix + REORDER_TIMEOUT, span);
            if (b.reorderTimeoutMillis <= 0) {
                throw new MALException("Property " + prefix + REORDER_TIMEOUT
                        + " must be positive when " + prefix + RELIABILITY + " is true");
            }
        }
        return new ChainSettings(b);
    }

    /**
     * The values being parsed.
     */
    private static final class Builder {

        private int framesPerClass;
        private long bytesPerClass;
        private long admissionTimeoutMillis;
        private int maxMessageBytes;
        private boolean ordering;
        private long reorderTimeoutMillis;
        private int reorderFlows;
        private int reorderHeld;
        private boolean reliability;
        private long rtoMillis;
        private int maxAttempts;
        private double backoff;
        private int window;
        private long ackDelayMillis;
        private boolean sniff;
        private int sniffBytes;
    }

    /**
     * @return The most outgoing frames per priority class and connection.
     */
    public int framesPerClass() {
        return framesPerClass;
    }

    /**
     * @return The most outgoing bytes per priority class and connection (a
     * high-water mark).
     */
    public long bytesPerClass() {
        return bytesPerClass;
    }

    /**
     * @return The admission timeout in milliseconds; -1 when disabled (wait
     * until there is room).
     */
    public long admissionTimeoutMillis() {
        return admissionTimeoutMillis;
    }

    /**
     * @return The bytes of the longest message that the transport receives,
     * counted after decompression; {@link #DEFAULT_MAX_MESSAGE_BYTES} without a
     * maximum.
     */
    public int maxMessageBytes() {
        return maxMessageBytes;
    }

    /**
     * @return True if outgoing messages are stamped with their flow's order
     * sequence.
     */
    public boolean ordering() {
        return ordering;
    }

    /**
     * @return The reorder timeout in milliseconds; -1 when disabled (wait for
     * every message).
     */
    public long reorderTimeoutMillis() {
        return reorderTimeoutMillis;
    }

    /**
     * @return The most flows the ordering stage tracks in each direction.
     */
    public int reorderFlows() {
        return reorderFlows;
    }

    /**
     * @return The most received messages the ordering stage holds.
     */
    public int reorderHeld() {
        return reorderHeld;
    }

    /**
     * @return True if sent messages are acknowledged and retransmitted.
     */
    public boolean reliability() {
        return reliability;
    }

    /**
     * @return The retransmission timeout in milliseconds.
     */
    public long rtoMillis() {
        return rtoMillis;
    }

    /**
     * @return The most times a message is sent, the first time included.
     */
    public int maxAttempts() {
        return maxAttempts;
    }

    /**
     * @return The factor by which the retransmission timeout grows after each
     * attempt; at least 1.
     */
    public double backoff() {
        return backoff;
    }

    /**
     * @return How many sequences past the oldest unacknowledged message of a
     * flow a message may be sent.
     */
    public int window() {
        return window;
    }

    /**
     * @return How long a receiver waits before acknowledging, in milliseconds;
     * zero acknowledges at once.
     */
    public long ackDelayMillis() {
        return ackDelayMillis;
    }

    /**
     * @return True if each message and frame is logged.
     */
    public boolean sniff() {
        return sniff;
    }

    /**
     * @return With sniffing on, the octets of each frame logged.
     */
    public int sniffBytes() {
        return sniffBytes;
    }

    /**
     * Returns the stage that takes a transport's encoding stage's place in its
     * chains: the encoding stage, observed by a {@link SniffTap} if sniffing is
     * on.
     *
     * @param encoding The transport's encoding stage.
     * @return The stage to add to the chain.
     */
    public Stage encoding(final Stage encoding) {
        return sniff ? new TapStage(encoding, new SniffTap(sniffBytes)) : encoding;
    }

    /**
     * @return The time from the first transmission of a message to the moment
     * the sender gives up on it, in milliseconds: the sum of the
     * retransmission timeouts of all attempts, each the previous one times the
     * backoff.
     */
    public long retransmissionSpanMillis() {
        return span(rtoMillis, maxAttempts, backoff);
    }

    /**
     * Applies the egress limits to a chain being built, and adds the ordering
     * stage if ordering is on and reliability is off (with reliability on, the
     * transport orders each flow itself). A transport adds its encoding stage
     * after this, so that ordering works on the message before it is encoded.
     *
     * @param builder The builder.
     * @return The builder.
     */
    public ChainBuilder applyTo(final ChainBuilder builder) {
        final ChainBuilder limited = builder.egressCapacity(framesPerClass).egressBytes(bytesPerClass);
        return (ordering && !reliability)
                ? limited.stage(new OrderingStage(reorderTimeoutMillis, reorderFlows, reorderHeld))
                : limited;
    }

    /**
     * @return The settings in words, for a log line.
     */
    public String describe() {
        return "egress " + framesPerClass + " frames and " + bytesPerClass
                + " bytes per priority class, admission timeout "
                + ((admissionTimeoutMillis > 0) ? admissionTimeoutMillis + " ms" : "disabled")
                + ", ordering " + (ordering ? "on, reorder timeout "
                        + ((reorderTimeoutMillis > 0) ? reorderTimeoutMillis + " ms" : "disabled")
                        + ", at most " + reorderFlows + " flows and " + reorderHeld
                        + " held messages" : "off")
                + ", reliability " + (reliability ? "on, retransmission timeout " + rtoMillis
                        + " ms, " + maxAttempts + " attempts, backoff " + backoff + ", window "
                        + window + ", acknowledgement delay " + ackDelayMillis + " ms" : "off")
                + ((maxMessageBytes < DEFAULT_MAX_MESSAGE_BYTES) ? ", received messages of at most "
                        + maxMessageBytes + " bytes" : "")
                + (sniff ? ", sniffing on" : "");
    }

    private static long span(final long rtoMillis, final int maxAttempts, final double backoff) {
        double total = 0;
        double wait = rtoMillis;
        for (int i = 0; i < maxAttempts; i++) {
            total += wait;
            wait *= backoff;
        }
        return (total >= Long.MAX_VALUE) ? Long.MAX_VALUE : (long) total;
    }

    private static Object value(final Map<?, ?> properties, final String name) {
        return (properties != null) ? properties.get(name) : null;
    }

    private static long positive(final Map<?, ?> properties, final String name, final long dflt)
            throws MALException {
        final Object value = value(properties, name);
        if (value == null || value.toString().trim().isEmpty()) {
            return dflt;
        }
        try {
            final long parsed = Long.parseLong(value.toString().trim());
            if (parsed <= 0) {
                throw new MALException("Property " + name + " must be positive: " + value);
            }
            return parsed;
        } catch (NumberFormatException ex) {
            throw new MALException("Property " + name + " is not a number: " + value, ex);
        }
    }

    private static int positiveInt(final Map<?, ?> properties, final String name, final long dflt)
            throws MALException {
        final long value = positive(properties, name, dflt);
        if (value > Integer.MAX_VALUE) {
            throw new MALException("Property " + name + " is too large: " + value);
        }
        return (int) value;
    }

    private static long nonNegative(final Map<?, ?> properties, final String name,
            final long dflt) throws MALException {
        final Object value = value(properties, name);
        if (value == null || value.toString().trim().isEmpty()) {
            return dflt;
        }
        try {
            final long parsed = Long.parseLong(value.toString().trim());
            if (parsed < 0) {
                throw new MALException("Property " + name + " must not be negative: " + value);
            }
            return parsed;
        } catch (NumberFormatException ex) {
            throw new MALException("Property " + name + " is not a number: " + value, ex);
        }
    }

    private static double factor(final Map<?, ?> properties, final String name,
            final double dflt) throws MALException {
        final Object value = value(properties, name);
        if (value == null || value.toString().trim().isEmpty()) {
            return dflt;
        }
        try {
            final double parsed = Double.parseDouble(value.toString().trim());
            if (!(parsed >= 1) || Double.isInfinite(parsed)) {
                throw new MALException("Property " + name + " must be a number of at least 1: "
                        + value);
            }
            return parsed;
        } catch (NumberFormatException ex) {
            throw new MALException("Property " + name + " is not a number: " + value, ex);
        }
    }

    private static boolean bool(final Map<?, ?> properties, final String name, final boolean dflt)
            throws MALException {
        final Object value = value(properties, name);
        if (value == null || value.toString().trim().isEmpty()) {
            return dflt;
        }
        final String text = value.toString().trim();
        if ("true".equalsIgnoreCase(text)) {
            return true;
        }
        if ("false".equalsIgnoreCase(text)) {
            return false;
        }
        throw new MALException("Property " + name + " must be true or false: " + value);
    }

    private static long timeout(final Map<?, ?> properties, final String name, final long dflt)
            throws MALException {
        final Object value = value(properties, name);
        if (value == null || value.toString().trim().isEmpty()) {
            return dflt;
        }
        try {
            final long parsed = Long.parseLong(value.toString().trim());
            return (parsed > 0) ? parsed : -1;
        } catch (NumberFormatException ex) {
            throw new MALException("Property " + name + " is not a number: " + value, ex);
        }
    }
}
