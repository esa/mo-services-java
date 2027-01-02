ESA CCSDS MO services - Release Notes
========================

These Release Notes include a short summary of the updates done for each version.
The different versions and respective updates are the following:

### Version 16.0 (not yet released)
* Requires Java 21 (previously Java 8)
* Replaces the transport layer with transport chains and removes the transport-generic library
* Replaces the transport base classes with a single ChainTransport assembled from a binding per protocol (the transport factories, their properties and the wire format are unchanged)
* Removes Transport, TCPIPTransport, RMITransport, ZMTPTransport, HTTPTransport, SPPBaseTransport, FileTransport, TCPIPEndpoint, ZMTPEndpoint and SPPEndpoint (a custom transport now supplies a TransportBinding)
* Adds priority scheduling of outgoing messages, so that bulk traffic no longer delays urgent messages
* Adds optional ordering and guaranteed delivery of messages (off by default, and both ends must enable them)
* Adds optional compression to the TCP/IP transport (deflate) and to the HTTP transport (gzip)
* Adds an optional maximum size of the messages that the transports receive (maxmessagebytes), counted after decompression
* Adds optional sniffing of the messages and frames that the transports send and receive
* Adds experimental support in the SPP transport for the secondary header of the CCSDS 524.1-W-2 draft, which carries the MAL header supplements
* Fixes the SPP transport decoding received bodies from the start of the packet and never reassembling segmented messages
* Fixes the ZMTP transport failing to start when its randomly chosen port was in use
* Fixes request and reply over the Jetty HTTP server and client, and removes the jetty-continuation dependency
* Fixes the Jetty HTTP client failing on replies of more than 2 MB
* Bumps Jetty to 12.1.16 in transport-http, because Jetty 9.4 is no longer maintained
* Bumps the other libraries and the Maven plugins, which were held back by Java 8: for example, transport-zmtp now uses JeroMQ 0.6.0, and transport-http uses Jakarta Mail instead of javax.mail
* The editor of the MO Navigator uses MOSpec instead of MOSDL: it converts all the specifications, including COM, requirements and diagrams, and it does not need JAXB and the MOSDL library any more
* Fixes the MOSpec importer for an operation that has the same error several times: each error keeps its own description
* Removes the 10 ms delay after each HTTP request
* Rebuilds the file transport and returns it to the build (its line encoding is removed)
* Fixes a supplement written for one message changing the other messages of the same endpoint
* Fixes a peer's newer connection being dropped when its older connection closes
* Removes the compiler warnings of the main build (COMService is no longer deprecated)
* Moves the transport tests to the new transport testbed, which can inject link faults (lost, duplicated and reordered frames, link outages)
* Adds the subscription keys to MALPubSubOperation, so that a consumer can discover the name and type of each key (its constructors take the keys after the PUB-SUB fields, and the generated ServiceInfo no longer holds private key-name constants)
* Fixes the broker losing the updates of all the subscribers when a subscription filter has a value of another type than the key
* Fixes the broker losing the updates of all the subscribers when a subscription selects an unknown key (that subscriber now gets NULL for the key)
* Fixes the broker not returning the INCORRECT_STATE error to a provider that publishes without registering
* Fixes the broker keeping the registration of a provider that deregistered; the deregistration is handled after the updates that the provider published before it
* Reserves the memory for a received message as its data arrives, not for the length that the sender declares (TCP/IP and HTTP transports, the draft header of the SPP transport, and the Strings and Blobs of the binary encodings)
* Refuses to decode a heterogeneous list with more than 1 million entries, as already done for the homogeneous lists
* Limits the caches of parsed URIs, which grew with each new address in the received messages
* Limits the memory that a transport keeps for the peers that it was connected to, which grew with each new peer
* Fixes the connection of a peer that disconnects right after its first message staying in memory, and the peer not being reported as lost
* Sends the replies, and the updates of a subscription, over the TCP/IP connection that the request or the subscription arrived on
* The broker of a provider accepts updates only from that provider, and a shared broker tells the publishers apart by their TCP/IP connection: before, a peer could publish as another provider, or break its registration, by stating its address (providers that publish on the same broker need one created with the MALBrokerManager, not the broker of another provider)
* A consumer accepts the updates of a subscription only from its broker, over the TCP/IP connection that the consumer opened to it: before, a peer could send forged updates, or end the subscriptions of a consumer with a forged error (a broker of an older version that sends its updates over another connection is ignored)
* Starts the interactions with a peer only over a TCP/IP connection to its address, and no longer over a connection that the peer opened: a peer that is called must accept connections
* Fixes the transport bridge, which did not forward any message since version 10.1: it forwards the messages of all services if both transports use the same encoding, returns an error to the sender of a message that it cannot forward, and can be used from Java (TransportBridge)
* Writes each reply over HTTP to the response of its own request, also when several requests have the same transaction identifier
* Fixes a request over HTTP to an unknown endpoint, or in an unknown encoding, which could wait for its timeout instead of getting the error
* Fixes a provider whose handler replies without calling getOperation() first, whose replies were not sent
* Fixes the split binary encoding decoding wrong Booleans and NULLs in messages with more than about 524,000 Booleans and nullable fields
* Fixes the TCP/IP transport not decoding messages of 256 MB or more, nor negative or large Integers in the header supplements
* Fixes the XML encoding cutting texts with special characters (such as & and <), and long texts and Blobs
* Fixes the interaction timeout, which never reached asynchronous consumers and PUB-SUB registrations (it now counts how long the provider is silent, and is still off by default)
* Fixes a consumer waiting forever when it calls an operation inside a callback (the callbacks of different interactions can now run at the same time)
* Fixes an HTTP consumer waiting forever when the provider breaks the connection, or returns an HTTP error, instead of replying
* Fixes the HTTP transport sending a request twice when the provider closes the connection without an answer
* Fixes the threads that each failed HTTP request left behind with the Jetty client
* Fixes the Jetty HTTP client waiting for each reply before it sends the next request, so that requests failed when a reply took longer than the timeout
* Fixes the HTTP transport keeping the Java process running after it was closed
* Fixes the HTTP transport losing the replies that are still in the queue when a provider closes
* Fixes the HTTP transport not starting when the random port that it picks is in use
* Fixes the interactions that stayed in memory when their first message could not be sent
* Fixes the XML encoding of the fields that can be NULL: a UOctet, Duration or Time could not be read, and a FineTime was written as a number instead of a date (versions before 16.0 cannot read the date)
* Fixes the XML encoding changing URIs that contain % or +, and cutting Durations to milliseconds
* Fixes the String encoding damaging long texts with non-ASCII characters
* Fixes HTTPS, which did not work with the default client: it only used TLS 1.0, a version that Java refuses today
* Fixes the keystore file that each HTTPS request left open
* Fixes the connection that each HTTPS request left open for some seconds in the binding modes NoResponse and NoEncoding
* Fixes the XML encoding refusing messages with more than 100,000 characters such as & and < on Java 24 and later
* Logs a received message that cannot be read in one line, with its sender, operation and field: before, it was up to 112 lines (the stack trace is now logged at the level FINE)
* The MPD services deliver files only into the directory of the new property esa.mo.services.mpd.delivery.directory and its subdirectories, and deliver no files without it: before, a consumer could select any directory of the provider
* Fixes the file delivery of the MPD services reporting a success when the file was not written, and replaces a file that already exists

