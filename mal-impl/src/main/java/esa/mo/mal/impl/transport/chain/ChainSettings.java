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
 * <tr><td>{@value #ORDERING}</td><td>{@code true} to stamp each outgoing
 * message with its flow's order sequence (an {@code orderSeq} supplement, see
 * {@link OrderingStage}), so that a receiver can restore each flow's order;
 * the messages then differ on the wire from the released code's</td>
 * <td>false</td></tr>
 * <tr><td>{@value #REORDER_TIMEOUT}</td><td>with ordering on, milliseconds a
 * received flow waits for its next expected message before resuming from the
 * lowest message held (recovers from a restart of either end, or a lost
 * message); zero or negative waits indefinitely</td><td>1000</td></tr>
 * <tr><td>{@value #REORDER_FLOWS}</td><td>with ordering on, the most flows
 * the ordering stage tracks in each direction; a new flow beyond it replaces
 * the least recently active one (see {@link OrderingStage})</td>
 * <td>4096</td></tr>
 * <tr><td>{@value #REORDER_HELD}</td><td>with ordering on, the most received
 * messages held for reordering, in all flows; a message beyond it makes its
 * flow resume from the lowest message held</td><td>1024</td></tr>
 * </table>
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
    public static final String EGRESS_CAPACITY = "egresscapacity";
    public static final String EGRESS_BYTES = "egressbytes";
    public static final String ADMISSION_TIMEOUT = "admissiontimeout";
    public static final String ORDERING = "ordering";
    public static final String REORDER_TIMEOUT = "reordertimeout";
    public static final String REORDER_FLOWS = "reorderflows";
    public static final String REORDER_HELD = "reorderheld";

    /**
     * The default reorder timeout in milliseconds.
     */
    public static final long DEFAULT_REORDER_TIMEOUT_MILLIS = 1000;

    /**
     * The default admission timeout in milliseconds.
     */
    public static final long DEFAULT_ADMISSION_TIMEOUT_MILLIS = 10000;

    private final int framesPerClass;
    private final long bytesPerClass;
    private final long admissionTimeoutMillis;
    private final boolean ordering;
    private final long reorderTimeoutMillis;
    private final int reorderFlows;
    private final int reorderHeld;

    private ChainSettings(final int framesPerClass, final long bytesPerClass,
            final long admissionTimeoutMillis, final boolean ordering,
            final long reorderTimeoutMillis, final int reorderFlows, final int reorderHeld) {
        this.framesPerClass = framesPerClass;
        this.bytesPerClass = bytesPerClass;
        this.admissionTimeoutMillis = admissionTimeoutMillis;
        this.ordering = ordering;
        this.reorderTimeoutMillis = reorderTimeoutMillis;
        this.reorderFlows = reorderFlows;
        this.reorderHeld = reorderHeld;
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
        final int frames = positiveInt(properties, prefix + EGRESS_CAPACITY,
                PriorityEgress.DEFAULT_FRAMES_PER_CLASS);
        final long bytes = positive(properties, prefix + EGRESS_BYTES,
                PriorityEgress.DEFAULT_BYTES_PER_CLASS);
        final long timeout = timeout(properties, prefix + ADMISSION_TIMEOUT,
                DEFAULT_ADMISSION_TIMEOUT_MILLIS);
        final boolean ordering = bool(properties, prefix + ORDERING, false);
        final long reorder = timeout(properties, prefix + REORDER_TIMEOUT,
                DEFAULT_REORDER_TIMEOUT_MILLIS);
        final int flows = positiveInt(properties, prefix + REORDER_FLOWS,
                OrderingStage.DEFAULT_MAX_FLOWS);
        final int heldMessages = positiveInt(properties, prefix + REORDER_HELD,
                OrderingStage.DEFAULT_MAX_HELD);
        return new ChainSettings(frames, bytes, timeout, ordering, reorder, flows, heldMessages);
    }

    public int framesPerClass() {
        return framesPerClass;
    }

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
     * Applies the egress limits to a chain being built, and adds the ordering
     * stage if ordering is on. A transport adds its encoding stage after this,
     * so that ordering works on the message before it is encoded.
     *
     * @param builder The builder.
     * @return The builder.
     */
    public ChainBuilder applyTo(final ChainBuilder builder) {
        final ChainBuilder limited = builder.egressCapacity(framesPerClass).egressBytes(bytesPerClass);
        return ordering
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
                        + " held messages" : "off");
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
