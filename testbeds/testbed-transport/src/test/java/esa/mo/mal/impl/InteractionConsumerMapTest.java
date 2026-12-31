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
package esa.mo.mal.impl;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.ccsds.moims.mo.mal.AuthorisationFailException;
import org.ccsds.moims.mo.mal.DeliveryFailedException;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALHelper;
import org.ccsds.moims.mo.mal.MALInteractionException;
import org.ccsds.moims.mo.mal.MALInvokeOperation;
import org.ccsds.moims.mo.mal.MALOperation;
import org.ccsds.moims.mo.mal.MALProgressOperation;
import org.ccsds.moims.mo.mal.MALPubSubOperation;
import org.ccsds.moims.mo.mal.MALRequestOperation;
import org.ccsds.moims.mo.mal.MALSubmitOperation;
import org.ccsds.moims.mo.mal.OperationField;
import org.ccsds.moims.mo.mal.ServiceKey;
import org.ccsds.moims.mo.mal.accesscontrol.MALCheckErrorException;
import org.ccsds.moims.mo.mal.consumer.MALInteractionListener;
import org.ccsds.moims.mo.mal.provider.MALPublishInteractionListener;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.IdentifierList;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.Subscription;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.transport.MALEndpoint;
import org.ccsds.moims.mo.mal.transport.MALErrorBody;
import org.ccsds.moims.mo.mal.transport.MALMessage;
import org.ccsds.moims.mo.mal.transport.MALMessageBody;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALMessageListener;
import org.ccsds.moims.mo.mal.transport.MALTransmitErrorException;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import org.junit.Test;

/**
 * Tests how the interactions of a consumer end when its provider does not end
 * them: the provider stays silent for longer than the time limit, or the
 * transport reports that a message was not delivered.
 */
public class InteractionConsumerMapTest {

    /** The time limit, in milliseconds. */
    private static final long LIMIT = 500;
    private static final long WAIT_SECONDS = 5;
    private static final ServiceKey SERVICE = new ServiceKey(new UShort(900),
            new UOctet((short) 1), new UShort(1));
    private static final OperationField[] NONE = new OperationField[0];
    private static final MALOperation SUBMIT = new MALSubmitOperation(SERVICE, new UShort(1),
            new Identifier("submit"), new UShort(1), NONE);
    private static final MALOperation REQUEST = new MALRequestOperation(SERVICE, new UShort(2),
            new Identifier("request"), new UShort(1), NONE, NONE);
    private static final MALOperation INVOKE = new MALInvokeOperation(SERVICE, new UShort(3),
            new Identifier("invoke"), new UShort(1), NONE, NONE, NONE);
    private static final MALOperation PROGRESS = new MALProgressOperation(SERVICE, new UShort(4),
            new Identifier("progress"), new UShort(1), NONE, NONE, NONE, NONE);
    private static final MALPubSubOperation PUBSUB = new MALPubSubOperation(SERVICE,
            new UShort(5), new Identifier("pubsub"), new UShort(1), NONE, NONE);
    private static final String TIMED_OUT = " " + MALHelper.DELIVERY_TIMEDOUT_ERROR_NUMBER;
    private static final String FAILED = " " + MALHelper.DELIVERY_FAILED_ERROR_NUMBER;

    private final InteractionConsumerMap transactions
            = new InteractionConsumerMap(new InteractionTimeout(LIMIT));
    private final MALSender sender = new MALSender(message -> message, transactions,
            new InteractionPubSubMap());
    private final BlockingQueue<MALMessageHeader> sent = new LinkedBlockingQueue<>();
    private Recipient whenSent = sent::add;
    private final MessageTarget provider = new MessageTarget(new SilentEndpoint(),
            new URI("test://provider"), new URI("test://broker"), new Blob(new byte[0]), null);
    private final BlockingQueue<String> told = new LinkedBlockingQueue<>();
    private final MALInteractionListener listener = listener(MALInteractionListener.class);
    private final MALPublishInteractionListener publisher
            = listener(MALPublishInteractionListener.class);

    @Test(timeout = 20000)
    public void anAsynchronousConsumerIsToldThatTheProviderIsSilent() throws Exception {
        final Map<String, String> expected = new TreeMap<>();
        for (final AsynchronousCall call : asynchronousCalls()) {
            expected.put(call.make().toString(), call.errorCallback + TIMED_OUT);
        }
        assertEquals(expected, toldByTransaction(expected.size()));
        assertNothingMoreIsTold();
    }

