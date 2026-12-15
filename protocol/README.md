# Host RPC

The two files in `schema/` come unchanged from
[`libs/api/schema`](https://github.com/hansffu/goblins/tree/115e51ac2b62fd1bc5258846c105e89bf0cc7b46/libs/api/schema)
at the commit in `schema/upstream-revision`. To update, copy both files from
one checkout, record its full SHA and review the diff against that revision's
`docs/API.org`, `libs/jsonrpc/src/lib.rs` and Host dispatcher. Review the
union selectors and stdio capabilities on each update.

Both Nix shells provide Python 3 for the standard-library generator. After
the initial Gradle dependency download, run from the project root

```sh
./gradlew --offline :protocol:clean :protocol:generateGoblinsRpc :protocol:test
```

Compilation consumes `protocol/build/generated/goblinsRpc/Host.kt`.
The generator follows the named parameter schema, result descriptors and
notification definitions reachable from the Host document. It generates
`Host` methods, `Notifications`, `Errors` and JSON-only kotlinx.serialization
`Codecs`. A `Field.Missing` omits the key. A `Field.Present(null)` writes null
when the field is nullable. Known permission previews are checked by kind.
Retained communication events require their envelope fields and preserve
`data` as raw JSON, even for partial or malformed known kinds. This follows
`x-communications-read-compatibility` and `x-generator-omit` on producer
refinements. Result records ignore extra fields. Generated enums accept only
declared wire strings. An unknown value fails decoding of that result or
notification. Open string fields such as event kinds remain open.

## Method extensions

The generator uses `x-rust-name` for binding names and `x-params-schema`
for named parameters. It checks the method binding and SHA-256 of each
`x-request-constraints` rule with references expanded and JSON keys sorted.
Review changes against the daemon and update `REQUEST_RULES` and
`RULE_DIGESTS` in the generator when updating the pin. Mailbox.kt validates
mailbox mutations, claims and completion. The daemon enforces terminal
send/wait, raid invite/role, communications pagination and history pruning
rules beyond the structural DTOs.

The generator rejects unknown method keys. It deliberately skips

- `x-positional-schema`, `x-positional-required` and `x-positional-count`
  because Kotlin sends named objects.
- `x-client-result-schema` because Kotlin reads the canonical result
  descriptor with the field and enum policy above.
- `x-client-omit-empty-objects`, `x-client-omit-default-false`,
  `x-client-param-presence` and `x-client-param-profiles` because callers
  control field presence directly and use canonical parameters.
- `x-direct-serde-params`, which selects a Rust decoder.

## Connection ownership

Implement `RpcStream` with cancellable reads and writes on a duplex byte
stream. For SSH, use `goblins rpc --stdio` without a PTY and keep stderr
separate. Pass the connection's coroutine scope and stream to
`HostClient.connect(scope, stream)` immediately after opening it. The client
owns and closes the stream. It sends initialize, validates Host API 1 and
the framing limits, and exposes the result through `initialization`.

```kotlin
val initial = client.call(Host.StateSubscribe, EmptyParams)
install(initial.snapshot)
client.changes.collect { install(it.snapshot) }
```

Use one collector. The reader validates the subscription, instance and
next sequence before queuing each change. It closes the connection if
eight pending changes fill the queue and another arrives. Collecting
`changes` reports disconnects even while no RPC is pending. Scope the
collector and client to the same connection and close them together.

Calls serialize on the connection. The reader continues during calls.
A matching `RpcError` carries the server's code, message and optional data.
An `UncorrelatedError` exposes the server diagnostic in `fault` for a null
ID and closes the stream. An `InvalidResult` fails only the matching call
when an ordinary result cannot be decoded. Invalid initialize, subscribe,
unsubscribe and stop results close the stream because connection state is
uncertain. A malformed mutation result, lost reply or cancellation after
dispatch leaves acceptance unknown.
The caller owns reconnection, resubscription and reconciliation. There is
no automatic retry. Idle streams have no frame deadline until the first
byte arrives. The [pinned Rust reader](https://github.com/hansffu/goblins/blob/115e51ac2b62fd1bc5258846c105e89bf0cc7b46/libs/jsonrpc/src/lib.rs#L264-L309)
applies one three-second deadline to the whole reply, including progressing
SSH transfers. Initialization and writes also have three-second deadlines.
Internal timeouts raise `IOException`. Caller cancellation is propagated.
Larger advertised limits leave local caps unchanged. The client requires
unlimited calls, at least the local request, header, depth and time budgets,
and a positive response limit.

The [API reference](https://github.com/hansffu/goblins/blob/115e51ac2b62fd1bc5258846c105e89bf0cc7b46/docs/API.org)
excludes `sessions.exec` from stdio because it needs local file descriptors.
Its client notification `exec.signal` only applies during active exec.
Both are represented in the contract. The stdio client refuses exec and
only accepts server notifications for `state.changed`. The
[Host dispatcher](https://github.com/hansffu/goblins/blob/115e51ac2b62fd1bc5258846c105e89bf0cc7b46/packages/daemon/src/controller.rs#L3360-L3389)
allows 64 KiB request bodies for messaging and `terminals.send`. Other
Host calls use 16 KiB. The initialized Host reports the larger overall
body limit.


[Host messaging](https://github.com/hansffu/goblins/blob/115e51ac2b62fd1bc5258846c105e89bf0cc7b46/docs/API.org#L481-L483)
requires a recipient. Omit `kind` for a legacy task or use `host` for a
Host thread. The [mailbox dispatcher](https://github.com/hansffu/goblins/blob/115e51ac2b62fd1bc5258846c105e89bf0cc7b46/packages/daemon/src/mailbox.rs#L1034-L1039)
rejects explicit `goblin` from a Host sender.
