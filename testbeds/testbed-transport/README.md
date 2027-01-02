# Transport testbed

Tests and measures any transport built on the transport chain
(`org.ccsds.moims.mo.mal.transport.chain`): contract tests every `LinkDriver`
must pass, a link emulator, and a performance harness that reports how the
transport behaves and where its time goes.

## Running

From `testbeds/testbed-transport`, after installing the main project:

| Command | What it runs |
|---|---|
| `mvn test` | Contract tests, emulator and harness tests, the smoke performance suite over loopback, TCP, RMI and ZMTP, and the unit tests of the transport chain (`mal-impl`) and of each transport (TCP/IP, HTTP, ZMTP, SPP, file) and of the transport bridge, which keep their original packages (about 2 minutes). Reports go to `target/transport-performance/`. |
| `mvn test -Pperformance` | The full performance suite (about 4 minutes per transport). Options: `-Dtestbed.transport.adapters=tcp,rmi`, `-Dtestbed.transport.label=<text>`, `-Dtestbed.transport.profile=false`, `-Dtestbed.transport.durationScale=0.5`, `-Dtestbed.transport.largeMessageBytes=<bytes>` (with `-Dtestbed.transport.argLine=-Xmx8g` for very large messages). |
| `mvn test -Pcompare -Dtestbed.transport.baseline=a.json -Dtestbed.transport.candidate=b.json` | Compares two reports side by side. |

The contract tests take other adapters with
`-Dtestbed.transport.contract.adapters=...`. Everywhere an adapter is named,
the built-in names are `loopback`, `tcp`, `rmi` and `zmtp`, and any adapter class can
be given by its fully qualified name.

## Adding a transport

Implement `esa.mo.testbed.transport.adapter.TransportAdapter`:

- `openNode(sink)`: create the transport's `LinkDriver`, start it receiving
  into the sink, and return it with the address other nodes connect to.
- `frame(payload)` / `payload(frame)`: put test bytes into a frame the
  transport's links accept, and take them out again (for example, add and
  remove a length field). Identity if the link needs nothing.
- `unreachableAddress()` (null if the transport connects lazily, as ZeroMQ or
  a store-and-forward transport does), `reportsPeerClose()`, and optionally
  `metrics()` for the transport's own counters, which appear in every report.

If the link writes through a library that queues internally (as ZeroMQ
does), bound that queue and let the link's send wait when it is full;
otherwise frames leave the chain's bounded egress queue at once, priority has
no effect, and the large-messages scenario exhausts the heap.

Tests of a capability run only for a driver that declares it, and then check
the claim: for example, a driver declaring `RELIABLE` must make sends to a
departed peer fail eventually, while one without it may queue them.

`LoopbackAdapter` is a complete, minimal example. Then run, for example:

```
mvn test -Dtest=LinkDriverContractTest -Dtestbed.transport.contract.adapters=com.example.MyAdapter
mvn test -Pperformance -Dtestbed.transport.adapters=com.example.MyAdapter
```

## Reading a report

Each scenario shows, per flow: throughput, one-way lag, first-reply and round
trip times (medians, 99th percentiles, maxima, measured from each message's
intended send time), and a per-message breakdown:

- **Behind schedule**: a fixed-rate sender that could not keep up.
- **Admission**: waiting for room in the bounded outgoing queue.
- **Queue**: waiting behind other frames; where priority acts.
- **Wire**: the transport and the link.
- **Receive**: the receiving chain.
- **Send call**: how long the link's send blocks the writer.

The report also gives the cost (CPU and memory allocated per frame, garbage
collections, threads, heap), framing overhead, scaling curves, and, in the full
suite, a profile of the hottest project code, contended locks, thread parks and
allocation sites, with the recording file for JDK Mission Control.

All nodes run in one JVM. That is what makes one-way times exact (one clock),
and it means the cost figures include both ends of each link and the harness.
