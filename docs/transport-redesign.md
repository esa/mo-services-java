Transport Layer Redesign
========================

Status: draft / working design. Target: v16.0 (a deliberately breaking major
change at the Java level). This document is the agreed design reference and is
expected to evolve; open questions are tracked at the end.

Goals
-----

* Replace the inheritance-based `transport-generic` framework with a clear,
  composable, multi-threaded processing chain.
* Make the two flows explicit and independently readable: the **downward**
  (send) flow and the **upward** (receive) flow.
* Turn the MAL quality-of-service hooks, which are carried on the wire but never
  enforced today, into real, optional, composable behaviour.
* Let a transport declare what it already provides so the MAL never does the
  same work twice.
* Allow a feature to be selected per service.
* Add first-class message priority.
* Build in observation points (sniffing now, auditing later) between every step.
* Leave room for smart encodings, live audio/video, large-file transfer and a
  future DTN transport, without implementing them now.

Non-goals (this redesign)
-------------------------

* No DTN implementation. The design must be DTN-aware (a DTN transport can be
  added later); the Bundle Protocol itself is out of scope.
* No audio/video codecs or smart-encoding algorithms. The design must *enable*
  them; it does not deliver them.
* No change to the MAL wire format.

Hard constraints
----------------

The MAL standard freezes three things, which this redesign must not change:

* the **MAL Types**,
* the **Interaction Patterns**, and
* the **MAL Message Header**.

Everything on the wire stays MO/MAL-compliant, so interoperability with other
MAL implementations is preserved. The Java interfaces are **not** standardised
(the MAL Java binding standard was deprecated precisely to free the code), so
the Java SPI, module layout and class structure may be redesigned freely. New
per-message information (e.g. priority) must ride in existing header
extensibility (`Supplements`), never in a new header field.

The problem with what exists today
----------------------------------

* **Inheritance, not composition.** `esa.mo.mal.transport.gen.Transport<I, O>`
  is an abstract base that every transport (`transport-rmi`, `-tcpip`, `-http`,
  `-spp`, `-zmtp`) extends. Behaviour is bolted on by overriding; there is no way
  to compose independent concerns (encode, encrypt, compress, audit) cleanly.
* **No chain.** The send and receive paths are inline procedural code with a
  single encode/decode step and no defined insertion points. Adding a concern
  means editing the flow. This is the "spaghetti".
* **QoS is inert.** The only `QoSLevel` logic in any transport is
  `isSupportedQoSLevel()` returning "BESTEFFORT only". No code acts on ASSURED /
  QUEUED / TIMELY. The header carries the level across the wire and nothing
  honours it.
* **`MALTransportFactory` and the base `Transport` class disappear** in the new
  design; they force inheritance and are not worth preserving.

Target architecture
--------------------

### The chain

A message flows through an ordered list of **stages**. Each stage does one
concern and is independently testable. The chain is built once per channel from
the active feature policy and the transport's declared capabilities.

```
DOWNWARD (send): MAL message ───────────────────────────────► wire
  [ priority ] → [ encode ] → [ compress? ] → [ encrypt? ] →
  [ reliability/ordering? ] → [ segment? ] → [ transport.write ]

UPWARD (receive): wire ───────────────────────────────► MAL message
  [ transport.read ] → [ reassemble? ] → [ decrypt? ] →
  [ decompress? ] → [ decode ] → [ deliver (ordered?) ]
```

Every arrow is a potential **tap point** (see Observation). Stages marked `?`
are optional and present only when the feature is enabled *and* not already
provided by the transport.

### Stage SPI (shape, not final signatures)

* A transport is no longer a subclass; it is a small set of composed
  interfaces. At minimum: a **`LinkDriver`** (the per-protocol provider that
  declares capabilities and opens links) producing **`Link`s** (one ordered byte
  pipe to a peer), plus the stages composed above them. Concrete signatures are
  in the SPI section below.
* A **stage** transforms a message on the way down and reverses it on the way
  up. Downward and upward are explicit (two methods, or two paired interfaces)
  so the code reads in both directions.
* Stages are **stateless by default** — which is what lets different messages
  run on different threads. A stage that needs cross-message context declares a
  **concurrency class** the scheduler respects:
  * **STATELESS** — parallel across messages (the default: encode, per-message
    encryption, message encoding).
  * **SHARED-READ-ONLY** — uses immutable shared context (e.g. a compression
    dictionary); still fully parallel.
  * **CHANNEL-SERIAL** — holds mutable per-channel state (e.g. a streaming
    compressor, or the sequence gate); serialized in order within a channel,
    parallel across channels.

### Capability model

Each transport advertises a capability set, e.g. `RELIABLE`, `ORDERED`,
`FLOW_CONTROLLED`, `SEGMENTS`. When the chain is built:

* if the transport already provides a capability, the corresponding MAL stage is
  **omitted** — TCP is reliable and ordered, so the MAL adds neither;
* if a user enables a feature the transport already provides, the MAL **ignores
  it** rather than doing the work twice;
* if the transport lacks it (e.g. SPP is not reliable, regardless of which SPP
  implementation flies), the MAL **inserts** the stage.

Capabilities are **static per transport type**: each transport declares a fixed
capability set, resolved at chain-build time. Per-connection negotiation is a
future idea (see Future ideas), not built now; because resolution happens at
chain-build time, it can be added later without reworking the stage SPI.

### Feature policy

Feature selection is a **local policy that decides which stages exist** on a
channel and how they are configured, so the only question is *at what scope* a
feature is set. The policy is **layered, resolved coarse → fine**:

```
transport default  →  per-service override  →  (later) per-operation override
```

