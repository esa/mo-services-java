/* ----------------------------------------------------------------------------
 * Copyright (C) 2024      European Space Agency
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
package esa.mo.mal.impl.broker;

import java.util.Map;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALHelper;
import org.ccsds.moims.mo.mal.MALInteractionException;
import org.ccsds.moims.mo.mal.MALOperation;
import org.ccsds.moims.mo.mal.provider.MALInteraction;
import org.ccsds.moims.mo.mal.structures.Attribute;
import org.ccsds.moims.mo.mal.structures.AttributeList;
import org.ccsds.moims.mo.mal.structures.AttributeTypeList;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.IdentifierList;
import org.ccsds.moims.mo.mal.structures.InteractionType;
import org.ccsds.moims.mo.mal.structures.NamedValueList;
import org.ccsds.moims.mo.mal.structures.NullableAttribute;
import org.ccsds.moims.mo.mal.structures.NullableAttributeList;
import org.ccsds.moims.mo.mal.structures.Subscription;
import org.ccsds.moims.mo.mal.structures.SubscriptionFilter;
import org.ccsds.moims.mo.mal.structures.SubscriptionFilterList;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.structures.Union;
import org.ccsds.moims.mo.mal.structures.UpdateHeader;
import org.ccsds.moims.mo.mal.transport.MALMessageHeader;
import org.ccsds.moims.mo.mal.transport.MALPublishBody;
import org.ccsds.moims.mo.mal.transport.MALPublishRegisterBody;
import org.ccsds.moims.mo.mal.transport.MALRegisterBody;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

/**
 * Tests the removal of the subscriptions of consumers that the transport
 * reports as gone, and what the broker does with a published update.
 */
public class MALBrokerHandlerImplTest {

    private static final String BROKER_URI = "maltcp://10.0.0.1:1024/broker";
    private static final String PROVIDER_URI = "maltcp://10.0.0.1:1024/provider";
    private static final Identifier KEY_NAME = new Identifier("key");
    private static final int OPERATION = 1;

    /**
     * A consumer that disconnects has all of its subscriptions removed, not
     * just the one that happens to be published to next.
     */
    @Test
    public void testLostConsumerLosesEveryOneOfItsSubscriptions() throws Exception {
        MALBrokerHandlerImpl handler = new MALBrokerHandlerImpl();

        register(handler, "maltcp://10.0.0.1:1025/896229975", "SUB-A");
        register(handler, "maltcp://10.0.0.1:1025/672864643", "SUB-B");

        assertTrue(isRegistered(handler, "maltcp://10.0.0.1:1025/896229975"));
        assertTrue(isRegistered(handler, "maltcp://10.0.0.1:1025/672864643"));

        handler.removeConsumerSubscriptions("maltcp://10.0.0.1:1025/");

        assertFalse(isRegistered(handler, "maltcp://10.0.0.1:1025/896229975"));
        assertFalse(isRegistered(handler, "maltcp://10.0.0.1:1025/672864643"));
    }

    /**
     * The consumers of a peer that is still connected are left alone.
     */
    @Test
    public void testOtherConsumersAreKept() throws Exception {
        MALBrokerHandlerImpl handler = new MALBrokerHandlerImpl();

        register(handler, "maltcp://10.0.0.1:1025/896229975", "SUB-A");
        register(handler, "maltcp://10.0.0.1:2048/111111111", "SUB-B");

        handler.removeConsumerSubscriptions("maltcp://10.0.0.1:1025/");

        assertFalse(isRegistered(handler, "maltcp://10.0.0.1:1025/896229975"));
        assertTrue(isRegistered(handler, "maltcp://10.0.0.1:2048/111111111"));
    }

    /**
     * A peer on port 10250 is not a peer on port 1025, even though one URI
     * starts with the other. This is why the prefix carries the delimiter.
     */
    @Test
    public void testPeerOnALongerPortIsNotMatched() throws Exception {
        MALBrokerHandlerImpl handler = new MALBrokerHandlerImpl();

        register(handler, "maltcp://10.0.0.1:1025/896229975", "SUB-A");
        register(handler, "maltcp://10.0.0.1:10250/222222222", "SUB-B");

        handler.removeConsumerSubscriptions("maltcp://10.0.0.1:1025/");

        assertFalse(isRegistered(handler, "maltcp://10.0.0.1:1025/896229975"));
        assertTrue(isRegistered(handler, "maltcp://10.0.0.1:10250/222222222"));
    }

