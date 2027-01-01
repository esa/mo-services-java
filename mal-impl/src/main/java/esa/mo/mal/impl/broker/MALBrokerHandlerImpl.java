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
package esa.mo.mal.impl.broker;

import esa.mo.mal.impl.interactionpatterns.IPProviderHandler;
import esa.mo.mal.impl.pubsub.NotifyMessage;
import esa.mo.mal.impl.pubsub.NotifyMessageBody;
import esa.mo.mal.impl.pubsub.SubscriptionSource;
import esa.mo.mal.impl.pubsub.PublisherSource;
import esa.mo.mal.impl.pubsub.UpdateKeyValues;
import esa.mo.mal.impl.transport.ChainChannel;
import esa.mo.mal.impl.util.MALCloseable;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import org.ccsds.moims.mo.mal.IncorrectStateException;
import org.ccsds.moims.mo.mal.MALException;
import org.ccsds.moims.mo.mal.MALInteractionException;
import org.ccsds.moims.mo.mal.UnknownException;
import org.ccsds.moims.mo.mal.broker.MALBrokerBinding;
import org.ccsds.moims.mo.mal.broker.MALBrokerHandler;
import org.ccsds.moims.mo.mal.provider.MALInteraction;
import org.ccsds.moims.mo.mal.structures.*;
import org.ccsds.moims.mo.mal.transport.*;

/**
 * Base implementation of the MALBrokerHandler class that should be extended by
 * real broker implementations.
 */
public class MALBrokerHandlerImpl implements MALBrokerHandler, MALCloseable {

    /**
     * A consumer: its URI, which is only what it states, and the connection
     * that its messages arrive on, or null if the transport has none. A peer
     * that states the URI of another consumer is another consumer.
     */
    private record ConsumerKey(String uri, ChainChannel connection) {
    }

    /**
     * A publisher of one operation: its URI and its connection, as for a
     * consumer.
     */
    private record PublisherKey(String uri, int operation, ChainChannel connection) {

        /**
         * Returns whether this is another connection of the given publisher,
         * which closed.
         */
        boolean isClosedConnectionOf(final PublisherKey publisher) {
            return connection != null && connection.isClosed()
                    && operation == publisher.operation && uri.equals(publisher.uri);
        }
    }

    private final List<MALBrokerBindingImpl> brokers = new LinkedList<>();
    private final Map<PublisherKey, PublisherSource> publishers = new HashMap<>();
    private final Map<String, Map<ConsumerKey, SubscriptionSource>> consumers = new HashMap<>();

    /**
     * Constructor.
     */
    public MALBrokerHandlerImpl() {
    }

    @Override
    public void malInitialize(MALBrokerBinding brokerBinding) {
        brokers.add((MALBrokerBindingImpl) brokerBinding);
    }

    @Override
    public void malFinalize(MALBrokerBinding brokerBinding) {
        brokers.remove((MALBrokerBindingImpl) brokerBinding);
    }

    @Override
    public synchronized void handleRegister(final MALInteraction interaction,
            final MALRegisterBody body) throws MALInteractionException, MALException {
        final MALMessageHeader hdr = interaction.getMessageHeader();
        final Subscription subscription = body.getSubscription();
        final String brokerKey = hdr.getTo().getValue();

        report(brokerKey);
        if (subscription != null) {
            SubscriptionSource sub = this.getConsumerEntry(brokerKey, interaction, true);
            sub.addSubscription(hdr, subscription);
        }
        report(brokerKey);
    }

    @Override
    public synchronized void handlePublishRegister(final MALInteraction interaction,
            final MALPublishRegisterBody body) throws MALInteractionException, MALException {
        final MALMessageHeader hdr = interaction.getMessageHeader();
        final String providerKey = hdr.getFrom().getValue();

        report(providerKey);
        PublisherSource s = this.getPublisherSource(interaction, true);
        s.setSubscriptionKeyNames(body.getSubscriptionKeyNames());
        report(providerKey);
    }