* **Transport default** — enable a feature for the **whole transport**; every
  channel on it inherits the setting. This is the common case ("make this link
  reliable") and the primary knob.
* **Per-service override** — a service may opt out of, or tune, a feature the
  transport default enabled (or enable one the default did not).
* **Per-operation** — a finer override is a later extension that does not change
  the mechanism.

**Status: deferred** (decided 2026-12-10). In 16.0 every setting applies to
a whole transport. A per-service override can be added later without an API
change: the receivers already deliver messages that carry no ordering or
reliability fields (`OrderingStage`, `Reliability`), so a sender can decide per
service, and only new properties and internal changes are needed. The egress
limits and sniffing stay per connection, which services share.

The capability model still applies on top of whatever the policy selects: a stage
the transport already provides is **omitted** regardless of scope (so enabling
reliability transport-wide is a no-op over a `RELIABLE` link and an inserted
stage over an unreliable one). Because the selectors are local (and `QoSLevel` is
already a per-message header field), none of this needs a wire change.

### Multi-threading and ordered egress

The chain is multi-threaded: two messages can occupy different stages on
different CPU cores at the same time. Two separate questions must not be
confused: **the chain itself must not reorder** what it is given (parallel
workers finish out of order, so this needs explicit work), and **end-to-end
ordering across a link that reorders** is a feature, carried by `orderSeq` (see
Ordering).

**The chain introduces no reordering of its own.** Messages are sequenced
between serialisation points:

* A message takes a **sequence number on entry** (`send` / `inbound`).
* Each `CHANNEL_SERIAL` stage is fronted by a reorder gate that feeds it one
  message at a time in sequence order, and **re-sequences whatever the stage
  emits**. A stage that holds, reorders or reassembles (the `OrderingStage`,
  reliability, segmentation) therefore defines the order downstream, and
  STATELESS / SHARED_READ_ONLY stages between gates run fully parallel.
* The two **terminals are gates too**: egress submits to the priority queue in
  sequence order, and delivery hands to the MAL in sequence order.
* A message **dropped or failed** by a non-serial stage is explicitly *skipped*
  at the next gate (and returns its egress slot), so a gap never stalls the
  chain or leaks capacity.

So within one priority the wire keeps send order, and across priorities the
egress lets the higher one overtake (next section) — no single global FIFO.

**Threads per channel.** Stage work runs on the caller's thread, or on a shared
worker pool when configured. Each channel additionally owns exactly two
dedicated threads: the **egress writer** (the only caller of `link.send`) and the
**delivery thread** (the only caller of MAL delivery). Neither a slow link nor
slow consumer code ever runs on a shared worker or under a framework lock. The
delivery thread is not an optimisation: a consumer that sends a reply from
inside its delivery callback while the egress is full would otherwise block a
shared worker, and with enough of them blocked the work that frees egress slots
can no longer run — a deadlock.

**Emission rules** (enforced, so violations fail loudly rather than corrupt
ordering): a non-serial stage forwards at most one frame per message, during
the call — none means a drop. A `CHANNEL_SERIAL` stage may emit any number of
frames on the way up, including later; on the way down it emits at most one per
message, since each outbound message holds one egress slot. Down-path batching
and segmentation need additional slot accounting and are a later extension.

### SPI (concrete interfaces)

The interfaces live in **api-mal** (new sub-package
`org.ccsds.moims.mo.mal.transport.chain`). The chain builder, the thread pool and
ordered egress live in **mal-impl** and are not part of the SPI. The MAL-facing
boundary (`MALEndpoint` / `MALMessage`) is unchanged: mal-impl presents a
`MALEndpoint` facade on top of a chain, so the wire and the conformance contract
stay intact.

Three core interfaces — `LinkDriver` (bottom, per protocol), `Link` (one ordered
byte pipe to a peer) and `Stage` (a composable transform) — plus the `Exchange`
carrier and the capability/concurrency value types.

```java
// ── The in-flight unit. One per message; flows DOWN on send, UP on receive. ──
public interface Exchange {
    MALMessageHeader header();          // frozen MAL header; only supplements are mutable
    void            setHeader(MALMessageHeader h);   // decode stage attaches it on the way up
    Object          body();             // decoded body; null once encoded
    ByteBuffer      bytes();            // encoded/framed bytes; null before encoding
    void            setBody(Object b);
    void            setBytes(ByteBuffer b);

    QoSLevel        qos();              // from the header
    UOctet          priority();         // resolved; implicit NORMAL if absent on the wire
    NamedValueList  supplements();      // extensibility channel (priority lives here)

    CapabilitySet   channelCapabilities();    // what the Link below actually offers
    <T> T    attr(Attr<T> key);         // per-exchange scratch passed between stages
    <T> void setAttr(Attr<T> key, T v);
}

// ── A composable transform. The chain is an ordered list of these. ──
public interface Stage {
    ConcurrencyClass concurrency();     // STATELESS | SHARED_READ_ONLY | CHANNEL_SERIAL
    CapabilitySet    requires();        // capabilities it needs from below (build-time check)
    CapabilitySet    provides();        // capabilities it adds, visible upward

    void attach(StageContext ctx);      // given once at chain build (injector, timers, ...)

    void outbound(Exchange x, Outbound next) throws MALException; // transform, pass on towards the link
    void inbound (Exchange x, Inbound  next) throws MALException; // transform, pass on towards the MAL
}

// next-in-chain handles — let a stage short-circuit, split (segmentation,
// media) or reorder, instead of a plain return value:
public interface Outbound { void forward(Exchange x) throws MALException; }
public interface Inbound  { void deliver(Exchange x) throws MALException; }

// What a *protocol* stage needs beyond transforming a passing message: the
// ability to ORIGINATE frames (ACKs, retransmits) independent of app traffic,
// and to schedule timers (retransmit timeouts). A pure-transform stage ignores
// it. Enables reliability now, and DTN custody later.
public interface StageContext {
    void inject(Exchange x);                       // originate a frame toward the link
    Cancellable schedule(long delayMs, Runnable task);   // one-shot / periodic timer
    // plus helpers: orderSeq allocation, priority tagging, channel identity
}

// ── Bottom of the chain: the per-protocol provider. Static capabilities. ──
public interface LinkDriver {
    String        protocol();                 // "tcpip", "rmi", "malspp", ...
    CapabilitySet capabilities();             // STATIC per transport type

    Link connect(URI remote, Map<String, ?> props) throws MALException;  // outgoing
    void listen(InboundSink sink)            throws MALException;          // incoming
    void close()                             throws MALException;
}

// ── One ordered byte pipe to one peer. ──
public interface Link {
    void send(ByteBuffer frame) throws MALException;
    URI  remote();
    void close();
}
public interface InboundSink { void onFrame(Link link, ByteBuffer frame); }

// ── Value types ──
public enum ConcurrencyClass { STATELESS, SHARED_READ_ONLY, CHANNEL_SERIAL }
public enum Capability { ORDERED, RELIABLE, STREAMING, FRAMED, DUPLEX /* ... */ }
public interface CapabilitySet { boolean has(Capability c); /* set algebra */ }
public final class Attr<T> { /* typed per-exchange key */ }
```

Three design choices embedded in these signatures:

1. **Mutable `Exchange` + an explicit `next` handle**, rather than an immutable
   value returned from each stage. This lets a stage split, merge, drop or
   short-circuit (needed for segmentation and media), which a plain
   `Exchange transform(Exchange)` cannot express. The cost is that stages must
   honour their declared concurrency class.
2. **One `Stage` with both `down` and `up`**, rather than two one-directional
   interfaces. It keeps a paired concern (encode/decode, compress/decompress) in
   one class so the halves cannot drift; a one-directional stage no-ops the other
   side.
3. **Encoding is just a `Stage`** — its `down` encodes body→bytes and its `up`
   decodes bytes→body, wrapping the retained byte-level encoding SPI
   (`MALElementStreamFactory` → `MALElementInputStream`/`OutputStream`). The
   "smart encoding" strategy then becomes a policy in front of that stage, not a
   special case in the chain.

Feature mapping
---------------

| Feature            | Where it lives            | Notes |
|--------------------|---------------------------|-------|
| Encode / decode    | encode/decode stage       | See Encoding. |
| Message encoding (opt) | encode-side transform | Intra-message, end-to-end, parallel. See Compression. |
| Encryption (opt)   | per-message, below encode | Transform/encode before encrypt. See Compression for the channel interaction. |
| Ordering (opt)     | `orderSeq` supplement, per-flow reorder | Scoped to the flow, not the channel. Omitted if transport is ORDERED. See Ordering. |
| Guaranteed delivery (opt) | reliability layer of the transport (ARQ) | Opt-in per transport; built into `ChainTransport`, not a stage. Over SPP, requires the secondary header of CCSDS 524.1-W-2 (see SPP secondary header of the draft). See Guaranteed delivery. |
| Priority           | `Supplements` + egress scheduler | See Priority and Egress scheduling. |
| Segmentation       | segment/reassemble stage  | SPP already segments; reuse the pattern. |
| Channel compression (opt) | transport stream   | Inter-message, hop-by-hop, serial. Omitted if transport compresses; off when encryption is on. See Compression. |
| Sniffing / auditing| tap between any steps      | See Observation. |

### Priority

`Supplements` carries two end-to-end items: **priority** (this section) and the
ordering sequence **`orderSeq`** (next section). `Supplements` is reserved for
end-to-end, transport-agnostic metadata that must survive through brokers;
per-link stage metadata (encoding id, compression, encryption, segmentation)
stays in each transport's own framing, not here.

* Carried in the header `Supplements` as a **`UOctet`** (0–255). A wide field is
  used deliberately for headroom; the MAL Message Header is not touched.
* A small set of **named levels** over that range, spaced DiffServ-style so
  intermediate values (0–255) remain usable: `LOW` = 64, `NORMAL` = 128
  (default), `HIGH` = 192, and `CONTROL` = 255 reserved for control traffic such
  as the Heartbeat beat.
* **Convention: higher value = higher priority** (matches network QoS; avoids
  the Unix-`nice` "lower is higher" confusion).

**`NORMAL` is an implicit default that is never written to the wire.** Only
non-NORMAL priorities add a `Supplements` entry, so the common case carries zero
overhead — the same approach proto3 takes with default values. The rules that
keep the wire unambiguous:

* **Canonical write:** on encode, if the priority is `NORMAL` — whether set
  explicitly or never set — the priority supplement is **omitted**. "Unset" and
  "explicitly NORMAL" therefore produce the identical wire form.
* **Tolerant read:** on decode, **no priority supplement means `NORMAL`**. An
  explicit NORMAL value sent by another MAL implementation is accepted and read
  as NORMAL, but this implementation never produces one.
* **Accessor hides the default:** a `getPriority()` helper returns `NORMAL` when
  the supplement is absent, so callers never distinguish "missing" from
  "NORMAL".
* The priority entry is added or removed **without disturbing any other
  `Supplements`**.

**Scope: priority is end-to-end.** A broker must copy a non-NORMAL priority
through on forward, so "high priority through a broker" holds; an absent
(NORMAL) one naturally stays absent. Priority's first and most important consumer
is the local egress scheduler (next section); later it can feed DTN bundle
priority and downstream link scheduling.

**A reply keeps the priority of its request (implemented).** Every reply to a
request — acknowledgement, update, progress, response and error — carries the
request's priority (`MALSender.replySupplements`); no other supplement of the
request is echoed. Without this, a reply at `NORMAL` waits behind the
provider's bulk traffic, and a `HIGH` request's round trip is only as fast as
the slowest class on the return path. Measured in the transport testbed
(reply-path-congestion, TCP, a 2 Mbit/s link with the return direction
congested): `HIGH` round trip 4.13 s with replies at `NORMAL`, 0.20 s with
replies keeping the request's priority. A request of `NORMAL` priority carries
no priority supplement, so its reply carries none either and a priority set on
the provider's endpoint applies.

### Ordering

When ordering is enabled, order is carried by a dedicated **`orderSeq`** — a
**16-bit `UShort`** sequence number — in the `Supplements`, **not** by any
transport's framing. 16 bits gives a 65 536-deep window before wrap, compared on
the receive side modulo the window. This is a deliberate correction of an earlier
idea:

* **Transport-native mechanisms do not generalise.** TCP is ordered per
  connection, but there are other bindings (ZMTP, HTTP, SPP, future ones), and
  reusing a binding's own counter is wrong — SPP's segment counter exists to
  **chop and reassemble one message**, not to order distinct messages.
* **The MAL transaction id cannot carry order** either: it guarantees
  **uniqueness, not monotonicity**.

So a single transport-agnostic sequence, assigned by the sender and read by the
receiver, is the clean mechanism — it works identically on every binding.

**Scope: per flow, not per channel.** The `orderSeq` counter is namespaced to
the **flow** — `(from, to, service, operation)`, no session (descoped in
MALv3) — the same key the egress scheduler uses for fairness. A single
per-channel counter would be wrong: a gap in a bulk flow (Archive sync) would
make the receiver wait and stall an unrelated flow (the Heartbeat) behind it —
the CAN-bus starvation, moved to the receive side. Per-flow counters keep
independent flows from blocking each other's delivery. The flow is derivable
from existing header fields, so the **only** new thing on the wire is the
sequence number itself.

**One sequence, three jobs.** `orderSeq` is shared with guaranteed delivery
(Guaranteed delivery): the same number serves reorder (ordering), plus
ACK/retransmit identity and dedup (reliability). Ordering and reliability are
independent toggles over it — reorder-only on a reliable link, ACK+dedup-only
when unordered, all three together otherwise.

**Lossy links need reliability to actually deliver in order.** `orderSeq` lets
the receiver **detect** a gap, but on a one-way/lossy link it cannot **fill**
one, so ordered delivery degrades to best-effort (reorder what arrived) unless a
reliability layer retransmits the gap (see Guaranteed delivery). On a reliable
link (TCP), or with reliability on, there are no gaps.

### Egress, back-pressure and priority scheduling

This section supersedes the earlier idea of a single sequence-gated FIFO across
the whole channel. That is **wrong on a slow link**, and the failure is concrete.

**The grounding case (OPS-SAT, DLR SPP over a CAN bus).** The link ran at CAN
speed. When the Archive sync ran, it flooded the single outgoing queue, so every
other service's traffic — including the **Heartbeat** — was stuck behind the
whole bulk transfer and arrived far too late. The queue drained at the link's
pace and was strictly first-in-first-out, so a bulk flow could starve latency-
sensitive traffic. The fix in flight was a **bounded buffer (≈32)** ahead of
processing: once full, the Archive sync **blocked**, which let the other
(separately threaded) services inject into the shared queue and "sneak" messages
through. That is back-pressure plus fairness. What was still missing was letting
the Heartbeat *overtake* the bulk flow outright.

A strict per-channel FIFO reproduces exactly this bug: a later-submitted
Heartbeat has a later sequence number and so is written after the flood. The
correction is that **ordering is scoped to the flow, not the channel** (see
Ordering) — so unrelated flows are free to interleave by priority.

**The design.** Egress is a **dedicated writer per channel** draining a
**bounded, stable priority queue**; the writer is the only thing that calls the
link's blocking send, so a slow link never ties up the shared worker pool.

**Bounded per priority class (implemented).** The bound is kept per class, not
for the channel: LOW (0–127), NORMAL (128–191), HIGH (192–254) and CONTROL
(255). A sender waits only while *its own class* is full, so bulk traffic
filling the NORMAL class never delays the admission of a CONTROL message. A
class is full at its frame limit (default 32) or when its queued bytes reach its
byte limit (default 4 MiB). Since a message is encoded after admission, the byte
limit is a high-water mark: a sender is admitted while the class is below it,
and a message larger than the limit is still sent, alone in its class (large
file transfers keep working). Settings per transport, all optional:
`…egresscapacity`, `…egressbytes`, `…admissiontimeout` (`ChainSettings`).
Measured on TCP under congestion (transport testbed): HIGH and CONTROL lag went
from about 3 s to 53 ms (median) and 107 ms (99th percentile, one bulk frame on
the wire), with admission under 0.2 ms. Known costs: four limits instead of one
(same defaults per class), and a saturating higher class can hold a lower class
back indefinitely (strict priority, intended on a constrained link). A frame
already being written cannot be interrupted; only segmenting large messages
lowers that floor.

* **Order = priority descending, then FIFO within equal priority.** A
  higher-priority flow (Heartbeat, `CONTROL` = 255) overtakes a flood of `LOW`
  Archive-sync messages regardless of queue depth. This directly solves the
  grounding case.
* **Intra-flow order is preserved**, on one assumption: **priority is constant
  within a flow** (a flow picks one priority). The chain hands messages to the
  queue in send order (see Multi-threading), same-priority messages leave FIFO,
  so a flow's messages never overtake each other; only *different* flows
  reorder, which MAL permits.
* **Back-pressure at admission, before sequencing.** The bound is a **fair**
  semaphore of in-flight frames (default **32**, configurable). `send()`
  reserves a slot *first* and only then takes its sequence number — the order
  matters: a sender blocked while already holding a sequence position would make
  every later message (the Heartbeat included) wait behind it, recreating the
  starvation. Fairness hands each freed slot to the longest-waiting sender, so a
  second flow's thread gets in after at most one more bulk frame — the
  "sneak in" behaviour of the ≈32-slot buffer, now guaranteed. Submitting to the
  queue then never blocks. A message dropped before egress returns its slot.
  Per-flow bounds (so one flow cannot monopolise the slots among
  *equal-priority* flows) remain a later fairness refinement.
* **Both ordering and fairness key on the same unit — the flow:**
  `(from, to, service, operation)`, no session (descoped in MALv3). The receiver
  reorders per flow by `orderSeq` (see Ordering); the egress queue interleaves
  and back-pressures per flow. The "Archive-sync vs Heartbeat" level operators
  reason about.

**Error surfacing fits naturally here.** Because `send()` blocks on the bounded
queue, enqueue is the synchronous decision point: a full-with-timeout or
link-down condition raises `MALTransmitErrorException` to the caller, like a real
transmit error. Failures that happen later and asynchronously (mid-pipeline, or
in the writer) are reported through the `MALTransmitErrorListener`.

**Inbound** is the mirror but simpler: priority is a transmit-side concern, so
the up path only needs per-flow ordering, keyed on the received `orderSeq`
supplement (see Ordering). When ordering is not enabled, messages are delivered
as they arrive (after dedup, if reliability is on).

**Status: built and integrated** (`PriorityEgress`, used by every `Chain`).
Verified by a test reproducing the grounding case: on a slow link saturated by a
`LOW` bulk flow, a `CONTROL` message is written within a few frames rather than
behind the bounded backlog. The synchronous `MALTransmitErrorException` on
enqueue and the `MALTransmitErrorListener` path are not wired yet (failures are
logged), pending the `MALEndpoint` facade.

### Guaranteed delivery (reliability)

**Status: built (16.0), opt-in.** Enabled by the chain setting `reliability`
(default false) of a transport; both ends need it. With it off, nothing on the
wire changes. Implemented by `esa.mo.mal.impl.transport.Reliability`, used by
`ChainTransport`.

**Placement: the transport, not a chain stage.** The original plan was a
`CHANNEL_SERIAL` stage in each chain, with a `StageContext` to originate
acknowledgements and arm timers. It is instead one component per transport,
between the endpoints and the channels, for three reasons found while building
it:

* on bindings with one-way links (RMI, ZMTP, the file transport) a message and
  its acknowledgement travel over different channels, so the state of a flow
  cannot live in either channel's chain;
* a channel is replaced when its connection closes, and the messages awaiting
  acknowledgement must survive that, to be sent again over the new channel;
* the acknowledgement is an ordinary MAL message, created by an endpoint's
  message factory (so that every binding addresses it correctly, Space Packet
  APIDs included) and sent like any reply.

A link therefore need not be `DUPLEX`: the requirement is a transport that can
send to the sender. A one-way deployment (a telemetry-only downlink) must not
enable reliability; its sender would give up on every message.

**Wire format.** The extension adds supplements to the MAL header and no
framing of its own.

* *Data.* Each message carries `orderSeq` (UShort, its sequence in its flow,
  modulo 65536, starting at 0) and `flowId` (ULong, a random identifier chosen
  each time the sender starts the flow). A flow is `(from, to, area, service,
  operation)`, as for ordering. `flowId` was not in the proposal: without it, a
  receiver cannot tell a restarted sender (whose sequence starts again at 0)
  from a retransmission, and would drop the restarted sender's messages as
  duplicates while acknowledging them. Keying the receiver's state by `flowId`
  also makes the acknowledgement independent of how a binding rewrites the
  addresses of a received header.
* *Acknowledgement.* A MAL message without a body: interaction SEND, from the
  receiver of the flow to its sender, the flow's service area, service,
  operation and area version, at CONTROL priority, with the supplements
  `flowId`, `ackSeq` (UShort, the highest sequence received with all its
  predecessors) and `ackMask` (ULong, bit *i* set when sequence
  `ackSeq + 1 + i` has also been received). A message carrying `ackSeq` is
  consumed by the receiving transport, never delivered, and not itself
  acknowledged. A receiver acknowledges each message at once, or with
  `ackdelay` once per interval for all messages received in it; a duplicate
  is acknowledged again, since the earlier acknowledgement may have been lost.
* *Retransmission.* A message unacknowledged after the retransmission timeout
  is sent again with the same `orderSeq` and `flowId`, encoded anew. The timer
  of an attempt starts once the message is written, so that a message queued
  behind a slow link is not sent twice before it has left.

**Sender.** A message is sent only within `window` sequences of the oldest
unacknowledged message of its flow; a further send waits. The window is a span
of sequences, not a count of messages, and is at most 64: a count let the
sender run more than 64 sequences past a message being retransmitted, beyond
the reach of the acknowledgement mask, and those messages were then given up
together (found by the random-loss test). A send whose first transmission fails
throws as without reliability, and its sequence is reused. After `maxattempts`
transmissions the sender gives up: the message is reported to the sending
endpoint's listener as a `DELIVERY_FAILED` transmit error
(`MALMessageListener.onTransmitError`), and the flow continues.

**Receiver.** A duplicate is dropped. With ordering on, a flow is delivered in
sequence order: the transport orders it itself, and the chains then carry no
ordering stage (the ordering stage would see neither the duplicates nor the
gaps). A gap that lasts longer than the reorder timeout is skipped; with
reliability on the reorder timeout defaults to the time the sender takes to
give up (2 s + 4 s + 8 s + 16 s + 32 s = 62 s with the defaults), so that a
message still being retransmitted is waited for, and it must be positive. A
receiver that sees a flow for the first time starts it at 0, or at the received
sequence if that is beyond the first `window` (it joined a flow already
running, for example after its own restart; messages in flight at the restart
are then lost). The MAL dispatches the messages of different transactions in
parallel, so the order of a flow is kept at the endpoint only within one
transaction.

**Settings** (chain settings, each optional): `reliability` (false), `rto`
(2000 ms), `maxattempts` (5), `backoff` (2, at least 1), `window` (32, at most
64), `ackdelay` (0 ms); `reorderflows` and `reorderheld` bound the receiver's
state as they bound the ordering stage's.

**Bindings.** Every binding whose header carries the MAL header supplements
carries the extension unchanged: TCP, ZMTP, HTTP, RMI and the file transport
are tested end to end. Over SPP, only the secondary header of CCSDS 524.1-W-2
carries the supplements (see SPP secondary header of the draft); with the
header of CCSDS 524.1-B-1, the default, the SPP binding rejects `reliability`
and `ordering` at startup rather than run without them (it previously accepted
`ordering` and dropped the sequence on the wire).

**Compatibility.** A peer without the setting delivers acknowledgements to the
application as unknown operations and never acknowledges, so the sender gives
up on every message: a mismatch is visible at once rather than silent.

### SPP secondary header of the draft

Status: built, experimental. CCSDS 524.1-W-2 (draft 0.1, October 2026)
revises the MAL Space Packet binding for MAL v2. Its secondary header carries
the MAL header supplements, which the secondary header of CCSDS 524.1-B-1 has
no field for; ordering and reliability need them. The SPP binding implements
the subset of the draft that this requires.

**Selection.** `org.ccsds.moims.mo.malspp.secondaryHeaderVersion`: `0` sends
the header of CCSDS 524.1-B-1 (the default), `1` that of the draft. The setting
is per transport, as the chain settings are, so that `ordering` and
`reliability` cannot meet an endpoint that sends the other layout. A receiver
decodes either layout: the Version Number, the first three bits of the
secondary header, is `000` in CCSDS 524.1-B-1 and `001` in the draft.

**Layout** (draft table 3-3; integers most significant octet first):

| Field | Encoding | Presence |
|---|---|---|
| Primary header | as CCSDS 524.1-B-1: the APID of the source of telemetry, of the destination of a telecommand | always |
| Version Number | `001` (3 bits) | always |
| SDU Type | unsigned 5 bits, as CCSDS 524.1-B-1 | always |
| Service Area, Service, Operation | unsigned 16 bits each | always |
| Area Version | unsigned 8 bits | always |
| Transaction Id | signed 64 bits | always |
| Is Error Message, From Flag, To Flag, Supplements Flag, Authentication Id Flag | 1 bit each | always |
| Spare | `000` | always |
| Timestamp | MAL::Time in the configured time code format | always |
| Segment Counter | unsigned 32 bits | segmented packets |
| From, To | Identifier: signed 32-bit octet count, UTF-8 | if flagged |
| Supplements | UInteger count, then per entry: name (Identifier), presence flag (1 octet), Attribute Tag (short form part less 1, 1 octet), value | if flagged |
| Authentication Id | Blob: unsigned 64-bit octet count, octets | if flagged |

Attribute values follow draft section 4 without Varint: Boolean, Octet and
UOctet in 1 octet; Short, UShort, Integer, UInteger, Long, ULong, Float and
Double at their full width; String and URI as a UInteger octet count and UTF-8;
Time, FineTime and Duration in the time code formats of the header encoding;
ObjectRef as its domain, key and object version (the draft encodes no type, so
a decoded ObjectRef has none). A data message with ordering and reliability
carries 40 octets of supplements (`orderSeq`, `flowId`); an acknowledgement 74
(`flowId`, `ackSeq`, `ackMask`, `priority`).

**Choices where the draft leaves one.** The flags follow the draft: Supplements
and Authentication Id are sent when not empty. From and To are always sent
(the draft allows leaving out what the APID and Packet Type identify), so that
no mapping between URIs and APIDs is needed; a received header without them
gets the end the APID identifies (the source of telemetry, the destination of a
telecommand), and none for the other end. The timestamp has no flag in the
draft's table (its conformance list calls it optional); it is always sent. The
Segment Counter starts at 0 for each message, as in CCSDS 524.1-B-1, and the
receiver reassembles by source sequence count less Segment Counter, as before.

**Not built.** Varint (`VARINT_SUPPORTED` is false), the Identifier dictionary
(a dictionary index is rejected), the out-of-band parameter
`PACKET_DATA_FIELD_SIZE_LIMIT` (the segment size setting applies), the draft's
reassembly by header fields, and the draft's body encoding (the body keeps the
configured encoding, which the draft permits). Each can be added later without
changing what is built.

