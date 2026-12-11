Ideas for MAL v4
================

Status: collection of ideas, not a design. Each entry is a change that the
current MAL standard does not allow, gathered from the implementation of
mo-services-java and the NanoSat MO Framework (NMF), for consideration in a
future MAL version. None of them is implemented: the current releases keep to
the standard.

Fully qualified errors
----------------------

An error reply should identify its error by area number, area version and
error number, not by the error number alone.

### Current behaviour

The MAL error body carries the error number (UInteger) and the extra
information. Error numbers are unique only within an area; the receiver infers
the area from the operation named in the message header. mo-services resolves
the number against the errors that the operation declares, then the errors of
the service's area, then the MAL standard errors
(`ServiceInfo.generateMOError`).

Data types are already fully qualified in MAL v2: a type identifier combines
area, service, area version and type number. Errors are the only identifiers on
the wire that are not.

### Problem

Areas reuse the same small numbers, so one operation can declare two errors
with the same number from different areas, and the receiver cannot tell them
apart.

* **NMF (fixed 2026-11-08, NMF commit 0a77691c7).** The COM errors Invalid
  Argument and Duplicate had the numbers 1 and 2, as did the first errors of
  MC, Software Management and Platform. Operations that declared both returned
  the wrong error: setValue reported Invalid Argument as Read Only, and Platform
  reported Device In Use as Invalid Argument. The COM errors were renumbered to
  100 and 101, and a convention keeps the other NMF areas below 100.
* **CCSDS prototypes.** MPS and MPD both number their errors from 1. FM defines
  the number 80030 twice.
* **Generic tools.** Proxies, bridges and sniffers hold no service definitions
  and cannot resolve an error number.
* **Undeclared errors.** An error that a provider returns without the operation
  declaring it is resolved by guessing the area.

Numbering conventions avoid collisions between known areas only; nothing
enforces them across organisations.

### Proposal

The error body carries the full identity of the error:

| Field             | Type     | Content                       |
|-------------------|----------|-------------------------------|
| Area number       | UShort   | Area that defines the error   |
| Area version      | UOctet   | Version of that area          |
| Error number      | UInteger | Number within the area        |
| Extra information | Element  | Unchanged                     |

Errors are defined per area, so no service number is needed. The receiver
resolves an error by (area, area version, number) in a single table, without
context, and each area numbers its errors independently.

An alternative packs the identity into one 64-bit value, as type identifiers
are. Separate fields are easier to read in logs and to specify; the packed
form is more compact and consistent with types.

### Compatibility

The change alters the error body and therefore belongs in a new MAL version.
An opt-in flag in MAL v2 implementations was considered and rejected, to stay
within the current standard. Until then, collisions are avoided by the
numbering of the specifications.

Nullable list entries
---------------------

Any list should be able to carry null entries, as in MAL v1.

### Current behaviour

MAL v2 lists have no presence flag per entry, so their entries cannot be
null. Where a specification needs a null inside a list, it wraps each entry in
a composite: `UpdateHeader.keyValues` is a list of `NullableAttribute`, a
composite whose only field is a nullable attribute.

mo-services enforces this in two places, which behave differently:

| List kind | Null entry in Java | On the wire | Where it is decided |
|---|---|---|---|
| Typed list (`IdentifierList`, `LongList`, ...) | Rejected by `add` | No presence flag | Generated code: `ListWriter` in api-generator-lib |
| Heterogeneous list (`HeterogeneousList`, lists of abstract composites) | Accepted | Presence flag per entry | `ElementList.ENFORCE_NON_NULLABLE_ENTRIES`, a constant set to false |

* **Generator.** `ListWriter` gives every typed list an `add` that throws
  `IllegalArgumentException` for null (since Version 9). It does not override
  `set`, `add(int, E)` or `addAll`, so a null entered through them fails only
  at encoding, with a `NullPointerException`.
* **API.** `ENFORCE_NON_NULLABLE_ENTRIES` (since 10.0) selects, for
  heterogeneous lists, between non-nullable entries and entries with a presence
  flag, in `HeterogeneousList.add`, the binary `Encoder`/`Decoder` and the XML
  `XMLStreamWriter`/`XMLStreamReader`. NMF reads it too, in the binary
  encoder and decoder of its COM Archive. It stays false because, as its
  comment records, enforcement is not backwards compatible and breaks the COM
  Archive query operation.

### Problem

Wrapper composites make every list that needs a null entry a different type
from the list of the value itself, and the specifications must define one
wrapper per case. A service that returns one result per requested item, with
null for an item that has no result, cannot use a plain typed list.

### Proposal

Every list entry carries a presence flag, as in MAL v1. The cost is one octet
per entry in every list; the gain is that wrapper types are no longer needed
and lists of all kinds behave alike.

In mo-services the change would touch both places above: `ListWriter` stops
generating the null check, and the typed-list paths of all encodings (binary,
fixed, split, string, XML) read and write the presence flag, under one setting
instead of the constant.

### Compatibility

The change alters the encoding of every list, so it belongs in a new MAL
version. An opt-in flag in MAL v2 implementations was considered and rejected,
to stay within the current standard.

Other candidates
----------------

* **Ordering and guaranteed delivery.** mo-services carries them as an opt-in,
  non-standard extension: the header supplements `orderSeq` and `flowId`, and
  acknowledgement messages (see `transport-redesign.md`). A standard definition
  would let different implementations interoperate with these features on.
* **Standard supplement names.** The supplements that mo-services uses
  (`priority`, `orderSeq`, `flowId`) are names chosen by one implementation. A
  registry of supplement names and types in the standard would fix their
  meaning across implementations.

Open questions
--------------

* Error identity: separate fields or one packed 64-bit value.
* Whether the standard error numbers of the MAL area keep their current values
  under the new identity (area 1, version of the MAL area).
* Whether the presence flag that mo-services writes for each entry of a
  heterogeneous list matches the MAL v2 binary encoding; to be checked against
  the Blue Book.
