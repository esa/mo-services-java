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

import esa.mo.mal.transport.gen.sending.OutgoingMessageHolder;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.ccsds.moims.mo.mal.MALException;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import org.junit.Test;

/**
 * The send timeouts are settings, each of which can be disabled: the result
 * timeout (how long a send waits for its write) and, in chain mode, the
 * admission timeout (how long a send waits for capacity).
 */
public class TCPIPTimeoutSettingsTest {

    private static OutgoingMessageHolder<byte[]> holder(final long timeout, final TimeUnit unit) {
        return new OutgoingMessageHolder<byte[]>(timeout, unit, "maltcp://h:1", "maltcp://h:1/x",
                null, true, null, new byte[0]);
    }

    @Test(timeout = 10000)
    public void resultTimeoutLimitsTheWait() throws Exception {
        final OutgoingMessageHolder<byte[]> h = holder(100, TimeUnit.MILLISECONDS);
        final long start = System.nanoTime();
        assertNull("no result within the limit", h.getResult());
        final long waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue("waited " + waited + " ms", waited >= 90 && waited < 5000);
    }

    @Test(timeout = 10000)
    public void disabledResultTimeoutWaitsForTheResult() throws Exception {
        for (final long disabled : new long[]{0, -1}) {
            final OutgoingMessageHolder<byte[]> h = holder(disabled, TimeUnit.MILLISECONDS);
            final AtomicReference<Boolean> result = new AtomicReference<Boolean>();
            final Thread waiter = new Thread(() -> {
                try {
                    result.set(h.getResult());
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            });
            waiter.start();
            waiter.join(300);
            assertTrue("still waiting with the limit disabled (" + disabled + ")", waiter.isAlive());
            h.setResult(Boolean.TRUE);
            waiter.join(5000);
            assertEquals(Boolean.TRUE, result.get());
        }
    }

    /**
     * The existing constructor keeps its meaning exactly, including for zero
     * (callers such as the SPP transport rely on it unchanged).
     */
    @Test(timeout = 10000)
    public void existingConstructorIsUnchanged() throws Exception {
        final OutgoingMessageHolder<byte[]> h = new OutgoingMessageHolder<byte[]>(0,
                "maltcp://h:1", "maltcp://h:1/x", null, true, null, new byte[0]);
        final long start = System.nanoTime();
        assertNull(h.getResult());
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 1000);
    }

    @Test
    public void timeoutPropertiesAreParsed() throws Exception {
        assertEquals(10000, transport(null).admissionTimeoutMillis());
        assertEquals(2500, transport("2500").admissionTimeoutMillis());
        assertEquals("zero disables", -1, transport("0").admissionTimeoutMillis());
        assertEquals("negative disables", -1, transport("-5").admissionTimeoutMillis());
        try {
            transport("soon");
            fail("a non-numeric timeout must be rejected");
        } catch (MALException expected) {
            assertTrue(expected.getMessage().contains("admissiontimeout"));
        }
    }

    private static TCPIPTransport transport(final String admissionTimeout) throws MALException {
        final Map<String, String> props = new HashMap<String, String>();
        props.put(TCPIPTransport.PROPERTY_CHAIN, "true");
        if (admissionTimeout != null) {
            props.put(TCPIPTransport.PROPERTY_ADMISSION_TIMEOUT, admissionTimeout);
        }
        return new TCPIPTransport("maltcp", '/', true, props);
    }
}