**Tests** (transport testbed): the octets of telecommand and telemetry headers
built by hand from the draft; supplements of every Attribute type; segmented
headers and their reassembly; headers without From and To, with an unknown
Version Number or a dictionary index; round trips of requests and responses,
segmented and reordered; the two layouts exchanging messages; and, over a link
that drops, duplicates, reorders or loses packets at random or stays down,
ordering alone, reliability alone and both.

**Tests** (transport testbed). `FaultInjectingDriver` sits between a transport
and its links and drops, duplicates or holds back frames on command, or takes
the link down; `LinkFaults` controls it. With it, a consumer and a provider
exchange messages through lost messages, lost acknowledgements, duplicated and
overtaken frames, an outage shorter than the retransmissions, random loss in
both directions (in order, nothing lost), a full window, and an outage that
makes the sender give up and report the message. The receiver is also tested on
its own for the sequence wrapping at 65536, a restarted sender, a skipped gap
and the content of an acknowledgement.

### Encoding

The byte-level encoding SPI (`MALElementStreamFactory` →
`MALElementInputStream` / `MALElementOutputStream`, with `Encoder` / `Decoder` /
`BufferHolder`) is already clean and is **kept as-is**. Smart encodings are
added **above** it as a selection strategy, not by changing those interfaces:

* **Static encoding** (today): one factory per protocol, chosen by the
  `org.ccsds.moims.mo.mal.encoding.protocol.*` property; on receive, chosen by
  the encoding identifier the header now carries (added in 15.1).
* **Smart encoding** (future): a strategy that chooses or adapts the encoding at
  runtime — by content, link state, or negotiation — and still delegates the
  bytes to the existing stream factories. The wire mechanism already exists: the
  header encoding identifier lets the receiver decode whatever the sender chose.
* **Per-field** encoding, if ever wanted, is feasible without new interfaces
  because `MALEncodingContext` already exposes the operation fields; the design
  reserves the hook but does not build it.

The split the user suggested (static vs smart) therefore lives at the **strategy
layer**, leaving the simplified stream interfaces untouched.

### Compression

Compression is modelled as **two layers that exploit different redundancy**, so
they compose instead of cancelling out. The governing rule: **only the channel
layer does the final entropy coding — stacking two generic compressors is
pointless, because the first one's output is already high-entropy.**

* **Message encoding (intra-message, end-to-end, parallel).** A structural
  transform applied per message using what MO knows about it — a shared
  compression dictionary, or a schema-aware delta against a reference (the
  near-identical periodic PUB-SUB parameter publishes are the motivating case).
  It *exposes/reduces* redundancy rather than entropy-coding, stays
  self-contained per message, and runs STATELESS or SHARED-READ-ONLY (parallel).
  Being self-contained, it survives brokers (which decode/re-encode) and message
  reordering.
* **Channel compression (inter-message, hop-by-hop, serial).** A generic stream
  compressor (deflate/zstd) over the transport's ordered byte stream, with a
  per-message sync-flush so the sliding window carries across messages — this is
  where the bulk gain from repeated messages comes from. It is CHANNEL-SERIAL
  and requires an **ordered + reliable** stream, provided either by the transport
  (TCP) or by the MAL ordering + guaranteed-delivery stages layered on an
  otherwise unreliable link (SPP). A transport that compresses its own stream
  advertises the capability, and the MAL adds nothing.

This mirrors established practice: **intra-frame vs inter-frame** video coding
(I-frames vs P/B-frames, with keyframes as resync points), Parquet/ORC
**encodings vs compression codec**, and HTTP **Content-Encoding (end-to-end) vs
Transfer-Encoding (hop-by-hop)**.

Interactions and constraints:

* **One entropy coder, last.** Message encoding must stay a transform; if it
  entropy-codes (produces high-entropy bytes), channel compression gains nothing.
* **Channel compression is off when encryption is on.** Stream compression mixed
  with encryption is the CRIME/BREACH attack class (why TLS dropped
  compression). With encryption enabled, rely on message encoding plus, if
  needed, per-message compression under the cipher.
* **Lossy / one-way links.** Streaming (channel) compression tolerates no gaps;
  on one-way or very lossy SPP links prefer message encoding (self-contained), or
  periodic full-flush resets that bound loss propagation.

**Status (16.0): channel compression built for TCP; gzip bodies for HTTP.**
Both are off by default and configurable; message encoding is not built.

* *TCP* (`org.ccsds.moims.mo.mal.transport.tcpip.compression` = `none` |
  `deflate`, `compressionlevel` 1 to 9, default 6). Built in the TCP link
  (`TCPIPLink`), below the chain, since the link is already the ordered stream
  of one connection; a tap therefore sees the frames uncompressed. Wire format:
  a compressing side begins its stream with the octets `00 00 00 01`, then
  sends a zlib stream (RFC 1950) of its frames with a Z_SYNC_FLUSH after each
  frame, so that the peer reads each frame at once while the compression
  history carries across frames. Every MAL/TCP frame begins with its length,
  and a length below 4 is invalid, so the marker cannot begin an uncompressed
  stream: a receiver decompresses a stream that begins with it and reads any
  other as before. Each direction of a connection is compressed or not on its
  own. A receiver without compression support (15.x) rejects the marker as an
  invalid frame length and closes the connection, so the setting needs a peer
  on 16.0. The gzip magic octets were not used as the marker: a stream whose
  first frame is about 530 MB long begins with them.
* *HTTP* (`org.ccsds.moims.mo.mal.transport.http.compression` = `none` |
  `gzip`, `compressionlevel`, default 6). The standard content coding
  (`Content-Encoding: gzip`, RFC 9110), per request and per reply, so without
  history across messages. With the setting on, a transport compresses each
  request body and sends `Accept-Encoding: gzip`; it compresses a reply carried
  on the open HTTP response when the request accepted gzip. A received body in
  gzip is decompressed whatever the setting; another content coding is
  rejected. The Jetty client's own decoding is turned off, so that both clients
  behave alike (it no longer sends `Accept-Encoding: gzip` unasked). A 15.x
  receiver ignores the content coding and cannot decode a compressed request,
  so the setting also needs a peer on 16.0.
* *Not built:* compression for the message transports (ZMTP, RMI, file, SPP),
  which could only compress each message on its own and would need a marker in
  each binding's frame, and the message encoding layer (dictionaries,
  schema-aware delta).

### Maximum message size

**Status: built (16.0), no maximum by default.**
`org.ccsds.moims.mo.mal.transport.maxmessagebytes` sets the longest message, in
bytes, that every transport receives.
The same name under a transport's prefix (for example
`org.ccsds.moims.mo.mal.transport.tcpip.maxmessagebytes`) overrides it for that
transport.

The maximum counts a message after decompression: a compressed frame of 0.4 MB
can carry a message of 400 MB.
A longer message is refused before all of it is in memory.
The maximum applies to what a transport receives, not to what it sends, so each
end sets its own.

What happens to a refused message depends on the protocol:

| Transport | At the receiver | At the sender |
|---|---|---|
| TCP/IP | logged, and the connection is closed | a consumer is not told, and waits for its timeout |
| ZMTP | ZeroMQ closes the connection, and nothing is logged | not told; ZeroMQ connects again |
| HTTP | logged, and answered with a MAL error, or with the status 413 if none can be returned | a consumer gets a DELIVERY_FAILED error |
| RMI | logged | the send fails with DELIVERY_FAILED |
| SPP | logged, and its packets are dropped | not told |
| File | logged, and its file is not read | not told |

* Over TCP/IP, closing the connection also ends the subscriptions of that
  consumer, so set the maximum well above the longest message expected.