    @Override
    public void handlePublish(final MALInteraction interaction,
            final MALPublishBody body) throws MALInteractionException, MALException {
        final MALMessageHeader hdr = interaction.getMessageHeader();
        // Generate the Notify Messages (the matching is done inside it!)
        final List<NotifyMessage> notifyList = this.generateNotifyMessages(interaction, body);
        final String brokerKey = hdr.getTo().getValue();

        final MALBrokerBindingImpl binding = this.getBinding(brokerKey);

        // Dispatch the Notify messages
        for (NotifyMessage msg : notifyList) {
            final String consumerURI = msg.getHeader().getUriTo().getValue();
            final ChainChannel connection = msg.getHeader().getConnection();
            final ConsumerKey consumer = new ConsumerKey(consumerURI, connection);

            if (binding == null) {
                MALBrokerImpl.LOGGER.log(Level.WARNING,
                        "The Broker was unable to find a binding to URI: {0}",
                        consumerURI);
                handleConsumerCommunicationError(brokerKey, consumer);
                continue;
            }

            NotifyMessageBody msgBody = msg.getBody();

            try {
                binding.sendNotify(connection,
                        msgBody.getArea(),
                        msgBody.getService(),
                        msgBody.getOperation(),
                        msgBody.getVersion(),
                        new URI(consumerURI),
                        msg.getHeader().getTransactionId(),
                        msg.getHeader().getQosProps(),
                        msgBody.getSubscriptionId(),
                        hdr.getSupplements(),
                        msgBody.getUpdateHeader(),
                        msgBody.getUpdateObjects());
            } catch (MALTransmitErrorException ex) {
                MALBrokerImpl.LOGGER.log(Level.WARNING,
                        "The Broker was unable to send the NOTIFY message:\n{0}",
                        msgBody.toString());
                handleConsumerCommunicationError(brokerKey, consumer);
            }
        }
    }

    @Override
    public synchronized void handleDeregister(final MALInteraction interaction,
            final MALDeregisterBody body) throws MALInteractionException, MALException {
        final MALMessageHeader hdr = interaction.getMessageHeader();
        final IdentifierList subIds = body.getSubscriptionIds();
        final String brokerKey = hdr.getTo().getValue();

        report(brokerKey);

        if ((subIds != null) && !subIds.isEmpty()) {
            SubscriptionSource sub = this.getConsumerEntry(brokerKey, interaction, false);
            internalDeregisterSubscriptions(brokerKey, sub, subIds);
        }

        report(brokerKey);
    }

    @Override
    public synchronized void handlePublishDeregister(final MALInteraction interaction)
            throws MALInteractionException, MALException {
        final MALMessageHeader hdr = interaction.getMessageHeader();
        final String providerKey = hdr.getFrom().getValue();

        report(providerKey);

        if (this.getPublisherSource(interaction, false) != null) {
            publishers.remove(getPublisherKey(interaction));
            MALBrokerImpl.LOGGER.log(Level.FINE, "Removing publisher! Details: {0}", hdr);
        }

        report(providerKey);
    }

    /**
     * Returns the binding of a broker. Its consumers registered with it, so it
     * is the one that reaches them.
     */
    private synchronized MALBrokerBindingImpl getBinding(final String brokerKey) {
        for (MALBrokerBindingImpl binding : brokers) {
            if (binding.getURI().getValue().equals(brokerKey)) {
                return binding;
            }
        }

        return null;
    }

    private synchronized List<NotifyMessage> generateNotifyMessages(final MALInteraction interaction,
            final MALPublishBody publishBody) throws MALInteractionException, MALException {
        MALBrokerImpl.LOGGER.fine("Checking if Provider is registered...");
        final MALMessageHeader srcHdr = interaction.getMessageHeader();
        PublisherSource details = this.getPublisherSource(interaction, false);

        if (details == null) {
            String msg = "Provider not registered! Please register the provider"
                    + " (with PUBLISH_REGISTER) before publishing!";
            MALBrokerImpl.LOGGER.warning(msg);
            throw new MALInteractionException(new IncorrectStateException(msg));
        }

        IdentifierList keyNames = details.getSubscriptionKeyNames();
        final UpdateHeader updateHeader = publishBody.getUpdateHeader();

        if (updateHeader == null) {
            return new LinkedList<>(); // Empty list
        }

        NullableAttributeList keyValues = updateHeader.getKeyValues();
        IdentifierList srcDomainId = updateHeader.getDomain();

        if (keyValues == null) {
            throw new IllegalArgumentException("keyValues cannot be NULL!");
        }

        if (keyNames == null) {
            throw new IllegalArgumentException("keyNames cannot be NULL!");
        }

        if (keyValues.size() != keyNames.size()) {
            String txt = "The keyValues size don't match the providerNames "
                    + "size: " + keyValues.size() + "!=" + keyNames.size()
                    + "\nkeyNames: " + keyNames.toString()
                    + "\nkeyValues: " + keyValues.toString();

            MALBrokerImpl.LOGGER.warning(txt);
            throw new MALInteractionException(new UnknownException(null));
        }

        // Prepare the Key-Value list
        NamedValueList providerKeyValues = new NamedValueList();

        for (int j = 0; j < keyNames.size(); j++) {
            Identifier name = keyNames.get(j);
            Object value = keyValues.get(j).getValue();
            value = (Attribute) Attribute.javaType2Attribute(value);
            providerKeyValues.add(new NamedValue(name, (Attribute) value));
        }

        UpdateKeyValues providerUpdates = new UpdateKeyValues(srcHdr, srcDomainId, providerKeyValues);
        List<NotifyMessage> notifyMessages = new LinkedList<>();

        final String brokerKey = srcHdr.getTo().getValue();
        this.removeDisconnectedConsumers(brokerKey);
        Collection<SubscriptionSource> subSources = this.getConsumerSubscriptions(brokerKey).values();

        // Iterate through all the consumers and generate
        // the notify list if it matches with any of the subscriptions
        for (SubscriptionSource subSource : subSources) {
            try {
                List<NotifyMessage> list = subSource.generateNotifyMessagesIfMatch(srcHdr, publishBody, providerUpdates);
                notifyMessages.addAll(list);
            } catch (MALException ex) {
                MALBrokerImpl.LOGGER.warning(ex.getMessage());
                throw new MALInteractionException(new UnknownException(null));
            }
        }

        return notifyMessages;
    }