### Version 15.1 (21 November 2026)
* Adds a deserialization filter to the RMI transport's client-side lookup, closing a CWE-502 vector from an attacker-controlled From URI
* Removes the unsafe object serialization helpers from HelperAttributes
* Selects the body decoder from the encoding identifier in the message header
* Returns a refused message's error from the broker it was sent to, fixing a hung publisher or subscriber
* Fixes createMALconsumer to use the given authentication id and local name, and to select ASSURED QoS when offered
* Fixes the TCP/IP fixed-binary decoder to read complete values and accept its own headers
* Returns the type short form for byte and short in getTypeShortForm
* Imports the types used by the generated Java classes
* Updates the MC Alert service to the specification and drops its unused interval fields
* Bumps Jetty to 9.4.58 in transport-http

### Version 15.0 (27 September 2026)
* Replaces the three old API generators (generator-interfaces, generator-java and generator-docs) with the api-generator-lib, which the Maven plugin now calls directly
* Removes the api-generator-maven-plugin options packageBindings, generateStructures, generateCOM, extraProperties and xsdRefDirectory
* Consumer stubs throw the errors declared by the operation as their own exception classes, plus MALStandardError and MALException, instead of MALInteractionException with an error code
* Provider handlers throw only the errors declared by the operation, or MALException, instead of MALInteractionException
* Makes MOErrorException abstract, and adds MALStandardError (parent of the MAL standard errors) and UndefinedError (for an error number that no specification defines)
* Removes deprecated methods
* Fixes the Action service sending the SUBMIT acknowledgement twice