* Over HTTP, a consumer that refuses a reply gets the same error, since each
  message has its own exchange.
  In the `NoEncoding` mode the header is in the body, so there is only the
  status 413, which CCSDS 524.3-B-1 maps to the INTERNAL error.
  The Jetty client receives replies of at most 1 GiB, also without a maximum.
* ZeroMQ applies the maximum to each part of a message.
  This transport sends a message in one part.
* Over SPP, the packets of a segmented message count with their headers.

### Observation (sniffing and auditing)

A single **tap/observer** interface can be attached between any two steps of the
chain. It sees the decoded MAL message and the encoded bytes at that point:

* **Downward:** print the MAL message, then the encoded MAL message.
* **Upward:** the reverse.

Sniffing and auditing share this one insertion point and interface; they differ
only in retention and guarantees. **Logging/sniffing** ships first as the
initial implementation (useful for debugging, including by Claude Code).
**Auditing** — persistent, structured, possibly tamper-evident — becomes a
second implementation of the same interface later, with no interface churn.

**Status: sniffing built (16.0).** The interface is
`org.ccsds.moims.mo.mal.transport.chain.Tap`: `message(direction, exchange)`
and `frame(direction, exchange)`. A tap observes and must not change the
exchange; it is called concurrently for different messages, and an exception it
throws is logged without stopping the message. `TapStage` takes the place of a
transport's encoding stage (`CodecStage`) and calls the tap around it: an
outgoing message before its encoding and its frame after, an incoming frame
before its decoding and its message after. Every transport builds its chains
through `ChainSettings.encoding(...)`, so the tap covers TCP, ZMTP, HTTP, RMI,
SPP and the file transport alike. An outgoing exchange carries its message as
its body, so that the tap can show it.

`SniffTap` is the first implementation: it logs at INFO on the logger
`org.ccsds.moims.mo.mal.transport.sniff`, a message as its header and body
elements (an incoming body is decoded to be logged; one that cannot be is
logged as such), a frame as its length and first octets in hexadecimal.
Settings: `org.ccsds.moims.mo.mal.transport.sniff` (false) turns sniffing on
for every transport, and `org.ccsds.moims.mo.mal.transport.sniffbytes` (256)
bounds the octets logged per frame (0 logs only the length); the same names
under a transport's prefix (for example
`org.ccsds.moims.mo.mal.transport.tcpip.sniff`) override them for that
transport. Over SPP a frame is one Space Packet, and a segmented message is
logged once it is reassembled. Auditing would be a second `Tap`; selecting a
tap other than the sniffer is not built.

Forward-looking hooks (enabled, not built)
------------------------------------------

* **Smart encodings** — the strategy layer above the encoding SPI (above).
* **Live audio/video** — treated as **continuous media**, distinct from
  discrete request/response messages and from large-file transfer. The adaptive
  behaviour (reduce quality on a poor link) may be driven only by delivery acks;
  whether a media stage needs link statistics from the `Link` below it is an
  open question. The design reserves a streaming/continuous channel concept so this
  can be added.
* **Large-file transfer** — distinct from live streaming; segmented and given
  **lower priority**. Builds on the existing segmentation pattern.
* **DTN** — a future DTN transport/convergence layer must be able to slot in as
  a link with store-and-forward and custody semantics. Priority and
  guaranteed-delivery stages are designed so DTN can reuse or defer to them.

Module layout
-------------

* **api-mal** — the new transport and stage **interfaces** (`LinkDriver`,
  `Link`, `Stage`, `Exchange`, `Tap`, capability descriptor). The
  encoding-selection strategy of this design is not built yet.
* **mal-impl** — the **framework implementation**: the chain builder, the
  default stages and ordered egress (`esa.mo.mal.impl.transport.chain`), and the
  one MAL transport, `ChainTransport`, with its parts — endpoints, addressing,
  the channel to each peer, dispatch and error replies, and the channel
  strategies `PeerChannels` and `DuplexChannels` (`esa.mo.mal.impl.transport`).
* **transport-\*** — the concrete transports stay as **separate modules**, each
  a `TransportBinding` (`TCPIPBinding`, `RMIBinding`, ...) with its link
  driver, codec and message factory, depending on api-mal/mal-impl instead of
  the deleted `transport-generic`.
* **`transport-generic`** — deleted.

Migration: replace the plumbing first
-------------------------------------

Decided: the chain is introduced **underneath** the existing transports before
their MAL-facing layer is rewritten, so the conformance testbed and the
old-vs-new container test can run on the new wire path as early as possible.
`transport-generic` is then retired piece by piece. The steps below record how
the migration went; its end state is described in "The chain is the only path
(16.0)".

**TCP/IP is the first transport migrated**, as an opt-in **chain mode**
(`org.ccsds.moims.mo.mal.transport.tcpip.chain=true`, off by default):

* The socket plumbing — per-connection reader threads, data transceivers and
  sender threads — is replaced by one chain per connection over the TCP
  `LinkDriver`. The transport keeps endpoints, addressing, encoding, decoding,
  dispatch and error replies, so the bytes are unchanged.
* MAL caller threads send straight into the chain and meet at the bounded
  priority egress. The default sender put every message through an unbounded
  FIFO queue and its own thread, which would sit in front of the egress and
  defeat priority. The write-result contract is kept: a message's result is set
  once its frame is written.
* A full egress fails the send after an **admission timeout**
  (`org.ccsds.moims.mo.mal.transport.tcpip.admissiontimeout`, milliseconds,
  default 10000; zero or negative disables it, so the send waits for capacity).
  A busy connection is not treated as a broken one; only a failed write on a
  live connection is reported as a communication error. A message refused this
  way is not sent later — unlike a result timeout, after which it still is.
* The wait for a write result is the **result timeout**
  (`org.ccsds.moims.mo.mal.transport.tcpip.resulttimeout`, milliseconds,
  default 10000 — the value previously hard-coded; zero or negative disables
  it), in both modes. Neither value is a commitment: both are settings, and
  either can be switched off.
* Connection loss is reported as before (`closeConnection`), so endpoints — and
  a broker — learn that a peer is gone.
* One generic-layer hook (`Transport.createConcurrentMessageSender`, defaulting
  to the existing sender) keeps every other transport unaffected.
* `transport-tcpip` now depends on `mal-impl` for the chain framework.
* Threads per connection: link reader, egress writer and delivery thread (the
  socket plumbing used a reader and a sender thread).

Validated so far by real MAL endpoints over two transports in one JVM, in all
three combinations (chain/chain, existing consumer with chain provider, chain
consumer with existing provider): concurrent requests and replies, no transmit
errors, connection loss reported, and reconnection after the provider restarts.
**The MAL conformance suite passes in chain mode:** testbed profile
`ESA_TCPIP_CHAIN` gives 24 run / 0 failures / 0 errors / 5 skipped, identical to
`ESA_TCPIP` on the socket plumbing, with chain mode confirmed active in both the
test driver and the provider process.

**Measured cost (localhost, `TCPIPChainModeBenchmark`, retired with the socket
plumbing): within ≈5–7%.** A
latency-bound request/response loop (4 sender threads, each waiting for its
write) runs at ≈85k requests/s chain-to-chain against ≈90–92k on the socket
plumbing; a chain consumer facing an existing provider reaches ≈105k. A first
measurement showed chain mode 15–35% slower; a profile (every thread park and
contended monitor recorded) found two causes, both fixed:

* **A contended socket lock.** The inbound path asked the socket for its local
  address on every message; the socket's address getters take the same internal
  state lock its reads and writes take, so the reader and the egress writer
  contended on it (≈42k contended entries on the writer vs ≈0.7k for the old
  sender). The address is now resolved once per connection, as the data
  transceiver did.
* **The fair semaphore parked senders even with capacity free.** On a fair
  semaphore a timed acquire queues behind any waiter, so many concurrent
  senders — a provider replying from its dispatcher pool — handed slots to each
  other through park/unpark (≈166k parks). A non-blocking acquire now takes a
  free slot at once **while nobody is waiting**; once senders queue (a full
  egress), everyone goes through the fair queue, so a flooding sender returning
  for its next slot cannot overtake a waiting Heartbeat. An unconditional fast
  path reached full parity but allowed exactly that overtaking; the remaining
  few percent are the price of keeping fairness.

Two smaller savings went in on the way: the chain's per-message bookkeeping
lives in fields instead of a per-message attribute map, and without a worker
pool the terminal sequencing gates are skipped (each thread already runs its own
messages in order). Delivery in chain mode skips the chain's delivery thread
(`directDelivery`), as the transport's receive path only hands off to its own
executor.

**RMI and ZMTP follow the same pattern** (chain mode, opt-in:
`org.ccsds.moims.mo.mal.transport.rmi.chain`, `…zmtp.chain`). Both receive on a
single endpoint that does not identify the caller per link (the RMI registry
object, the ZeroMQ ROUTER socket), so each has one receive-only inbound link and
one chain, and replies go out through a send-only link to the peer, exactly as
before. Their link drivers declare `ORDERED` and `FRAMED`; RMI also `RELIABLE`
(a call completes or fails), ZMTP not (ZeroMQ connects asynchronously and queues
for an absent peer). The send path shared by all chain-mode transports lived in
`transport-generic` (`ChainMessageSender`, `ChainChannel`), now in `mal-impl`'s
`Transport`; the settings in `mal-impl` (`ChainSettings`). RMI passes the conformance suite in chain mode on
both sides and against the released code (`ESA_RMI_CHAIN`, `ESA_RMI_MIXED`).

**ZeroMQ queues outside the chain.** A ZeroMQ send returns once the message
is queued inside ZeroMQ, up to a limit counted in messages (1000 by default),
not bytes; the chain's byte-bounded egress then drains at once into ZeroMQ.
Measured in the transport testbed, 64 MiB messages exhausted a 4 GB heap. The
chain-mode ZMTP link therefore limits ZeroMQ's queue to 16 messages per peer
and, while it is full, waits (with a back-off from 10 µs to 1 ms) instead of
queueing, so the egress queue bounds memory and priority acts. Measured: 64 MiB
messages flow (about 34 per second); one-way lag falls (100 B p99 843 to
195 µs, 10 KiB p50 10.4 to 0.59 ms, 1 MiB p50 240 to 5.9 ms) and throughput
rises (100 B 118 000 to 136 000 per second, 10 KiB 61 000 to 76 000). A new link over a library with its own
send queue needs the same care.

