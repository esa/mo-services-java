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
package esa.mo.mal.impl;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.logging.Level;
import org.ccsds.moims.mo.mal.consumer.MALInteractionListener;
import org.ccsds.moims.mo.mal.provider.MALPublishInteractionListener;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.IdentifierList;
import org.ccsds.moims.mo.mal.structures.Subscription;
import org.ccsds.moims.mo.mal.structures.URI;

/**
 * The interaction map is responsible for maintaining the information pertaining
 * to PubSub interactions for a MAL instance.
 */
public class InteractionPubSubMap {

    private final Map<String, MALPublishInteractionListener> publisherMap = new HashMap<>();
    private final Map<StringPair, Subscriber> notifyMap = new HashMap<>();

    /**
     * A subscription of a consumer.
     *
     * @param uri The URI of the consumer.
     * @param broker The URI of the broker that it subscribed to.
     * @param listener The listener to call.
     * @param selectedKeys The selectedKeys, so that the consumer can interpret
     * a trimmed NOTIFY key value list (see CCSDS 521.0-B-3, 3.6.6.5). Null if
     * trimming was not enabled.
     */
    record Subscriber(String uri, URI broker, MALInteractionListener listener, IdentifierList selectedKeys) {
    }

    /**
     * Registers a publish listener.
     *
     * @param uriFrom Publisher URI.
     * @param listener The MAL publish interaction listener.
     */
    public void registerPublishListener(final String uriFrom, final MALPublishInteractionListener listener) {
        synchronized (publisherMap) {
            publisherMap.put(uriFrom, listener);
            MALContextFactoryImpl.LOGGER.log(Level.FINE, "Adding publisher: {0}", uriFrom);
        }
    }

    /**
     * Returns the PUBSUB listener for the given uri.
     *
     * @param uri The uri.
     * @return The PUBSUB listener.
     */
    public MALPublishInteractionListener getPublishListener(final Identifier uri) {
        MALPublishInteractionListener list;

        synchronized (publisherMap) {
            list = publisherMap.get(uri.getValue());
        }

        if (list != null) {
            MALContextFactoryImpl.LOGGER.log(Level.FINE, "Getting publisher: {0}", uri.getValue());
        }

        return list;
    }

    /**
     * Logs all publish listeners.
     */
    public void listPublishListeners() {
        StringBuilder str = new StringBuilder();
        str.append("listPublishListeners()\n");

        synchronized (publisherMap) {
            str.append("Starting dump of publisher map\n");

            for (String e : publisherMap.keySet()) {
                str.append("  >> ").append(e).append("\n");
            }
        }
        synchronized (notifyMap) {
            str.append("Starting dump of notify map\n");

            for (StringPair e : notifyMap.keySet()) {
                str.append("  >> ").append(e).append("\n");
            }
        }

        MALContextFactoryImpl.LOGGER.info(str.toString());
    }

    /**
     * Returns the MAL publish interaction listener and removes it from the
     * publisher list.
     *
     * @param uri The MAL publish interaction listener URI.
     * @return The MAL publish interaction listener.
     */
    public MALPublishInteractionListener getPublishListenerAndRemove(final URI uri) {
        final String id = uri.getValue();
        MALPublishInteractionListener list;

        synchronized (publisherMap) {
            list = publisherMap.remove(id);
        }

        if (list != null) {
            MALContextFactoryImpl.LOGGER.log(Level.FINE, "Removing publisher: {0}", id);
        }

        return list;
    }

    /**
     * Registers a notify listener.
     *
     * @param uri The URI.
     * @param broker The URI of the broker that the consumer subscribes to.
     * @param subscription The subscription.
     * @param list The MAL interaction listeners.
     */
    public void registerNotifyListener(final String uri, final URI broker,
            final Subscription subscription, final MALInteractionListener list) {
        final String subId = subscription.getSubscriptionId().getValue();
        final StringPair id = new StringPair(uri, subId);

        synchronized (notifyMap) {
            notifyMap.put(id, new Subscriber(uri, broker, list, subscription.getSelectedKeys()));
            MALContextFactoryImpl.LOGGER.log(Level.FINE,
                    "PubSubMap({0}), adding notify handler: {1} : {2} : {3}",
                    new Object[]{this, uri, subId, list}
            );
        }
    }

    /**
     * Returns the subscriber for the given uri and subscription.
     *
     * @param uri The URI.
     * @param subscription The subscription id.
     * @return The subscriber, or null if there is none.
     */
    Subscriber getSubscriber(final Identifier uri, final Identifier subscription) {
        final StringPair id = new StringPair(uri.getValue(), subscription.getValue());
        final Subscriber subscriber;

        synchronized (notifyMap) {
            subscriber = notifyMap.get(id);
        }

        MALContextFactoryImpl.LOGGER.log(Level.FINE,
                "PubSubMap({0}), looked for notify handler: {1} : {2}, found: {3}",
                new Object[]{this, uri, subscription, subscriber != null}
        );
        return subscriber;
    }

    /**
     * Returns whether a consumer has subscriptions.
     *
     * @param uri The URI of the consumer.
     * @return True if the consumer has at least one subscription.
     */
    boolean hasSubscribers(final String uri) {
        synchronized (notifyMap) {
            for (Subscriber subscriber : notifyMap.values()) {
                if (subscriber.uri().equals(uri)) {
                    return true;
                }
            }
        }

        return false;
    }

    /**
     * Removes the subscriptions of a consumer to some brokers.
     *
     * @param uri The URI of the consumer.
     * @param ofBroker Selects the brokers, by their URI.
     * @return The listeners of the removed subscriptions.
     */
    List<MALInteractionListener> removeSubscribers(final String uri, final Predicate<URI> ofBroker) {
        final List<MALInteractionListener> removed = new ArrayList<>();

        synchronized (notifyMap) {
            notifyMap.values().removeIf(subscriber -> {
                final boolean remove = subscriber.uri().equals(uri) && ofBroker.test(subscriber.broker());
                if (remove) {
                    removed.add(subscriber.listener());
                }
                return remove;
            });
        }

        MALContextFactoryImpl.LOGGER.log(Level.FINE,
                "PubSubMap({0}), removed {1} notify handlers: {2} : *",
                new Object[]{this, removed.size(), uri});
        return removed;
    }

    /**
     * Removes the notified listeners.
     *
     * @param uri The URI.
     * @param unsubscriptions Notified listeners to unsubscribe.
     */
    public void deregisterNotifyListener(final String uri, final IdentifierList unsubscriptions) {
        synchronized (notifyMap) {
            for (Identifier unsubscription : unsubscriptions) {
                final String unsubId = unsubscription.getValue();
                final StringPair id = new StringPair(uri, unsubId);

                if (notifyMap.containsKey(id)) {
                    MALContextFactoryImpl.LOGGER.log(Level.FINE,
                            "PubSubMap({0}), removing notify handler: {1} : {2}",
                            new Object[]{this, uri, unsubId}
                    );
                    notifyMap.remove(id);
                }
            }
        }
    }
}