### Version 14.2 (28 August 2026)
* Adds the api-generator-lib, which will replace the three existing generators at v15.0
* Fixes the TCP/IP transport handing back closed sockets from the client pool
* Skips the address lookup for PUBLISH error messages (fixes #9)
* Drops the subscriptions of a consumer as soon as it disconnects
* Extracts the endpoint registry and the URI addressing scheme out of Transport
* Multiple fixes to the HTTP transport and re-enables the MAL testbed over HTTP
* Encodes the Blob length as 64-bit so that Blobs above 2 GB work
* Creates the Elements of an Area on demand instead of holding one of each (Java optimized)
* Adds the JDK 25 build and testbed jobs

### Version 14.1 (18 July 2026)
* Vendors the W3C XML Schema files instead of downloading them at build time (removes the build's dependency on network access to w3.org)
* Fixes a race condition and silent failures in the LazyMessageBody decoding
* Restores the log-and-continue handling of NotFoundException during decoding
* No longer reports empty message bodies as failed decodes
* Loads the consumer.properties file only once per JVM

### Version 14.0 (04 July 2026)
* Removes the setters from the auto-generated classes
* Removes deprecated methods
* Adds the partial Monitor & Control service implementations (Action, Alert, and Packet) and respective testbed
* Adds feature to allow Enumeration types to be used as PUB-SUB subscription keys
* Adds typed Subscription Key accessors for PUB-SUB on the consumer side
* Surfaces the MO exceptions directly on the provider Handler interfaces
* Carries the operation and field comments into the runtime metadata (enables MCP servers to be easily plugged in)
* Multiple improvements and cleanup to the api-generator
* Adds a GitHub workflow to generate the .docx files from the XML service specifications
* Fixes the PUB-SUB broker bug that dropped subscriptions on a partial deregister
* Updates the MPS spec with the final version from 26/08/2025

### Version 12.3 (27 August 2025)
* Updates the MPS spec with the final version from 26/08/2025

### Version 12.2 (07 August 2025)
* Removes the pipeline tests for Java 8
* Adds the new Encoding tests and integrated them with the GitHub pipeline
* Improves the log message of the MO Errors when they are returned by a provider
* Adds the first project skeleton for the M&C v2
* Bug Fix: the INVOKE and PROGRESS interaction patterns were not returning correctly the ACK message on async calls
* Updates the MPS spec with the final version

### Version 12.1 (29 May 2025)
* Removes JMS and ActiveMQ transports
* Refactors HelperTime
* Adds the MC Testbed initial code skeleton

### Version 12.0 (08 May 2025)
* Fixes the Enumerations: Removal of the "ordinal" number
* Simplifies the api-generator

### Version 11.3 (16 April 2025)
* Updates the yml files to use 'temurin' instead of 'adopt'
* Improvements to the API and Word generator
* Simplification of the pom variables
* Multiple updates to the MPD specs and respective testbed
* Updates the MPS spec with the latest round of RID updates
* Updates the M&C spec with the latest changes
* Adds jetty to the http transport implementation

### Version 11.2 (23 January 2025)
* Fixes the MAL Broker bug that did not allow multiple PUB-SUB operations within the same service
* MPD specification - Updates to include many of the RIDs found during implementation
* Word API Generator: Supports the new "Requirements" section on operations. These are obtained from the XML file of the specs
* Word API Generator: Supports the new "Type Signature" section on operations
* Updated the Hybrid XSD to be closer to the latest version. Also, testbed XML specs had to be updated for compliance to the Hybrid XSD
* Adds more tests to the MPD Testbed

### Version 11.1 (05 December 2024)
* Adds dedicated yaml workflows for testing the MAL with tcpip, http, and zmtp
* Merges the xml-jaxb project into the generator-interfaces project
* Improves the Enumerations auto-generated code
* Simplifies the parent POM file
* Improvements to the MPD services boilerplate code and also the simple-mo-provider and simple-mo-consumer

### Version 11.0 (13 June 2024)
* Updates all the API artifactIds to include the area number and area version
* Replaces the auto-generated getShortForm() and getTypeShortForm(), with getTypeId()
* Adds a simple Directory service implementation
* Adds the boilerplate code for the MPD services
* Adds a Simple MO Provider project and a Simple MO Consumer project

### Version 10.1 (17 May 2024)
* Updates all the xml files for their respective latest updates
* The yaml workflows for building the project and running the testbeds are now operational for: Java 8, 11, 17
* Simplifies and optimizes parts of the code in the Transport and in the API generation process
* Adds the HTTP project
* The HTTP and the ZMTP projects are now passing the testbed

### Version 10.0 (16 November 2023)
* Full alignment of the MAL API and MAL Impl to the MAL Standard book version 521.0-B-3
* Adds more tests to the MAL Testbed project
* Removal of unused classes and refactoring old code
* Adds yaml workflows for building the project and running the testbeds for different LTS Java versions (8, 11, 17, 21)
* Improves the Interface between the MAL and the Encoders/Decoders. Now, it passes the name, nullability and type for the field to be encoded/decoded

### Version 9 (02 February 2023)
* This release is a hybrid between the old and the new MAL (top API layer -> new MAL; low Transport layer -> old MAL)
* Fixes the MAL testbed for the new MAL updates
* Lowers memory footprint
* Removes the generation of the Type Factories from the APIs. Introduces new MALElementsRegistry class as a replacement.
* Adds first iteration of the MO Navigator project
* MAL Broker updated to follow the new MAL PUB-SUB
* Removes the Generic Encoding project (merged into the MAL API)

### Version 8 (January 2021)
* Merged multiple repos into a single one
* Increased the Java supported version from 1.6 to 1.8 (Java 8 has Long Term Support until 2030)
* Improvements in the TCP/IP implementation
* Updated the Common API to follow the latest version of the MO Standards
* Added the ZMTP implementation which has passed interoperability tests
* Improved Generic Transport to support execution of the software with Java 9

### Version 7 (December 2017)
* The APIs now include the xml file as a resource (will enable the provision of the XML via the Directory service)
* Increased the Java supported version from 1.5 to 1.6
* Added the latest version of the TCP/IP transport and Binary encoding implementations
* Added the latest version of the ZMTP
* Optimizations on the MAL level for efficiency

### Version 6 (January 2017)
* Untracked