    /**
     * A prefix that matches nothing, and a null one, are harmless.
     */
    @Test
    public void testUnknownAndNullPrefixesAreHarmless() throws Exception {
        MALBrokerHandlerImpl handler = new MALBrokerHandlerImpl();

        register(handler, "maltcp://10.0.0.1:1025/896229975", "SUB-A");

        handler.removeConsumerSubscriptions("maltcp://10.0.0.1:9999/");
        handler.removeConsumerSubscriptions(null);

        assertTrue(isRegistered(handler, "maltcp://10.0.0.1:1025/896229975"));
    }

    /**
     * A filter with a value of another type than the key matches no update, and
     * does not take the updates away from the other consumers.
     */
    @Test
    public void testFilterOfAnotherTypeDoesNotAffectOtherConsumers() throws Exception {
        MALBrokerHandlerImpl handler = new MALBrokerHandlerImpl();

        register(handler, "maltcp://10.0.0.1:1025/896229975", subscriptionWithFilter("SUB-A", new Union(3L)));
        register(handler, "maltcp://10.0.0.1:2048/111111111", subscriptionWithFilter("SUB-B", new UShort(3)));

        registerProvider(handler);
        publish(handler, new UShort(3));

        assertFalse(hadUpdateFor(handler, "maltcp://10.0.0.1:1025/896229975"));
        assertTrue(hadUpdateFor(handler, "maltcp://10.0.0.1:2048/111111111"));
    }

    /**
     * A subscription that selects a key that the provider does not have does
     * not take the updates away from any consumer.
     */
    @Test
    public void testUnknownSelectedKeyDoesNotAffectAnyConsumer() throws Exception {
        MALBrokerHandlerImpl handler = new MALBrokerHandlerImpl();
        IdentifierList selectedKeys = new IdentifierList();
        selectedKeys.add(new Identifier("unknown"));

        register(handler, "maltcp://10.0.0.1:1025/896229975",
                new Subscription(new Identifier("SUB-A"), null, selectedKeys, null));
        register(handler, "maltcp://10.0.0.1:2048/111111111", "SUB-B");

        registerProvider(handler);
        publish(handler, new UShort(3));

        assertTrue(hadUpdateFor(handler, "maltcp://10.0.0.1:1025/896229975"));
        assertTrue(hadUpdateFor(handler, "maltcp://10.0.0.1:2048/111111111"));
    }

    /**
     * A provider that did not register gets the error that tells it so.
     */
    @Test
    public void testPublishWithoutRegisterIsRefused() {
        assertPublishIsRefused(new MALBrokerHandlerImpl());
    }

    /**
     * A provider that deregistered is like one that never registered.
     */
    @Test
    public void testPublishAfterDeregisterIsRefused() throws Exception {
        MALBrokerHandlerImpl handler = new MALBrokerHandlerImpl();

        registerProvider(handler);
        handler.handlePublishDeregister(new InteractionStub(headerFrom(PROVIDER_URI)));

        assertPublishIsRefused(handler);
    }

    /**
     * A provider registers and deregisters each of its operations on its own.
     */
    @Test
    public void testDeregisterKeepsTheOtherOperations() throws Exception {
        MALBrokerHandlerImpl handler = new MALBrokerHandlerImpl();
        int otherOperation = OPERATION + 1;

        registerProvider(handler);
        handler.handlePublishDeregister(new InteractionStub(headerFrom(PROVIDER_URI, otherOperation)));

        publish(handler, new UShort(3));
    }

    /**
     * Registers a subscription for a consumer against the broker.
     */
    private void register(MALBrokerHandlerImpl handler,
            String consumerURI, String subscriptionId) throws Exception {
        register(handler, consumerURI, new Subscription(new Identifier(subscriptionId)));
    }

    private void register(MALBrokerHandlerImpl handler,
            String consumerURI, Subscription subscription) throws Exception {
        handler.handleRegister(new InteractionStub(headerFrom(consumerURI)), new RegisterBodyStub(subscription));
    }

    /**
     * Returns a subscription to the updates whose key has the given value.
     */
    private static Subscription subscriptionWithFilter(String subscriptionId, Attribute value) {
        SubscriptionFilterList filters = new SubscriptionFilterList();
        filters.add(new SubscriptionFilter(KEY_NAME, new AttributeList(value)));
        return new Subscription(new Identifier(subscriptionId), null, null, filters);
    }

    /**
     * Registers the provider against the broker.
     */
    private void registerProvider(MALBrokerHandlerImpl handler) throws Exception {
        IdentifierList keyNames = new IdentifierList();
        keyNames.add(KEY_NAME);
        handler.handlePublishRegister(new InteractionStub(headerFrom(PROVIDER_URI)),
                new PublishRegisterBodyStub(keyNames));
    }