    @Test(timeout = 20000)
    public void anAsynchronousConsumerIsToldThatItsMessageWasNotDelivered() throws Exception {
        final Map<String, String> expected = new TreeMap<>();
        for (final AsynchronousCall call : asynchronousCalls()) {
            expected.put(call.make().toString(), call.errorCallback + FAILED);
            transactions.handleError(sent.take(), new DeliveryFailedException("test"), null);
        }
        assertEquals(expected, toldByTransaction(expected.size()));
        assertNothingMoreIsTold();
    }

    @Test(timeout = 20000)
    public void aSynchronousCallEndsWhenTheProviderIsSilent() throws Exception {
        final Map<String, CompletableFuture<String>> outcomes = new TreeMap<>();
        synchronousCalls().forEach((name, call) -> outcomes.put(name, inAnotherThread(call)));
        for (final Map.Entry<String, CompletableFuture<String>> outcome : outcomes.entrySet()) {
            assertEquals(outcome.getKey(), "error" + TIMED_OUT,
                    outcome.getValue().completeOnTimeout("nothing", WAIT_SECONDS,
                            TimeUnit.SECONDS).get());
        }
        assertTrue("The caller gets the error, and not the listener", told.isEmpty());
    }

    /**
     * The synchronous calls of these patterns return with the acknowledgement:
     * what follows goes to the listener, as in the asynchronous ones.
     */
    @Test(timeout = 20000)
    public void theConsumerIsToldWhenTheProviderIsSilentAfterItsAcknowledgement() throws Exception {
        final Map<String, String> expected = new TreeMap<>();
        for (final boolean isSynchronous : new boolean[]{true, false}) {
            start(isSynchronous, INVOKE, MALInvokeOperation.INVOKE_STAGE);
            final MALMessageHeader invoke = sent.take();
            answer(invoke, MALInvokeOperation.INVOKE_ACK_STAGE);
            assertTold("invokeAckReceived");
            expected.put(invoke.getTransactionId().toString(),
                    "invokeResponseErrorReceived" + TIMED_OUT);

            start(isSynchronous, PROGRESS, MALProgressOperation.PROGRESS_STAGE);
            final MALMessageHeader progress = sent.take();
            answer(progress, MALProgressOperation.PROGRESS_ACK_STAGE);
            assertTold("progressAckReceived");
            answer(progress, MALProgressOperation.PROGRESS_UPDATE_STAGE);
            assertTold("progressUpdateReceived");
            expected.put(progress.getTransactionId().toString(),
                    "progressResponseErrorReceived" + TIMED_OUT);
        }
        assertEquals(expected, toldByTransaction(expected.size()));
    }

    /**
     * A provider can answer before the call that sent the request returns.
     */
    @Test(timeout = 20000)
    public void anAnswerCanArriveBeforeTheMessageCountsAsSent() throws Exception {
        whenSent = request -> answer(request, MALRequestOperation.REQUEST_RESPONSE_STAGE);
        start(false, REQUEST, MALRequestOperation.REQUEST_STAGE);
        assertTold("requestResponseReceived");
        whenSent = request -> answer(request, MALInvokeOperation.INVOKE_ACK_STAGE);
        start(false, INVOKE, MALInvokeOperation.INVOKE_STAGE);
        assertTold("invokeAckReceived");
        assertTold("invokeResponseErrorReceived" + TIMED_OUT);
    }

    /**
     * The limit is the silence of the provider, not the length of the
     * interaction.
     */
    @Test(timeout = 20000)
    public void anInteractionGoesOnAsLongAsTheProviderSendsMessages() throws Exception {
        start(false, PROGRESS, MALProgressOperation.PROGRESS_STAGE);
        final MALMessageHeader request = sent.take();
        answer(request, MALProgressOperation.PROGRESS_ACK_STAGE);
        assertTold("progressAckReceived");
        for (int i = 0; i < 12; i++) {
            Thread.sleep(LIMIT / 10);
            answer(request, MALProgressOperation.PROGRESS_UPDATE_STAGE);
            assertTold("progressUpdateReceived");
        }
        answer(request, MALProgressOperation.PROGRESS_RESPONSE_STAGE);
        assertTold("progressResponseReceived");
    }