    private synchronized void report(final String key) {
        if (MALBrokerImpl.LOGGER.isLoggable(Level.FINE)) {
            MALBrokerImpl.LOGGER.fine("START REPORT");

            for (Map.Entry<PublisherKey, PublisherSource> publisher : publishers.entrySet()) {
                if (publisher.getKey().uri().equals(key)) {
                    publisher.getValue().report();
                }
            }

            for (SubscriptionSource subscriptionSource : this.getConsumerSubscriptions(key).values()) {
                subscriptionSource.report();
            }

            MALBrokerImpl.LOGGER.fine("END REPORT");
        }
    }

    /**
     * Returns true if subscriptions are still held for a consumer on a broker.
     * Package private, for the tests in this package.
     *
     * @param brokerKey The URI of the broker.
     * @param consumerURI The URI of the consumer.
     * @return True if subscriptions are held for that consumer.
     */
    synchronized boolean hasSubscriptions(final String brokerKey, final String consumerURI) {
        final Map<ConsumerKey, SubscriptionSource> subs = consumers.get(brokerKey);

        return subs != null && subs.keySet().stream().anyMatch(key -> key.uri().equals(consumerURI));
    }

    private Map<ConsumerKey, SubscriptionSource> getConsumerSubscriptions(final String brokerKey) {
        Map<ConsumerKey, SubscriptionSource> subs = consumers.get(brokerKey);

        if (subs == null) {
            subs = new HashMap<>();
            consumers.put(brokerKey, subs);
        }

        return subs;
    }

    private SubscriptionSource getConsumerEntry(final String brokerKey,
            final MALInteraction interaction, final boolean create) {
        if (create) {
            this.removeDisconnectedConsumers(brokerKey);
        }

        final Map<ConsumerKey, SubscriptionSource> subs = this.getConsumerSubscriptions(brokerKey);
        final MALMessageHeader hdr = interaction.getMessageHeader();
        final ChainChannel connection = getConnection(interaction);
        final ConsumerKey key = new ConsumerKey(hdr.getFrom().getValue(), connection);
        SubscriptionSource subSource = subs.get(key);

        if ((subSource == null) && create) {
            subSource = new SubscriptionSource(hdr, connection);
            subs.put(key, subSource);
        }

        return subSource;
    }

    /**
     * Removes the consumers whose connection closed. The transport does not
     * report each of them: a peer is not lost while another connection states
     * the same address.
     */
    private void removeDisconnectedConsumers(final String brokerKey) {
        final Iterator<SubscriptionSource> all = this.getConsumerSubscriptions(brokerKey).values().iterator();

        while (all.hasNext()) {
            final SubscriptionSource consumer = all.next();

            if (consumer.isDisconnected()) {
                MALBrokerImpl.LOGGER.log(Level.FINE,
                        "Removing the Subscriptions of a Consumer that disconnected: {0}", consumer.getSignature());
                all.remove();
            }
        }
    }

