/* ----------------------------------------------------------------------------
 * Copyright (C) 2021      European Space Agency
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

import java.util.concurrent.Future;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.ccsds.moims.mo.mal.DeliveryTimedoutException;
import org.ccsds.moims.mo.mal.MOErrorException;

/**
 * The time limit of the interactions: how long a consumer waits for the next
 * message of its provider. An interaction can take longer, as long as the
 * provider goes on sending. The limit is set with the system property
 * {@value #PROP_INTERACTION_TIMEOUT}, which is read when the first interaction
 * starts. There is no limit by default.
 */
public class InteractionTimeout {

    /**
     * The property key to set the MAL Interaction Timeout, in milliseconds.
     */
    public final static String PROP_INTERACTION_TIMEOUT
            = "org.ccsds.moims.mo.mal.interaction.timeout";

    // Defines if this object has been initialized
    private boolean initialized = false;

    // The timeout in milliseconds, zero if it is not enabled
    private long timeout = 0;

    // Null until the first time limit
    private ScheduledThreadPoolExecutor timer;

    /**
     * Constructor.
     */
    public InteractionTimeout() {
        // For testing purposes, one can use:
        // System.setProperty(PROP_INTERACTION_TIMEOUT, "1000"); // in ms
        Logger.getLogger(InteractionTimeout.class.getName()).log(
                Level.FINE, "New InteractionTimeout()");
    }

    /**
     * Constructor of a time limit that does not depend on the property.
     *
     * @param timeout The timeout in milliseconds.
     */
    InteractionTimeout(final long timeout) {
        this.timeout = timeout;
        this.initialized = true;
    }

    private void initialize() {
        final String prop = System.getProperty(PROP_INTERACTION_TIMEOUT, null);

        if (prop != null) {
            try {
                timeout = Math.max(0, Long.parseLong(prop));
            } catch (NumberFormatException ex) {
                Logger.getLogger(InteractionTimeout.class.getName()).log(
                        Level.SEVERE,
                        "The MAL timeout property value must be a number. "
                        + "Please provide it with the key: "
                        + PROP_INTERACTION_TIMEOUT, ex);
            }
        }

        initialized = true;
    }

    /**
     * Starts the time limit of a message.
     *
     * @param onTimeout What to do when the time is over. It must not wait, as
     * all the time limits share a thread.
     * @return The time limit, to be cancelled when the message arrives, or null
     * if there is none.
     */
    synchronized Future<?> start(final Runnable onTimeout) {
        if (!initialized) {
            initialize();
        }

        if (timeout == 0) {
            return null;
        }

        if (timer == null) {
            timer = new ScheduledThreadPoolExecutor(1, task -> {
                final Thread thread = new Thread(task, "MAL_Interaction_Timeout_Thread");
                thread.setDaemon(true);
                return thread;
            });
            timer.setRemoveOnCancelPolicy(true);
        }

        return timer.schedule(onTimeout, timeout, TimeUnit.MILLISECONDS);
    }

    /**
     * Creates the error of an interaction whose provider did not answer in
     * time.
     *
     * @return The error.
     */
    synchronized MOErrorException createError() {
        return new DeliveryTimedoutException("The interaction timeout in the MAL "
                + "was triggered! The timeout is currently "
                + "set to: " + timeout + " ms");
    }
}