    /**
     * Publishes an update of the provider.
     */
    private void publish(MALBrokerHandlerImpl handler, Attribute keyValue) throws Exception {
        NullableAttributeList keyValues = new NullableAttributeList();
        keyValues.add(new NullableAttribute(keyValue));
        handler.handlePublish(new InteractionStub(headerFrom(PROVIDER_URI)),
                new PublishBodyStub(new UpdateHeader(null, null, keyValues)));
    }

    private void assertPublishIsRefused(MALBrokerHandlerImpl handler) {
        MALInteractionException ex = assertThrows(MALInteractionException.class,
                () -> publish(handler, new UShort(3)));

        assertEquals(MALHelper.INCORRECT_STATE_ERROR_NUMBER, ex.getStandardError().getErrorNumber());
    }

    /**
     * Returns the header of a message from the given URI to the broker.
     */
    private static MALMessageHeader headerFrom(String uri) {
        return headerFrom(uri, OPERATION);
    }

    private static MALMessageHeader headerFrom(String uri, int operation) {
        return new MALMessageHeader(
                new Identifier(uri),
                new Blob("".getBytes()),
                new Identifier(BROKER_URI),
                Time.now(),
                InteractionType.PUBSUB,
                new UOctet((short) 1),
                0L,
                new UShort(1),
                new UShort(1),
                new UShort(operation),
                new UOctet((short) 1),
                Boolean.FALSE,
                new NamedValueList());
    }

    /**
     * Returns true if the broker still holds subscriptions for a consumer.
     */
    private boolean isRegistered(MALBrokerHandlerImpl handler, String consumerURI) {
        return handler.hasSubscriptions(BROKER_URI, consumerURI);
    }

    /**
     * Returns true if the broker had an update for the consumer. The broker has
     * no connection to the consumers of these tests, and it removes a consumer
     * that it cannot reach when it has an update for it.
     */
    private boolean hadUpdateFor(MALBrokerHandlerImpl handler, String consumerURI) {
        return !isRegistered(handler, consumerURI);
    }

    /**
     * The smallest MALInteraction that handleRegister needs.
     */
    private static final class InteractionStub implements MALInteraction {

        private final MALMessageHeader header;

        InteractionStub(MALMessageHeader header) {
            this.header = header;
        }

        @Override
        public MALMessageHeader getMessageHeader() {
            return header;
        }

        @Override
        public MALOperation getOperation() {
            return null;
        }

        @Override
        public void setQoSProperty(String name, Object value) {
        }

        @Override
        public Object getQoSProperty(String name) {
            return null;
        }

        @Override
        public Map<String, Object> getQoSProperties() {
            return null;
        }
    }

    /**
     * The smallest MALRegisterBody that handleRegister needs.
     */
    private static final class RegisterBodyStub implements MALRegisterBody {

        private final Subscription subscription;

        RegisterBodyStub(Subscription subscription) {
            this.subscription = subscription;
        }

        @Override
        public Subscription getSubscription() {
            return subscription;
        }

        @Override
        public int getElementCount() {
            return 1;
        }

        @Override
        public Object getBodyElement(int index, Object element) throws MALException {
            return subscription;
        }
    }

    /**
     * The smallest MALPublishRegisterBody that handlePublishRegister needs.
     */
    private static final class PublishRegisterBodyStub implements MALPublishRegisterBody {

        private final IdentifierList keyNames;

        PublishRegisterBodyStub(IdentifierList keyNames) {
            this.keyNames = keyNames;
        }

        @Override
        public IdentifierList getSubscriptionKeyNames() {
            return keyNames;
        }

        @Override
        public AttributeTypeList getSubscriptionKeyTypes() {
            return null;
        }

        @Override
        public int getElementCount() {
            return 1;
        }

        @Override
        public Object getBodyElement(int index, Object element) {
            return keyNames;
        }
    }

    /**
     * The smallest MALPublishBody that handlePublish needs: without objects.
     */
    private static final class PublishBodyStub implements MALPublishBody {

        private final UpdateHeader updateHeader;

        PublishBodyStub(UpdateHeader updateHeader) {
            this.updateHeader = updateHeader;
        }

        @Override
        public UpdateHeader getUpdateHeader() {
            return updateHeader;
        }

        @Override
        public Object[] getUpdateObjects() {
            return new Object[0];
        }

        @Override
        public Object getUpdateObject(int updateIndex) {
            return null;
        }

        @Override
        public int getElementCount() {
            return 1;
        }

        @Override
        public Object getBodyElement(int index, Object element) {
            return updateHeader;
        }
    }
}