    /**
     * Returns the registration of a publisher. A publisher registers only once,
     * so it keeps its registration when its connection closes and it connects
     * again.
     */
    private PublisherSource getPublisherSource(final MALInteraction interaction, final boolean create) {
        final PublisherKey key = getPublisherKey(interaction);
        PublisherSource publisher = publishers.get(key);

        if (publisher == null) {
            publisher = this.removeDisconnectedPublisher(key);

            if ((publisher == null) && create) {
                publisher = new PublisherSource(key.uri() + "_" + key.operation());
                MALBrokerImpl.LOGGER.log(Level.FINE, "New publisher registering: {0}",
                        interaction.getMessageHeader());
            }

            if (publisher != null) {
                publishers.put(key, publisher);
            }
        }

        return publisher;
    }

    /**
     * Removes the registrations that a publisher made over connections that are
     * closed now.
     *
     * @return One of the removed registrations, or null if there was none.
     */
    private PublisherSource removeDisconnectedPublisher(final PublisherKey key) {
        final Iterator<Map.Entry<PublisherKey, PublisherSource>> all = publishers.entrySet().iterator();
        PublisherSource removed = null;

        while (all.hasNext()) {
            final Map.Entry<PublisherKey, PublisherSource> publisher = all.next();

            if (publisher.getKey().isClosedConnectionOf(key)) {
                removed = publisher.getValue();
                all.remove();
            }
        }

        return removed;
    }

    private static PublisherKey getPublisherKey(final MALInteraction interaction) {
        final MALMessageHeader hdr = interaction.getMessageHeader();

        return new PublisherKey(hdr.getFrom().getValue(), hdr.getOperation().getValue(),
                getConnection(interaction));
    }

    /**
     * Returns the connection that a message arrived on, or null if the
     * transport has none.
     */
    private static ChainChannel getConnection(final MALInteraction interaction) {
        return (interaction instanceof IPProviderHandler)
                ? ((IPProviderHandler) interaction).getConnection() : null;
    }

    private synchronized void handleConsumerCommunicationError(final String brokerKey, final ConsumerKey consumer) {
        final SubscriptionSource entry = this.getConsumerSubscriptions(brokerKey).get(consumer);

        if (entry != null) {
            entry.incrementCommsErrorCount();

            // Deregister the subscription if it is unreachable
            if (entry.getCommsErrorCount() != 0) {
                MALBrokerImpl.LOGGER.log(Level.WARNING,
                        "Removing the Consumer Subscription: {0}", consumer.uri());

                internalDeregisterSubscriptions(brokerKey, entry, null);
            }
        }
    }

    /**
     * Removes every subscription held on behalf of the consumers of a peer that
     * the transport reports as gone.
     *
     * Without this the subscriptions are only dropped one at a time, each after
     * a NOTIFY has failed to reach a consumer that is no longer there. A
     * consumer whose own connection is open is kept: the connection that was
     * lost only stated the same address.
     *
     * @param remoteUriPrefix The prefix shared by the URIs of the lost peer.
     */
    public synchronized void removeConsumerSubscriptions(final String remoteUriPrefix) {
        if (remoteUriPrefix == null) {
            return;
        }

        final Iterator<Map<ConsumerKey, SubscriptionSource>> brokerSubs = consumers.values().iterator();

        while (brokerSubs.hasNext()) {
            final Map<ConsumerKey, SubscriptionSource> subs = brokerSubs.next();
            subs.entrySet().removeIf(entry -> {
                final String consumerURI = entry.getKey().uri();
                final ChainChannel connection = entry.getKey().connection();
                final boolean lost = consumerURI.startsWith(remoteUriPrefix)
                        && (connection == null || connection.isClosed());

                if (lost) {
                    MALBrokerImpl.LOGGER.log(Level.FINE,
                            "Removing the Subscriptions of a Consumer that is gone: {0}", consumerURI);
                }

                return lost;
            });

            if (subs.isEmpty()) {
                brokerSubs.remove();
            }
        }
    }

    private void internalDeregisterSubscriptions(final String brokerKey,
            final SubscriptionSource subSource, final IdentifierList subscriptionIds) {
        if (subSource == null) {
            return;
        }

        subSource.removeSubscriptions(subscriptionIds);
        if (!subSource.active()) {
            Map<ConsumerKey, SubscriptionSource> subs = getConsumerSubscriptions(brokerKey);
            subs.remove(new ConsumerKey(subSource.getSignature(), subSource.getConnection()));

            if (subs.isEmpty()) {
                consumers.remove(brokerKey);
            }
        }
    }

    @Override
    public void close() throws MALException {
        throw new UnsupportedOperationException("Not supported yet.");
    }
}
