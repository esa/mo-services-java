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
package esa.mo.testbed.transport.emulation;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * The conditions an emulated link imposes, per direction: a line rate, a
 * propagation delay with jitter, and random loss, duplication and reordering.
 * Immutable; build with {@link #builder()}. All conditions default to off.
 */
public final class LinkConditions {

    /**
     * No conditions: frames pass straight through.
     */
    public static final LinkConditions NONE = builder().build();

    private final long bandwidthBitsPerSecond;
    private final long delayNanos;
    private final long jitterNanos;
    private final double lossRate;
    private final double duplicateRate;
    private final double reorderRate;
    private final long reorderExtraNanos;
    private final long seed;

    private LinkConditions(final Builder b) {
        this.bandwidthBitsPerSecond = b.bandwidthBitsPerSecond;
        this.delayNanos = b.delayNanos;
        this.jitterNanos = b.jitterNanos;
        this.lossRate = b.lossRate;
        this.duplicateRate = b.duplicateRate;
        this.reorderRate = b.reorderRate;
        this.reorderExtraNanos = b.reorderExtraNanos;
        this.seed = b.seed;
    }

    /**
     * @return A builder with every condition off.
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * @return The line rate in bits per second; 0 for unlimited.
     */
    public long bandwidthBitsPerSecond() {
        return bandwidthBitsPerSecond;
    }

    /**
     * @return The fixed one-way delay added to every frame, in nanoseconds.
     */
    public long delayNanos() {
        return delayNanos;
    }

    /**
     * @return The largest random delay added on top of the fixed delay, in
     * nanoseconds. Jitter never reorders frames; see {@link #reorderRate()}.
     */
    public long jitterNanos() {
        return jitterNanos;
    }

    /**
     * @return The probability that a frame is lost.
     */
    public double lossRate() {
        return lossRate;
    }

    /**
     * @return The probability that a frame is delivered twice.
     */
    public double duplicateRate() {
        return duplicateRate;
    }

    /**
     * @return The probability that a frame is held back so that later frames
     * overtake it.
     */
    public double reorderRate() {
        return reorderRate;
    }

    /**
     * @return How long a reordered frame is held back, in nanoseconds.
     */
    public long reorderExtraNanos() {
        return reorderExtraNanos;
    }

    /**
     * @return The seed of the random decisions, so a run can be repeated.
     */
    public long seed() {
        return seed;
    }

    /**
     * @return True if frames may be held back (delay, jitter or reordering),
     * which needs a delivery thread.
     */
    public boolean delays() {
        return delayNanos > 0 || jitterNanos > 0 || reorderRate > 0;
    }

    /**
     * @return True if no condition is set.
     */
    public boolean isNone() {
        return bandwidthBitsPerSecond == 0 && !delays() && lossRate == 0 && duplicateRate == 0;
    }

    /**
     * @return The conditions as name/value pairs, for reports.
     */
    public Map<String, Object> toMap() {
        final Map<String, Object> map = new LinkedHashMap<String, Object>();
        map.put("bandwidthBitsPerSecond", bandwidthBitsPerSecond);
        map.put("delayMillis", delayNanos / 1e6);
        map.put("jitterMillis", jitterNanos / 1e6);
        map.put("lossRate", lossRate);
        map.put("duplicateRate", duplicateRate);
        map.put("reorderRate", reorderRate);
        map.put("reorderExtraMillis", reorderExtraNanos / 1e6);
        map.put("seed", seed);
        return map;
    }

    @Override
    public String toString() {
        if (isNone()) {
            return "none";
        }
        final StringBuilder text = new StringBuilder();
        if (bandwidthBitsPerSecond > 0) {
            text.append(formatRate(bandwidthBitsPerSecond)).append(' ');
        }
        if (delayNanos > 0 || jitterNanos > 0) {
            text.append("delay ").append(delayNanos / 1e6).append(" ms");
            if (jitterNanos > 0) {
                text.append(" +0..").append(jitterNanos / 1e6).append(" ms");
            }
            text.append(' ');
        }
        if (lossRate > 0) {
            text.append("loss ").append(lossRate * 100).append("% ");
        }
        if (duplicateRate > 0) {
            text.append("duplicates ").append(duplicateRate * 100).append("% ");
        }
        if (reorderRate > 0) {
            text.append("reorder ").append(reorderRate * 100).append("% ");
        }
        return text.toString().trim();
    }

    private static String formatRate(final long bitsPerSecond) {
        if (bitsPerSecond >= 1_000_000 && bitsPerSecond % 1_000_000 == 0) {
            return (bitsPerSecond / 1_000_000) + " Mbit/s";
        }
        if (bitsPerSecond >= 1_000 && bitsPerSecond % 1_000 == 0) {
            return (bitsPerSecond / 1_000) + " kbit/s";
        }
        return bitsPerSecond + " bit/s";
    }

    /**
     * Builds {@link LinkConditions}.
     */
    public static final class Builder {

        private long bandwidthBitsPerSecond;
        private long delayNanos;
        private long jitterNanos;
        private double lossRate;
        private double duplicateRate;
        private double reorderRate;
        private long reorderExtraNanos = -1;
        private long seed = 42;

        private Builder() {
        }

        /**
         * @param bitsPerSecond The line rate; 0 for unlimited.
         * @return This builder.
         */
        public Builder bandwidth(final long bitsPerSecond) {
            if (bitsPerSecond < 0) {
                throw new IllegalArgumentException("Bandwidth must not be negative");
            }
            this.bandwidthBitsPerSecond = bitsPerSecond;
            return this;
        }

        /**
         * @param amount The fixed one-way delay.
         * @param unit Its unit.
         * @return This builder.
         */
        public Builder delay(final long amount, final TimeUnit unit) {
            this.delayNanos = nonNegative(unit.toNanos(amount), "Delay");
            return this;
        }

        /**
         * @param amount The largest random extra delay.
         * @param unit Its unit.
         * @return This builder.
         */
        public Builder jitter(final long amount, final TimeUnit unit) {
            this.jitterNanos = nonNegative(unit.toNanos(amount), "Jitter");
            return this;
        }

        /**
         * @param rate The probability, 0 to 1, that a frame is lost.
         * @return This builder.
         */
        public Builder loss(final double rate) {
            this.lossRate = probability(rate, "Loss rate");
            return this;
        }

        /**
         * @param rate The probability, 0 to 1, that a frame is delivered twice.
         * @return This builder.
         */
        public Builder duplicates(final double rate) {
            this.duplicateRate = probability(rate, "Duplicate rate");
            return this;
        }

        /**
         * @param rate The probability, 0 to 1, that a frame is held back.
         * @param holdBack How long it is held back.
         * @param unit The unit of the hold-back time.
         * @return This builder.
         */
        public Builder reorder(final double rate, final long holdBack, final TimeUnit unit) {
            this.reorderRate = probability(rate, "Reorder rate");
            this.reorderExtraNanos = nonNegative(unit.toNanos(holdBack), "Reorder hold-back");
            return this;
        }

        /**
         * @param value The seed of the random decisions.
         * @return This builder.
         */
        public Builder seed(final long value) {
            this.seed = value;
            return this;
        }

        /**
         * @return The conditions.
         */
        public LinkConditions build() {
            if (reorderExtraNanos < 0) {
                reorderExtraNanos = Math.max(TimeUnit.MILLISECONDS.toNanos(5), 2 * delayNanos);
            }
            return new LinkConditions(this);
        }

        private static long nonNegative(final long value, final String what) {
            if (value < 0) {
                throw new IllegalArgumentException(what + " must not be negative");
            }
            return value;
        }

        private static double probability(final double value, final String what) {
            if (value < 0 || value > 1 || Double.isNaN(value)) {
                throw new IllegalArgumentException(what + " must be between 0 and 1");
            }
            return value;
        }
    }
}
