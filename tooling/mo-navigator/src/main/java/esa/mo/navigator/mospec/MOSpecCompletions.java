/* ----------------------------------------------------------------------------
 * Copyright (C) 2027      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : ESA MO Navigator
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
package esa.mo.navigator.mospec;

import org.fife.ui.autocomplete.BasicCompletion;
import org.fife.ui.autocomplete.CompletionProvider;
import org.fife.ui.autocomplete.DefaultCompletionProvider;
import org.fife.ui.autocomplete.ShorthandCompletion;

/**
 * The auto-completion of the MOSpec editor: the keywords, the common data types and errors,
 * and templates of the larger declarations.
 * <p>
 * The completion only compares the text before the caret with this list: it does not know
 * what is valid at that place.
 */
public final class MOSpecCompletions {

    private static final String[] WORDS = {
        // Keywords
        "abstract", "activityUsage", "archiveUsage", "area", "attribute", "capability",
        "diagram", "doc", "extended", "extends", "fundamental", "related", "replayable",
        "source", "specification", "throws",
        // Data types
        "String", "Identifier", "UInteger", "Long",
        "List<String>", "List<Identifier>", "List<UInteger>", "List<Long>",
        // Errors
        "MAL::Unknown"
    };

    static final String SERVICE_1 = """
            /**
             * The MyService service provides <what-it-provides>.
             * <description-of-the-service-second-line>
             **/
            service MyService [1] {

            	capability [1] {

            	}
            }
            """;

    static final String SERVICE_2 = """
            /**
             * The MyService service provides <what-it-provides>.
             * <description-of-the-service-second-line>
             **/
            service MyService [1] {

            	capability [1] {

            	}

            	capability [2] {

            	}
            }
            """;

    static final String SEND = """
            /**
            		 * The myOperation operation allows a consumer to <what-it-does>.
            		 *
            		 * @sendparam field1: The field1 field shall hold <what-it-contains>.
            		 **/
            		send myOperation [1] (Long field1)
            """;

    static final String SUBMIT = """
            /**
            		 * The myOperation operation allows a consumer to <what-it-does>.
            		 *
            		 * @submitparam field1: The field1 field shall hold <what-it-contains>.
            		 * @submitparam field2: The field2 field shall hold <what-it-contains>.
            		 * @error MAL::Unknown: The field1 is unknown to the provider.
            		 * @errorinfo MAL::Unknown: The extra information shall hold <what-it-contains>.
            		 **/
            		submit myOperation [1] (Long field1, Identifier? field2)
            			throws MAL::Unknown: List<UInteger>
            """;

    static final String REQUEST = """
            /**
            		 * The myOperation operation allows a consumer to <what-it-does>.
            		 *
            		 * @requestparam field1: The field1 field shall hold <what-it-contains>.
            		 * @responseparam field2: The field2 field shall hold <what-it-contains>.
            		 * @error MAL::Unknown: The field1 is unknown to the provider.
            		 * @errorinfo MAL::Unknown: The extra information shall hold <what-it-contains>.
            		 **/
            		request myOperation [1] (List<Identifier> field1)
            			-> (List<Long>? field2)
            			throws MAL::Unknown: List<UInteger>
            """;

    static final String INVOKE = """
            /**
            		 * The myOperation operation allows a consumer to <what-it-does>.
            		 *
            		 * @invokeparam field1: The field1 field shall hold <what-it-contains>.
            		 * @ackparam field2: The field2 field shall hold <what-it-contains>.
            		 * @responseparam field3: The field3 field shall hold <what-it-contains>.
            		 * @error MAL::Unknown: The field1 is unknown to the provider.
            		 * @errorinfo MAL::Unknown: The extra information shall hold <what-it-contains>.
            		 **/
            		invoke myOperation [1] (Long field1)
            			-> (Long? field2)
            			-> (List<Long>? field3)
            			throws MAL::Unknown: List<UInteger>
            """;

    static final String PROGRESS = """
            /**
            		 * The myOperation operation allows a consumer to <what-it-does>.
            		 *
            		 * @progressparam field1: The field1 field shall hold <what-it-contains>.
            		 * @ackparam field2: The field2 field shall hold <what-it-contains>.
            		 * @updateparam field3: The field3 field shall hold <what-it-contains>.
            		 * @responseparam field4: The field4 field shall hold <what-it-contains>.
            		 * @error MAL::Unknown: The field1 is unknown to the provider.
            		 * @errorinfo MAL::Unknown: The extra information shall hold <what-it-contains>.
            		 **/
            		progress myOperation [1] (Long field1)
            			-> (Long? field2)
            			-> (Long? field3)*
            			-> (List<Long>? field4)
            			throws MAL::Unknown: List<UInteger>
            """;