    @Test(timeout = 20000)
    public void aLateReplyIsNotDelivered() throws Exception {
        start(false, REQUEST, MALRequestOperation.REQUEST_STAGE);
        final MALMessageHeader request = sent.take();
        assertTold("requestErrorReceived" + TIMED_OUT);
        try {
            answer(request, MALRequestOperation.REQUEST_RESPONSE_STAGE);
            fail("The interaction has already ended");
        } catch (MALException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains(
                    request.getTransactionId().toString()));
        }
        assertNothingMoreIsTold();
    }

    /**
     * Nobody answers a message that was not sent, so its transaction would stay
     * for good.
     */
    @Test(timeout = 20000)
    public void aMessageThatIsNotSentLeavesNoTransactionBehind() throws Exception {
        final Map<String, Call> calls = synchronousCalls();
        for (final AsynchronousCall call : asynchronousCalls()) {
            calls.put("asynchronous " + calls.size(), call::make);
        }
        whenSent = request -> {
            sent.add(request);
            throw new MALTransmitErrorException(request, new DeliveryFailedException("test"), null);
        };
        for (final Map.Entry<String, Call> call : calls.entrySet()) {
            assertEquals(call.getKey(), "error" + FAILED, outcome(call.getValue()));
            assertForgotten(call.getKey(), sent.take());
        }

        // The same if the access control of the consumer refuses the message
        final MALSender refused = new MALSender(message -> {
            sent.add(message.getHeader());
            throw new MALCheckErrorException(new AuthorisationFailException("test"), null);
        }, transactions, new InteractionPubSubMap());
        final String refusal = "error " + MALHelper.AUTHORISATION_FAIL_ERROR_NUMBER;
        assertEquals(refusal, outcome(() -> refused.synchronousInteraction(provider, SUBMIT,
                MALSubmitOperation.SUBMIT_STAGE, null)));
        assertForgotten("refused", sent.take());
        assertEquals(refusal, outcome(() -> refused.asynchronousInteraction(provider, SUBMIT,
                MALSubmitOperation.SUBMIT_STAGE, listener)));
        assertForgotten("refused", sent.take());
        assertNothingMoreIsTold();
    }

    private void assertForgotten(final String call, final MALMessageHeader request)
            throws MALInteractionException {
        try {
            answer(request, MALSubmitOperation.SUBMIT_ACK_STAGE);
            fail(call + ": the transaction is still there");
        } catch (MALException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains(
                    request.getTransactionId().toString()));
        }
        assertNull(call, transactions.waitForResponse(request.getTransactionId()));
    }

    @Test(timeout = 20000)
    public void aListenerCanWaitForAnotherInteraction() throws Exception {
        final Call answered = () -> {
            final CompletableFuture<String> second = inAnotherThread(
                    () -> answer(sent.take(), MALSubmitOperation.SUBMIT_ACK_STAGE));
            sender.synchronousInteraction(provider, SUBMIT, MALSubmitOperation.SUBMIT_STAGE, null);
            told.add(second.get());
        };
        // In the callback of a reply
        sender.asynchronousInteraction(provider, REQUEST, MALRequestOperation.REQUEST_STAGE,
                calling(answered));
        final MALMessageHeader request = sent.take();
        inAnotherThread(() -> answer(request, MALRequestOperation.REQUEST_RESPONSE_STAGE));
        assertTold("done");

        // In the callback of a timeout, where the second one ends the same way
        sender.asynchronousInteraction(provider, REQUEST, MALRequestOperation.REQUEST_STAGE,
                calling(() -> told.add(outcome(() -> sender.synchronousInteraction(provider,
                        SUBMIT, MALSubmitOperation.SUBMIT_STAGE, null)))));
        assertTold("error" + TIMED_OUT);
    }

    @Test(timeout = 20000)
    public void aSlowListenerDelaysNoOtherInteraction() throws Exception {
        final CountDownLatch release = new CountDownLatch(1);
        sender.asynchronousInteraction(provider, INVOKE, MALInvokeOperation.INVOKE_STAGE,
                calling(release::await));
        final MALMessageHeader slow = sent.take();
        final CompletableFuture<String> callback = inAnotherThread(
                () -> answer(slow, MALInvokeOperation.INVOKE_ACK_STAGE));

        start(false, REQUEST, MALRequestOperation.REQUEST_STAGE);
        answer(sent.take(), MALRequestOperation.REQUEST_RESPONSE_STAGE);
        assertTold("requestResponseReceived");
        start(false, SUBMIT, MALSubmitOperation.SUBMIT_STAGE);
        assertTold("submitErrorReceived" + TIMED_OUT);

        // It was the consumer that took longer than the limit, not the provider
        Thread.sleep(LIMIT);
        assertFalse(callback.isDone());
        release.countDown();
        assertEquals("done", callback.get());
        answer(slow, MALInvokeOperation.INVOKE_RESPONSE_STAGE);
        assertNothingMoreIsTold();
    }

    // ---------------------------------------------------------------- helpers

    /**
     * A call that can fail.
     */
    @FunctionalInterface
    private interface Call {

        void make() throws Exception;
    }

    /**
     * Receives the messages of the consumer.
     */
    @FunctionalInterface
    private interface Recipient {

        void receive(MALMessageHeader request) throws MALException, MALInteractionException;
    }

    /**
     * An asynchronous call, and how the listener is told about its error.
     */
    private static final class AsynchronousCall {

        private final String errorCallback;
        private final Callable<MALMessage> call;

        AsynchronousCall(final String errorCallback, final Callable<MALMessage> call) {
            this.errorCallback = errorCallback;
            this.call = call;
        }

        Long make() throws Exception {
            return call.call().getHeader().getTransactionId();
        }
    }

    private Map<String, Call> synchronousCalls() {
        final IdentifierList names = new IdentifierList();
        names.add(new Identifier("subscription"));
        final Map<String, Call> calls = new TreeMap<>();
        calls.put("submit", () -> sender.synchronousInteraction(provider, SUBMIT,
                MALSubmitOperation.SUBMIT_STAGE, null));
        calls.put("request", () -> sender.synchronousInteraction(provider, REQUEST,
                MALRequestOperation.REQUEST_STAGE, null));
        calls.put("invoke", () -> sender.synchronousInteraction(provider, INVOKE,
                MALInvokeOperation.INVOKE_STAGE, listener));
        calls.put("progress", () -> sender.synchronousInteraction(provider, PROGRESS,
                MALProgressOperation.PROGRESS_STAGE, listener));
        calls.put("register", () -> sender.register(provider, PUBSUB, subscription(), listener));
        calls.put("deregister", () -> sender.deregister(provider, PUBSUB, names));
        calls.put("publish register", () -> sender.publishRegister("consumer", provider, PUBSUB,
                null, null, publisher));
        calls.put("publish deregister", () -> sender.publishDeregister(provider, PUBSUB));
        return calls;
    }

    private List<AsynchronousCall> asynchronousCalls() {
        final IdentifierList names = new IdentifierList();
        names.add(new Identifier("subscription"));
        final List<AsynchronousCall> calls = new ArrayList<>();
        calls.add(new AsynchronousCall("submitErrorReceived", () -> sender.asynchronousInteraction(
                provider, SUBMIT, MALSubmitOperation.SUBMIT_STAGE, listener)));
        calls.add(new AsynchronousCall("requestErrorReceived", () -> sender.asynchronousInteraction(
                provider, REQUEST, MALRequestOperation.REQUEST_STAGE, listener)));
        calls.add(new AsynchronousCall("invokeAckErrorReceived",
                () -> sender.asynchronousInteraction(provider, INVOKE,
                        MALInvokeOperation.INVOKE_STAGE, listener)));
        calls.add(new AsynchronousCall("progressAckErrorReceived",
                () -> sender.asynchronousInteraction(provider, PROGRESS,
                        MALProgressOperation.PROGRESS_STAGE, listener)));
        calls.add(new AsynchronousCall("registerErrorReceived", () -> sender.registerAsync(
                provider, PUBSUB, subscription(), listener)));
        // The MAL has no callback of its own for the error of a deregister
        calls.add(new AsynchronousCall("registerErrorReceived", () -> sender.deregisterAsync(
                provider, PUBSUB, names, listener)));
        calls.add(new AsynchronousCall("publishRegisterErrorReceived",
                () -> sender.publishRegisterAsync("consumer", provider, PUBSUB, null, null,
                        publisher)));
        calls.add(new AsynchronousCall("publishRegisterErrorReceived",
                () -> sender.publishDeregisterAsync(provider, PUBSUB, publisher)));
        return calls;
    }

    private static Subscription subscription() {
        return new Subscription(new Identifier("subscription"), null, null, null);
    }

    private void start(final boolean isSynchronous, final MALOperation operation,
            final UOctet stage) throws Exception {
        if (isSynchronous) {
            inAnotherThread(() -> sender.synchronousInteraction(provider, operation, stage,
                    listener));
        } else {
            sender.asynchronousInteraction(provider, operation, stage, listener);
        }
    }

    private void answer(final MALMessageHeader request, final UOctet stage)
            throws MALException, MALInteractionException {
        transactions.handleStage(new Message(new MALMessageHeader(request.getTo(),
                request.getAuthenticationId(), request.getFrom(), Time.now(),
                request.getInteractionType(), stage, request.getTransactionId(),
                request.getServiceArea(), request.getService(), request.getOperation(),
                request.getAreaVersion(), false, new NamedValueList())));
    }

    private void assertTold(final String expected) throws InterruptedException {
        assertEquals(expected, withoutTransaction(told.poll(WAIT_SECONDS, TimeUnit.SECONDS)));
    }

    private void assertNothingMoreIsTold() throws InterruptedException {
        assertNull(told.poll(LIMIT * 3 / 2, TimeUnit.MILLISECONDS));
    }

    private static String withoutTransaction(final String entry) {
        return (entry != null) ? entry.substring(entry.indexOf(':') + 1) : null;
    }

    /**
     * @return What the listeners are told next, by the transaction.
     */
    private Map<String, String> toldByTransaction(final int count) throws InterruptedException {
        final Map<String, String> entries = new TreeMap<>();
        for (int i = 0; i < count; i++) {
            final String entry = told.poll(WAIT_SECONDS, TimeUnit.SECONDS);
            if (entry != null) {
                entries.put(entry.substring(0, entry.indexOf(':')), withoutTransaction(entry));
            }
        }
        return entries;
    }

    /**
     * Creates a listener that keeps what it is told: the transaction, the name
     * of the callback, and the number of the error.
     */
    private <T> T listener(final Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, arguments) -> {
                    final MALMessageHeader header = (MALMessageHeader) arguments[0];
                    // The generated adapters find their callback by the operation
                    assertNotNull(header.getOperation());
                    String entry = header.getTransactionId() + ":" + method.getName();
                    if (arguments[1] instanceof MALErrorBody) {
                        entry += " " + ((MALErrorBody) arguments[1]).getErrorNumber();
                    }
                    told.add(entry);
                    return null;
                }));
    }

    /**
     * Creates a listener that makes a call in each of its callbacks.
     */
    private MALInteractionListener calling(final Call call) {
        final Class<MALInteractionListener> type = MALInteractionListener.class;
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, arguments) -> {
                    call.make();
                    return null;
                }));
    }

    private static CompletableFuture<String> inAnotherThread(final Call call) {
        final CompletableFuture<String> outcome = new CompletableFuture<>();
        final Thread thread = new Thread(() -> outcome.complete(outcome(call)));
        thread.setDaemon(true);
        thread.start();
        return outcome;
    }

    private static String outcome(final Call call) {
        try {
            call.make();
            return "done";
        } catch (MALInteractionException ex) {
            return "error " + ex.getStandardError().getErrorNumber();
        } catch (Exception ex) {
            return ex.toString();
        }
    }

    /**
     * A message without a body.
     */
    private static final class Message implements MALMessage {

        private final MALMessageHeader header;

        Message(final MALMessageHeader header) {
            this.header = header;
        }

        @Override
        public MALMessageHeader getHeader() {
            return header;
        }

        @Override
        public MALMessageBody getBody() {
            return null;
        }

        @Override
        public Map getQoSProperties() {
            return null;
        }
    }

    /**
     * The endpoint of a consumer whose messages get no answer.
     */
    private final class SilentEndpoint implements MALEndpoint {

        @Override
        public MALMessage createMessage(final Blob authenticationId, final URI uriTo,
                final Time timestamp, final InteractionType interactionType,
                final UOctet interactionStage, final Long transactionId,
                final UShort serviceArea, final UShort service, final UShort operation,
                final UOctet serviceVersion, final Boolean isErrorMessage,
                final NamedValueList supplements, final Map qosProperties, final Object... body) {
            return new Message(new MALMessageHeader(new Identifier(getURI().getValue()),
                    authenticationId, new Identifier(uriTo.getValue()), timestamp,
                    interactionType, interactionStage, transactionId, serviceArea, service,
                    operation, serviceVersion, isErrorMessage, supplements));
        }

        @Override
        public void sendMessage(final MALMessage message)
                throws MALException, MALTransmitErrorException {
            try {
                whenSent.receive(message.getHeader());
            } catch (MALTransmitErrorException ex) {
                throw ex;
            } catch (MALInteractionException ex) {
                throw new MALException("The answer failed", ex);
            }
        }

        @Override
        public void sendMessages(final MALMessage[] messages) {
            // not used
        }

        @Override
        public void startMessageDelivery() {
            // not used
        }

        @Override
        public void stopMessageDelivery() {
            // not used
        }

        @Override
        public void setMessageListener(final MALMessageListener messageListener) {
            // not used
        }

        @Override
        public URI getURI() {
            return new URI("test://consumer");
        }

        @Override
        public String getLocalName() {
            return "consumer";
        }

        @Override
        public void close() {
            // not used
        }
    }
}