**TCP and Nagle's algorithm.** TCP coalesces small writes by default (Nagle's
algorithm). Measured in the transport testbed, disabling it (TCP_NODELAY)
shortens a mixed request/reply round trip from 5.2 ms to 0.7 ms but halves the
one-way throughput of small messages (218 000 to 105 000 per second). The TCP
transport therefore keeps Nagle's algorithm by default and offers the setting
`org.ccsds.moims.mo.mal.transport.tcpip.tcpnodelay` (default false), applied
to both the released path and chain mode. Having both properties would need
the egress writer to tell the link that more frames follow, so that it
flushes only when its queue is empty; that addition to the `Link` SPI is not
made.

**HTTP: a link that reads the exchange.** The HTTP binding maps MAL header
fields to HTTP headers and status codes, and sends replies on the still-open
HTTP response of the request (found by sender and transaction id), so a link
that receives only bytes has neither the header nor the open response. The
`Link` SPI therefore has a second, optional send, `send(frame, exchange)`:
the egress writer passes each frame with the exchange it encodes, and a link
whose protocol carries metadata outside the bytes reads it there; the default
sends the frame alone, so byte links are unchanged. HTTP's chain mode
(`org.ccsds.moims.mo.mal.transport.http.chain=true`, opt-in, with the same
egress settings as the other transports) runs one chain per peer over an
`HTTPLink` that hands each message, with its bytes, to the transport's existing
HTTP sender for the configured binding mode, so the wire is unchanged; a reply
is still written to the request's open HTTP response. Reception remains the
transport's HTTP server, which passes each decoded message to an inbound chain
(see "The chain is the only path"). The same SPI addition lets a future link map priority
or other header fields to its own protocol (for example a DTN bundle's
priority).