    static final String PUBSUB_1 = """
            /**
            		 * The myOperation operation allows a consumer to receive <what-it-receives>.
            		 *
            		 * @subscriptionkeysparam key1: The key1 key shall hold <what-it-contains>.
            		 * @publishparam field1: The field1 field shall hold <what-it-contains>.
            		 **/
            		pubsub myOperation [1] (Identifier key1)
            			-> (Long? field1)
            """;

    static final String PUBSUB_2 = """
            /**
            		 * The myOperation operation allows a consumer to receive <what-it-receives>.
            		 *
            		 * @subscriptionkeysparam key1: The key1 key shall hold <what-it-contains>.
            		 * @publishparam field1: The field1 field shall hold <what-it-contains>.
            		 * @publishparam field2: The field2 field shall hold <what-it-contains>.
            		 **/
            		pubsub myOperation [1] (Identifier key1)
            			-> (Long? field1, List<Identifier>? field2)
            """;

    static final String COMPOSITE = """
            /// The MyComposite structure holds <what-it-holds>.
            composite MyComposite [1] extends Composite {
            	/// The name of the parameter.
            	Identifier name
            	/// The type of the parameter.
            	String? type
            }
            """;

    static final String ENUMERATION = """
            /// The MyEnumeration enumeration holds <what-it-holds>.
            enumeration MyEnumeration [2] {
            	/// <what-it-means>
            	FIRST [1]
            	/// <what-it-means>
            	SECOND [2]
            }
            """;

    static final String ERROR = """
            /// The error is returned when <what-it-reports>.
            error "My Error" [1]
            """;

    static final String OBJECT = """
            /// The MyObject object holds <what-it-holds>.
            			object MyObject [1] (Identifier) {
            				/// The related link shall hold <what-it-contains>.
            				related -
            				/// The source link shall hold <what-it-contains>.
            				source -
            			}
            """;

    static final String EVENT = """
            /// The MyEvent event is published when <what-it-reports>.
            			event MyEvent [2] (Identifier) {
            				/// The related link shall hold <what-it-contains>.
            				related -
            				/// The source link shall hold <what-it-contains>.
            				source -
            			}
            """;

    static final String COM = """
            com {

            		/// The objects of the service hold <what-it-holds>.
            		objects {

            			/// The MyObject object holds <what-it-holds>.
            			object MyObject [1] (Identifier) {
            				/// The related link shall hold <what-it-contains>.
            				related -
            				/// The source link shall hold <what-it-contains>.
            				source -
            			}
            		}

            		/// The events of the service report <what-it-reports>.
            		events {

            			/// The MyEvent event is published when <what-it-reports>.
            			event MyEvent [2] (Identifier) {
            				/// The related link shall hold <what-it-contains>.
            				related -
            				/// The source link shall hold <what-it-contains>.
            				source -
            			}
            		}

            		/// The COM Archive should be used to store <what-it-contains>.
            		archiveUsage
            	}
            """;

    private MOSpecCompletions() {
    }

    /**
     * Creates the provider of the completions.
     *
     * @return the provider, for the auto-completion of an editor.
     */
    public static CompletionProvider createProvider() {
        DefaultCompletionProvider provider = new DefaultCompletionProvider();

        for (String word : WORDS) {
            provider.addCompletion(new BasicCompletion(provider, word));
        }

        addTemplate(provider, "service", SERVICE_1, "Capabilities: 1");
        addTemplate(provider, "service", SERVICE_2, "Capabilities: 2");
        addTemplate(provider, "send", SEND, "Fields: 1");
        addTemplate(provider, "submit", SUBMIT, "Fields: 2");
        addTemplate(provider, "request", REQUEST, "Fields request: 1 - Fields response: 1");
        addTemplate(provider, "invoke", INVOKE, "Fields: 1 in each message");
        addTemplate(provider, "progress", PROGRESS, "Fields: 1 in each message");
        addTemplate(provider, "pubsub", PUBSUB_1, "Fields: 1");
        addTemplate(provider, "pubsub", PUBSUB_2, "Fields: 2");
        addTemplate(provider, "composite", COMPOSITE, "Fields: 2");
        addTemplate(provider, "enumeration", ENUMERATION, "Values: 2");
        addTemplate(provider, "error", ERROR, "Error of an area");
        addTemplate(provider, "com", COM, "COM objects and events (only schema v001)");
        addTemplate(provider, "object", OBJECT, "COM object");
        addTemplate(provider, "event", EVENT, "COM event");
        return provider;
    }

    private static void addTemplate(DefaultCompletionProvider provider, String word,
            String template, String description) {
        provider.addCompletion(new ShorthandCompletion(provider, word, template,
                "Template - " + description));
    }
}
