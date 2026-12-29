# How durable execution works

The SQLite and PostgreSQL engines (`jworkflow-jdbc`) keep every workflow in the database. Nothing important lives
only in memory, so an instance can wait for days, survive a shutdown, and continue in another process when its
event arrives or its timer is due.

## One command, one transaction

For each command (start, signal, cancel, a timer firing, an inbox message), the engine:

1. loads the instance's snapshot and the **exact definition revision** it was started with;
2. runs the step handlers and routing in memory;
3. writes the new snapshot, the workflow events, timer changes, the command result and any outbox messages in
   **one JDBC transaction**.

The database is the authority, not an in-memory mirror. Concurrent writers to the same instance are resolved with
optimistic locking on `lock_version`, not a JVM-wide lock. After a restart, definitions, variables, pending waits
and timers are all read back from the database.

Step handlers run inside that write transaction. On SQLite, which allows one writer at a time, keep them short.
Claims use short transactions and leases, and nothing is published to the outside world while a write transaction
is held.

## Variables

Workflow variables are stored as JSON. They can be nested maps and lists, strings, numbers, booleans, nulls and
empty collections. `Long`, `BigDecimal` and the other number types come back with their exact type and value.

Convert your own Java time values to strings before putting them in variables; typed time metadata is written as
ISO-8601 text. Values written by old versions using `Map.toString()` cannot be read back losslessly. See
[persisted data format](persisted-data-format.md).

## SQLite setup

```java
try (WorkflowEngine engine = WorkflowEngine.builder()
        .type(WorkflowEngine.Type.SQLITE)
        .jdbcUrl("jdbc:sqlite:var/jworkflow.sqlite")   // or .dataSource(dataSource)
        .initialize()                                  // apply the bundled schema migrations
        .definitions(new ClasspathWorkflowDefinitionSource(
                List.of("workflows/expense-approval.groovy")))
        .sqliteBusyTimeoutMillis(5_000)
        .timerPollIntervalMillis(1_000)
        .recoveryLeaseMillis(30_000)
        .timerBatchSize(100)
        .build()) {
    // submit commands
}
```

`.initialize()` applies the versioned schema and records which versions ran. It suits development and embedded
use. In production, migrate during deployment and leave out `.initialize()`, so the runtime database account needs
no DDL rights.

The same V1–V8 SQL drives the built-in initializer, the Flyway resources (`db/migration/`) and the Liquibase
changelog (`db/changelog/db.changelog-master.xml`), all in `jworkflow-jdbc/src/main/resources`. Flyway and
Liquibase are optional deployment tools, not runtime dependencies. V7 rewrites stored timestamps and cannot be
undone; see [upgrading](upgrading.md).

## Inbox and outbox

```text
external system ──► inbox.accept(message) ──► translator ──► workflow commands
                       (deduplicated)                          │
                                                               ▼
                                         one transaction: new state + outbox rows
                                                               │
                                     outbox worker ──► DestinationPublisher ──► external system
```

- **Inbox:** accepted messages are deduplicated by `(sourceSystem, externalEventId)`. A translator turns each
  message into core commands. Processing updates the workflow and the inbox status in one transaction when both
  live in the same database.
- **Outbox:** every workflow event is written to the outbox in the workflow's transaction. A worker claims and
  publishes the events afterwards. The destination comes from `outbox.destination.<event.name>`, falling back to
  `outbox.default-destination` (default `workflow.events`).
- **Failures:** failed attempts are recorded append-only, retried, and dead-lettered according to the retry policy.
  Reprocessing and republishing keep the original message and its metadata.

Outbox delivery is **at least once**. A crash after the destination accepted a message, but before the database
recorded it, sends it again, so consumers must deduplicate using the message's stable idempotency key. Workers,
settings and leases are described in [operations](operations.md).

## Observers and transactions

A `WorkflowLifecycleObserver` hears about lifecycle events, but it cannot change workflow state, and a failing
observer is isolated.
- **When:** the built-in JDBC notifications are delivered only after the outermost adapter commit succeeds and the
  connection is cleaned up. A rollback or failed commit discards them.
- **Reliability:** delivery is best effort, and an observer failure cannot undo committed work. A custom
  transaction manager must implement synchronization to get the same timing.

For durable external delivery, use the outbox.

## Guarantees and boundaries

- **Deterministic state:** workflow state follows from the immutable definition revision, the persisted snapshot
  and the command or event input.
- **Append-only history:** workflow event history and processing and publication attempts are append-only.
- **Concurrency:** same-instance writers are resolved by optimistic locking.
- **Repeated inputs:** inbox deduplication and command idempotency keys protect repeated inputs, within their
  documented identities.
- **Publication:** external publication is at least once, so consumers must be idempotent.
- **Groovy DSL:** it is parsed, never compiled or executed. Annotations, and with them AST transforms, are rejected,
  and a deny-by-default validator interprets the source. This is not an operating-system sandbox: load definitions
  only from trusted locations.
- **Left to the host:** authentication, authorization, secrets, backups and transport security.