**Encoding and decoding in the chain (implemented).** In chain mode the
generic transport no longer encodes before the chain: `Transport.sendMessage`
hands the chain the message with the transport's own encoder
(`ChainMessageSender.sendThroughChain`), and a `CodecStage` at the bottom of
every chain-mode chain (TCP/IP, RMI, ZMTP, HTTP) encodes it, after admission
and after the stages that work on the message. On the way up the same stage
decodes each received frame with the transport's decoder (TCP/IP, RMI, ZMTP;
HTTP decodes in its HTTP server and enters the inbound chain with the decoded
message, through `Chain.inbound(link, header, body)`), so the stages above it see the
message and its header; the threads are those that decoded before (the link's
reader, or the RMI call), and the body is still decoded lazily. The encoder is the transport's
`encodeMessage`, so the bytes are unchanged (a TCP test compares the wire with
the encoder's output); the stages run on the sender's thread, as encoding did,
so an encoding failure still reaches the sender. Admission precedes encoding,
which is why the egress byte limit is a high-water mark (see Egress).

**Ordering on the real path (opt-in).** The chain setting `ordering`
(for example `org.ccsds.moims.mo.mal.transport.tcpip.ordering=true`, default
false) adds the `OrderingStage` above the codec: each outgoing message of a
flow carries the next `orderSeq` supplement, and each receiving chain puts a
flow's messages back in sequence order before delivery. Both ends need the
setting for order to be restored; a message without `orderSeq` passes
through. The sequence is the chain's own: the sender's codec stage removes it
from the message's header once encoded, and the receiving ordering stage once
used, so applications see neither it nor any difference in their headers (the
MAL conformance suite compares supplements exactly, and passes over TCP and
ZMTP with ordering on at both ends). Each hop orders independently: a broker
that forwards a message stamps its own sequence.

A receiver cannot assume a flow starts at 0: the sender may restart (its
sequence starts again) or the receiver may join mid-sequence. Over RMI and
ZMTP every incoming message shares one receiving chain, so either would hold
the flow for ever. The setting `reordertimeout` (default 1000 ms; zero or
negative waits indefinitely) bounds that: a flow whose next expected message
has not arrived within the timeout resumes from the lowest message held, the
timer releasing held messages even if nothing else arrives. The same timeout
skips a lost message. Over TCP each connection has its own chain at both ends,
so a reconnect restarts both sides together. Tested over ZMTP with a sender
restarted on the same address: without the timeout its messages are never
delivered; with it they arrive after the timeout.

The flows are named by the messages received, and the MAL does not
authenticate a sender, so a peer could otherwise make the ordering stage keep
state without limit, by inventing sender names. Two settings bound it.
`reorderflows` (default 4096) is the most flows tracked in each direction: a
new flow beyond it replaces the least recently active one, whose held
messages are released first in sequence order, as on a timeout; a replaced
flow seen again recovers as from a restart of its sender (on the way down,
its sequence starts again at 0). `reorderheld` (default 1024) is the most
received messages held in all flows: a message beyond it makes its own flow
resume from the lowest message held, so other flows keep their order. The
first time a limit releases messages early, the stage logs a warning.

### The chain is the only path (16.0)

Decided for 16.0: transport chains are the only send and receive path. The
socket plumbing, the generic sender threads and `transport-generic` are
deleted. The former `chain` settings (`…tcpip.chain`, `…rmi.chain`,
`…zmtp.chain`, `…http.chain`) are accepted and ignored; a value other than
`true` logs a warning. Every other setting keeps its name and default, including
the `org.ccsds.moims.mo.mal.transport.gen.*` settings of the former generic
layer.

**The `MALEndpoint` facade.** The MAL-facing layer moved from
`transport-generic` to `mal-impl` (`esa.mo.mal.impl.transport`), first as
`Transport`, since replaced by `ChainTransport` and the bindings (see "One
transport, assembled from parts"): `Transport`
(endpoints, addressing, one channel per peer, dispatch per transaction, error
replies), `Endpoint`, `TransportMessage` (formerly `GENMessage`) and the
message bodies. A concrete transport supplies only the shape of its URIs, its
encoding and decoding of a message, and `openChannel`: a `ChainChannel` to a
peer, which is its chain over a link. The facade therefore no longer depends on
how a transport moves bytes.

* **Sending.** `sendMessage` takes the peer's channel (opened on first use;
  replaced once it is closed) and hands it the message with the transport's
  encoder; the chain's `CodecStage` encodes it after admission and after the
  stages that work on messages. The send returns once the frame is written. A
  message the egress refuses, a write that outlasts the **result timeout**
  (the transport's setting; by default the delivery timeout) and a failed write
  fail the send with DELIVERY_FAILED; a failed write on a connection still open
  is also reported as a communication error, which replaces the channel and
  tells the endpoints the peer is lost. An encoding failure is an
  INTERNAL error unless the transport names one (TCP/IP: BAD_ENCODING).
* **Receiving.** A transport hands each decoded message to `receive`. Over a
  duplex channel (a TCP connection), the message keeps the channel it arrived
  on, and the MAL sends the replies, and the updates of a subscription, over
  that channel. The sender's address is only what the header states, so it does
  not select the connection: two peers that state the same address each get
  their own replies. Once the channel closed, a reply goes over a new connection
  to the address (`connectwhenconsumeroffline`), never over that of another
  peer. Messages that start an interaction only use the channels that the
  transport opened. A reply that an application creates from the header alone,
  without the MAL, is still sent by address. One-way transports pass no channel,
  and their replies go out over a channel to the sender.
  Over HTTP there is no lasting connection: the message carries the HTTP
  response that is still open (its reply handle), and its answer is written to
  that response.
* **Two corrections on the way.** A connection that closes after its peer has
  reconnected no longer drops the peer's newer connection or reports the peer
  as lost (the generic layer removed whatever channel was registered for the
  peer). The `connectwhenconsumeroffline` setting now counts the peers a
  transport has connected to per transport, not per process.
* **`PeerChannels`.** RMI, ZMTP, SPP and the file transport share one
  implementation of one-way channels: one inbound chain for the frames received
  on any of a driver's links, and one outgoing chain per peer.

**SPP on the chain.** `SPPBaseTransport` takes the `LinkDriver` that carries
its Space Packets from the concrete transport (`createLinkDriver`). An outgoing
frame holds the packets of one message back to back (one packet, or the
segments of a segmented message; `SPPBaseTransport.packets` splits a frame for
a driver that sends packets one at a time); an incoming frame is one packet,
which the binding reassembles as before. The chain settings apply under
`org.ccsds.moims.mo.malspp.`. A concrete SPP transport written against the
previous base class (`createMessageSender`, `decodeMessage`) must be adapted:
it now supplies a link driver.

**ZMTP multicast.** Messages received on the multicast (SUB) socket enter the
same inbound chain as point-to-point messages.

**HTTP.** Outgoing messages travel through chains. Reception remains the
transport's HTTP server (and, for a reply carried in an HTTP response, its HTTP
client), which decodes each message and passes it to one inbound chain
(`HTTPTransport.receiveMessage`); with ordering on, the chain's ordering stage
restores each flow's order.

An HTTP exchange can fail after the send returned, because the JDK client reads
the response later.
The binding then calls `TransportContext.transmitError`, and the consumer gets
an error in place of an answer: DELIVERY_FAILED if the connection broke or the
response is not a MAL message, and the error of CCSDS 524.3-B-1, table 3-5, for
an HTTP error.
`HTTPFailedExchangeTest` covers both clients and the three binding modes.

The JDK repeats a POST by itself when the connection ends without an answer, so
a provider could run an operation twice.
The JDK client therefore sends each request with a fixed length, which it sends
only once.
For the same reason it follows no redirection: the consumer gets an error.

HTTP does not keep the order of a flow by itself. Each message is its own HTTP
request on its own connection, and the server reads requests on a pool of
threads, so requests sent in order can be handed to the MAL in another order.
The released senders slept 10 ms after each request, which made reordering
less likely without preventing it, and limited a sender to about 90 messages
per second. Measured with 500 SEND messages of one flow between two local
transports: with the sleep, 5.5 s and 2 messages out of order; without it,
0.3 s and 67 out of order. The sleep is removed; order is restored by the
ordering stage instead (`org.ccsds.moims.mo.mal.transport.http.ordering=true`
at both ends). `HTTPOrderingTest` sends 300 messages of one flow in each
binding mode and checks that they are delivered in send order.

In the NoResponse and RequestResponse binding modes the MAL header travels as
HTTP headers, which the sender writes after the body is encoded. The codec
stage removes the order sequence from the header once the body is encoded, so
that the sender's application does not see it, and keeps it on the exchange
(`CodecStage.ORDER_SEQ`); the HTTP link writes it back into the header while
the request is written, so that it reaches the `X-MAL-Supplements` header.

In the NoEncoding binding mode the MAL header travels in the body only, so the
encoding must write it. The XML encoding does not (it leaves the header to the
HTTP headers of the other modes), so with it every received message failed to
decode. The transport now writes a header and reads it back when it is created
in that mode, and fails with an error naming the encoding if the header does
not survive.

Ordering is off by default, as for the other transports, so the bytes on the
wire are those of the released transport; without it, and with the sleep
removed, a flow sent over HTTP is reordered more often than before. A sender of
an earlier release still sleeps and sends no order sequence; its messages pass
through the ordering stage unchanged. The MAL dispatches the messages of
different transactions in parallel, so the order of messages in different
transactions is not kept by any transport.

**The file transport, rebuilt.** The file transport had not compiled for
several releases (it was outside the build) and could not send. Its original
design is kept: each MAL message is one file in a directory that both sides can
reach (shared, synchronised or carried between them); a file is written under
a temporary name and renamed, so a reader never sees it partly written; the
receiver selects the files addressed to it by name and deletes each once read,
unless configured to keep them. It is now a `FileLinkDriver` under the chain:
file names carry the destination, the sender and a sequence number that keeps
increasing across restarts, so each sender's files are read in order; the
incoming directory is scanned on every change and at least once per poll
interval, which covers file systems that report no changes. An optional fixed
address keeps a provider's URIs across restarts. The module's own text
encoding (`esa.mo.mal.encoder.line`) no longer matched the encoding API and is
removed; the string encoding (`encoding-string`) gives readable message files.
The module is back in the build, with tests. A receiver starts reading its
directory when its first endpoint starts message delivery (the binding's
`deliveryStarted` hook), not when its transport is initialised: reading at
initialisation discarded a message already waiting in the directory, because
no endpoint could receive it yet. Remaining limitation: a receiver whose
endpoints start delivery at different times can still discard a message for
an endpoint that is not yet delivering, as every transport does.

**Testbeds.** The profiles that compared chain mode with the released path
(`ESA_*_CHAIN`, `ESA_RMI_MIXED`) are removed: the standard profiles now run the
chain. Compatibility with the released transports is tested between processes
running the released and the current libraries.

### One transport, assembled from parts (16.0)

The MAL-facing layer described above was first kept as `Transport`, an
abstract base class each transport extended, overriding its encoding, its
address and the opening of a channel. In 16.0 it is replaced by one **final**
MAL transport, `ChainTransport`, assembled from a **`TransportBinding`**: the
part of a protocol that differs from one transport to another. A transport no
longer extends anything; the core (sending and its errors, the channel kept per
peer, dispatch of received messages, error replies) cannot be overridden.

* **`ChainTransport`** implements `MALTransport` and owns the parts: the
  endpoints (`EndpointRegistry`), the URI shape (`TransportAddressing`), the
  encodings (`StreamFactories`), the channel kept per peer (`PeerTable`), the
  dispatch of received messages per transaction (`InboundDispatcher`) and the
  error replies (`ErrorReplyBuilder`). Brokers are the MAL layer's, as before.
* **`TransportBinding`** — what a protocol supplies: its URI delimiters,
  `open` (with the transport, as a `TransportContext`), its `address`, `start`,
  `connect` (a `ChainChannel` to a peer), `encode`, `close`, and optionally its
  routing (`route`), endpoint naming (`localName`, `routingPart`), result
  timeout, supported interaction types and QoS levels, and a
  **`MessageFactory`** per endpoint for protocols whose header carries more than
  the MAL header (MAL/TCP, MAL/ZMTP, MAL/SPP).
* **`TransportContext`** — what a binding and its parts are given: the
  transport's properties, addressing and encodings, the entry point of received
  messages (`receive`), error replies, and the reports of closed connections.
* **Channel strategies** — `PeerChannels` for one-way links (one inbound chain;
  one outgoing chain per peer) and `DuplexChannels` for duplex connections (one
  chain per connection; replies over the connection a peer opened; a connection
  closed when one of its frames cannot be decoded). HTTP keeps its own
  (`HTTPChainChannels`), as it receives through an HTTP server and replies on
  open HTTP responses.

| Transport | Binding | Parts |
|---|---|---|
| TCP/IP | `TCPIPBinding` | `TCPIPLinkDriver` + `DuplexChannels`, `TCPIPMessageFactory` |
| RMI | `RMIBinding` | `RMILinkDriver` + `PeerChannels` |
| ZMTP | `ZMTPBinding` | `ZMTPLinkDriver` + `PeerChannels`, `ZMTPMessageFactory` |
| SPP | `SPPBinding` | an `SPPLinkLayer` (link driver, address, APID qualifier), `SPPMessageFactory` |
| file | `FileBinding` | `FileLinkDriver` + `PeerChannels` |
| HTTP | `HTTPBinding` | `HTTPChainChannels`, HTTP server and client |

The transport factories keep their names (`TCPIPTransportFactoryImpl` and the
others) and return a `ChainTransport`, so configurations, and NMF, which names
only the factories, are unchanged; every property keeps its name and default,
and the wire is unchanged (the golden-bytes tests). A concrete SPP transport
no longer extends the SPP transport: it supplies an `SPPLinkLayer`. The
`Link` interface gains `isClosed()`, false by default. A new transport (for
example over DTN) is a `LinkDriver`, a binding and, where its header needs one,
a message factory.

Testing and validation
----------------------

The refactor changes the transport's internal structure while keeping the wire
bytes frozen, so the strategy is a pyramid that locks the wire invariant with
existing conformance assets and adds fast unit coverage for the new chain, which
has none today.

**What exists.** `testbeds/testbed-mal` is the CCSDS MAL conformance suite and is
**transport-agnostic**: the transport is chosen by Maven profile (`ESA` = RMI,
`ESA_TCPIP`, `ESA_ZMTP`, `ESA_HTTP`). Cross-vendor interop profiles
(`ESA_to_CNES_RMI`, `CNES_to_ESA_RMI`, `ESA_to_CNES_AMQP`, `ESA_to_JPL_HTTP`)
run ESA's stack against **independent** CNES/JPL implementations over the wire —
the authoritative proof that a change is wire-compatible with a third party, not
only self-consistent. `testbed-encoders` covers encoding round-trips;
`testbed-malspp` covers the SPP binding. The concrete transports have essentially
**no unit tests of their own internals** today — the testbed exercises behaviour
*through* a transport, never *inside* one.

**Layers.**

1. **Chain unit tests** (written in `mal-impl`; since 16.0 they run in
   `testbeds/testbed-transport`, with the tests of each transport, so that the
   main build stays a fast compile — see below). In-process, no sockets. Cover
   what only the new design has: chain assembly and stage ordering
   (downward/upward); the three concurrency classes and **ordered egress under
   concurrency** (the race-prone part); static capability resolution at
   chain-build time; and **priority** round-trip (canonical write / tolerant
   read / implicit-NORMAL never written). A **loopback link** test double runs
   the chain end-to-end deterministically.
2. **Transport testbed** (`testbeds/testbed-transport`). One set of tests and
   measurements for every transport, reached through a small adapter
   (`TransportAdapter`: open a node, frame test bytes); a new transport writes
   the adapter and gets everything below. Adapters exist for TCP, RMI and an
   in-memory loopback (the reference adapter); any adapter class can be named
   on the command line.
   * **Contract tests** every `LinkDriver` must pass: frames intact (empty to
     large), boundaries kept, ordering, concurrent senders on one link, replies
     on the same link, closing (idempotent, reported once, sends fail
     afterwards), unreachable peers, closed peers. A capability test runs only
     for a driver that declares the capability, and then checks the claim is
     true, since the chain omits stages on its strength. Mutation-checked:
     reordering, corruption and duplicate close reports are each caught.
   * **Link emulator**: wraps any adapter so its links have a line rate, delay,
     jitter, loss, duplication, reordering, or are cut. The capabilities it
     declares follow the conditions (loss removes `RELIABLE`; reordering or
     duplication removes `ORDERED`). Its own accuracy is tested.
   * **Performance harness**: runs scenarios (flows with a MAL-like pattern —
     send, submit, request, invoke, progress, publish — and a size, priority,
     rate and thread count, over given link conditions) through the real chain
     and the transport. Reports throughput, one-way lag, first-reply and round
     trip times as distributions measured from each message's intended send
     time; a per-message breakdown (behind schedule, admission, queue, wire,
     receive, send call); cost (CPU and allocation per frame, GC, threads, heap
     and heap retained under load); framing overhead; transport-supplied
     metrics; scaling sweeps with the knee where parallelism stops paying; and,
     optionally, a Java Flight Recorder profile summarised by project code
     (hot code, contended locks, parks, allocation sites). Reports are JSON and
     Markdown; any two reports compare side by side (before/after an
     optimisation, two versions of a binding, two transports). Its measurements
     are tested against known emulated conditions.
   * **Runs.** Every build: contract tests, emulator and harness tests, and a
     smoke performance suite over loopback, TCP and RMI that checks properties
     true on any machine (nothing lost; priority orders the queue; the heap
     stays bounded under back-pressure). On demand: `mvn test -Pperformance`
     (the full suite) and `mvn test -Pcompare`.
3. **Wire golden-bytes tests** (new, small). Capture frames emitted by *today's*
   transport for representative messages and interaction patterns; assert the
   new chain emits **byte-identical** output. This is the regression lock on the
   frozen-wire constraint; the implicit-NORMAL priority default is designed so
   these bytes do not move. **Implemented for TCP/IP**
   (`TCPIPGoldenBytesTest`), as two complementary checks: *transparency* — the
   bytes the transport puts on a real socket equal the binding's encoding of the
   message, which the released transport wrote verbatim, for SEND / SUBMIT /
   REQUEST / response / error / supplements / null body / omitted addresses; and
   *frozen encoding* — a few frames pinned to the 15.1 encoder's hex.
   Transparency compares with the current encoder, so it cannot see an encoder
   change; a deliberate mutation of the header encoding confirmed that only the
   frozen check catches it. The transport decoding the same bytes received on a
   real socket (including connection-derived addresses) completes the set.
4. **MAL conformance testbed = integration gate.** Each ported transport must
   pass its profile with **zero diff** against the current result
   (`ESA_TCPIP` first, then `ESA` / `ESA_ZMTP` / `ESA_HTTP`), and the **interop
   profiles** must still pass — the external wire proof.
5. **`testbed-encoders` stays green.** The byte-level encoding SPI is retained,
   so this suite guards that invariant unchanged.
6. **NMF end-to-end** before release. NMF is the real downstream consumer (it
   tracks mo-services via the parent version); its build and tests run against
   the new transport as final acceptance.
7. **Cross-version containerised interop (old ↔ new).** The strongest
   wire-compatibility proof: run **NMF on the released (old) transport in one
   container** and the **cli-tool on the new transport in a second container**,
   and exchange messages between them. If old-NMF ↔ new-transport interoperate
   with nothing broken, the wire is genuinely unchanged against our own stack —
   complementing the third-party interop profiles. Both directions are tested
   (old provider / new consumer and vice versa). **Run on 2026-12-05:** NMF built against
   mo-services 15.1 and against 16.0 (transport chains only; NMF's own tests
   pass, 273 run). The Supervisor and the CLI tool ran in separate containers on
   one network, in all four combinations, over MAL/TCP: requests (parameter and
   action definitions, GPS, ADCS, logs), archive queries (progress), directory
   lookup and subscriptions (heartbeat, apps launcher). Every command succeeded
   in every combination; against each Supervisor the 15.1 and 16.0 CLI printed
   the same output except for live simulator values (position, attitude), and
   neither Supervisor logged an error.

**Where the tests run.** The chain and transport tests keep their packages
(so that they reach package-private classes) but live in
`testbeds/testbed-transport/src/test/java`, not in `mal-impl` or the transport
modules: their threads, sockets and timeouts took the main build from about 10 s
to 30 s, and the tests that exercise failures log errors that the main build
must not print. The testbed runs each test class in a JVM of its own, as the
MAL keeps its areas and encodings in static registries that each test
configures for itself.

**Per-increment gate.** An increment is done only when: new chain unit tests
green **and** golden-bytes identical **and** the relevant conformance profile
passes unchanged. The walking skeleton (TCP/IP on the new chain) is gated on the
`ESA_TCPIP` profile.

**Note (resolved).** `transport-generic` is deleted, but it was referenced in testbed
classpaths — e.g. the CNES interop profile hard-codes
`int.esa.ccsds.mo:transport-generic` in its Maven classpath
(`testbed-mal/pom.xml`). Those classpaths (testbed-mal and testbed-com) now name
`mal-impl` instead.

Open questions
--------------

All remaining items are **[detail]** — later tuning or per-mission choices that
do not change the architecture. (The previously listed blocking item, capability
negotiation, and the priority levels are now decided — see the Capability model,
Priority and Future ideas sections.)

1. **[detail] Feature granularity.** Decided: a layered policy — transport
   default, with per-service override; per operation is a later extension that
   does not change the core SPI. See Feature policy.
2. **[detail] Connection sharing.** When two services with different feature
   profiles share one transport/connection: one multiplexed connection or
   separate channels per profile? Start with separate channels; add multiplexing
   later.
3. **[detail] Audio/video mechanics.** Whether a media stage needs link
   statistics from the link, or delivery acks suffice. Forward-looking; not in
   the core refactor.
4. **[detail] Compression defaults per link.** Channel (streaming) compression
   on ordered reliable links (TCP, or reliability on) vs message encoding
   (self-contained) on one-way/lossy links — and whether both layers run
   together on a given link.
5. **[detail] Dictionary management.** How a message-encoding dictionary is
   trained, versioned and distributed to peers, and how the per-message
   dictionary id rides in the transport framing.
6. **[detail] Schema-aware delta.** Whether to build MO-field-level delta
   encoding for periodic publishes, beyond a generic dictionary.
7. **[detail] SPP link assumptions.** Target is the **ESA SPP** implementation.
   Per-link direction (bidirectional → reliability + channel compression
   possible; one-way/lossy → self-contained message encoding) is still a
   per-deployment property, resolved by the `DUPLEX` capability at build time.
8. **[detail] Egress back-pressure granularity.** The egress scheduler starts
   with one bounded priority queue per channel. Whether to add per-flow bounds
   (so one flow cannot monopolise the bounded slots among equal-priority flows)
   is a later fairness refinement. See Egress, back-pressure and priority
   scheduling. **Measured** (transport testbed, priority-under-congestion):
   priority orders the queue as designed — a HIGH or CONTROL frame waits at
   most for the frame being written — but admission to a full queue is first
   come, first served across priorities. On a link saturated by bulk traffic, a
   CONTROL sender obtains a slot about once per bulk frame, so a fixed-rate
   high-priority flow faster than that falls behind schedule without bound
   (seconds after a few seconds of congestion, on TCP, RMI and loopback alike).
   **Resolved:** bounded queues per priority class (see Egress, back-pressure
   and priority scheduling); per-flow bounds within a class remain a possible
   later refinement.
9. **[design] HTTP on the chain.** HTTP needs the MAL header at the link (it
   becomes HTTP headers and a status code) and replies on the request's open
   HTTP response. Options: (a) a codec stage that frames header fields into
   the bytes and an HTTP link that unpacks them — no SPI change, but a private
   framing between stage and link; (b) let a link receive the exchange's
   metadata (an SPI extension); (c) treat HTTP request/response as a `DUPLEX`
   link per exchange. **Resolved:** (b), as `Link.send(frame, exchange)` with
   a default that ignores the exchange; replies keep using the open HTTP
   response, through the transport's existing sender (see Migration).

Future ideas
------------

Parked deliberately; not part of this redesign.

* **Capability negotiation.** Instead of static per-transport capability sets, a
  connect-time handshake in which peers negotiate the capability set per
  connection (e.g. plain TCP vs TLS-over-TCP, or a link that has degraded and
  dropped a guarantee). Decided for now: capabilities are **static**. Because
  capability resolution already happens at chain-build time, negotiation can be
  added later as an additive step, without reworking the stage SPI.

Appendix: survey findings that ground this design
-------------------------------------------------

* `QoSLevel` is carried but never enforced — only `isSupportedQoSLevel()` exists.
* `Supplements` is an existing per-message `NamedValueList` on the header, used
  already in mal-impl — a valid home for priority with no wire change.
* SPP already segments (`SPPSegmentsAssembler`, sequence counters) but never
  retransmits; guaranteed delivery is a genuine gap for any SPP link.
* NMF wires transports by global properties (TCP + RMI; SPP kept out precisely
  because of the reliability gap). There is no per-service transport hook today.
* A `transport.gen.debug` property already exists — a precedent for formal taps,
  to be renamed without `.gen.`.
* OPS-SAT (NMF over the DLR SPP implementation, link bounded by a CAN bus):
  an Archive sync flooded the single FIFO outgoing queue and starved latency-
  sensitive traffic — the Heartbeat arrived far too late. A bounded (≈32) buffer
  ahead of processing restored fairness by back-pressuring the bulk flow so other
  threaded services could inject. This grounds the Egress, back-pressure and
  priority scheduling design: whole-channel FIFO starves; priority + bounded
  back-pressure, scoped per flow, is the fix.
* **The MAL/TCP header already carries the `Supplements`**, so priority and
  `orderSeq` travel with no binding change (confirmed byte by byte in the golden
  test). From/to are written as full URIs when service names are set; the
  connection-derived defaults only fill what the sender omits — which is why an
  inbound exchange records the link it arrived on.
* **Endpoints shared one supplements list — fixed.** `Endpoint` (and the TCP and
  ZMTP endpoints) built every header on the endpoint's single `NamedValueList`,
  discarding the per-message supplements passed in, so writing priority or
  `orderSeq` into one header would have written into every in-flight message's
  list — a data race. Each message now gets its own list: the endpoint's
  supplements plus the message's, a message entry replacing an endpoint entry
  of the same name (`Endpoint.messageSupplements`, used by the generic, TCP and
  ZMTP endpoints). The MAL layer passes an empty list per message, so ordinary
  traffic keeps the same bytes. **Fixing it exposed a second bug it had been
  masking:** `MALSender` built every reply and error reply with the *request's*
  supplements, so with per-message supplements honoured a provider echoed the
  consumer's supplements back — which the MAL conformance suite rejects
  (`AllExceptPubSub`, "with supplements Full": a reply must carry the
  provider's supplements only). Replies now pass a per-message list holding
  only the request's priority (see Priority).
  The broker still forwards a publisher's supplements to subscribers, as
  end-to-end metadata such as priority requires. The SPP endpoint never shared a list (it uses
  each message's own) but ignored the endpoint's supplements; it now merges
  them as the other endpoints do (the secondary header of CCSDS 524.1-B-1 does
  not carry supplements on the wire, so with it this affects only the local
  view of a message; that of CCSDS 524.1-W-2 carries them).
  The ESA SPP transport now has end-to-end tests over an in-memory transport
  (`transport-spp`), which found and fixed: the body of every received message
  decoded from the start of the packet instead of after the header (since
  release 11.1); segments reassembled with their headers; all segments of a
  message sharing one source sequence count, so they never reassembled;
  incomplete messages never discarded (now a reassembly timeout, default 60 s);
  one source sequence count wasted per segmented message; and the default APID
  passed as the send result timeout (now a setting, default 10 s).
* **Large messages are a requirement.** The TCP link accepts any length the
  format allows by default — as the existing transport does, deliberately, so
  that large file transfers work — and rejects only malformed lengths (negative,
  or shorter than the length field). An optional maximum can be set on links
  that never carry large messages. Note that the length field is a signed
  32-bit integer, so one MAL/TCP message is capped at about 2 GiB in any case;
  larger payloads travel as several messages.
