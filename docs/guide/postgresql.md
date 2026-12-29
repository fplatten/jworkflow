# PostgreSQL

The `POSTGRESQL` engine type targets **fresh deployments**. SQLite-to-PostgreSQL transfer, MySQL, H2 and native
JSONB/UUID columns are not supported yet. Workers, settings, migration owners and database accounts are covered in
[operations](operations.md); this page has the PostgreSQL-specific details.

## Tested versions

| | Versions |
| --- | --- |
| PostgreSQL | 16.15, 17.11, 18.6 |
| Java | 17 and 21 (Temurin 17.0.10 and 21.0.7 in CI); bytecode is release 17 |
| pgJDBC | 42.7.13 |
| Maven | 3.9.6 |
| Flyway (optional) | core 13.7.0 with the matching `flyway-database-postgresql` |
| Liquibase (optional) | 4.29.2 |
| HikariCP (optional) | 7.1.0 |

CI runs every PostgreSQL/Java combination. The full six-combination matrix first passed on hosted CI for commit
`faa6275` ([run 35450907665](https://github.com/fplatten/jworkflow/actions/runs/35450907665)). This is not a claim
about every driver, patch version or deployment.

## Setup

Add `jworkflow-jdbc` and the driver. Both JDBC drivers are optional dependencies of `jworkflow-jdbc`, so you choose
one:

```xml
<dependency>
    <groupId>org.postgresql</groupId>
    <artifactId>postgresql</artifactId>
    <version>42.7.13</version>
</dependency>
```

No SQLite, connection pool, Spring, broker, Flyway or Liquibase dependency is needed at runtime.

```java
try (WorkflowEngine engine = WorkflowEngine.builder()
        .type(WorkflowEngine.Type.POSTGRESQL)
        .jdbcUrl(System.getenv("JWORKFLOW_JDBC_URL"))
        .username(System.getenv("JWORKFLOW_JDBC_USERNAME"))
        .password(System.getenv("JWORKFLOW_JDBC_PASSWORD"))
        .initialize(false) // the deployment has already migrated the schema
        .setting("postgres.command-lock-timeout-ms", "5000")
        .build()) {
    // register definitions and handlers, submit commands
}
```

How the engine gets a connection, in order of precedence:

1. **`DataSource`**: `.type(POSTGRESQL).dataSource(dataSource).initialize(false)`. Its own `getConnection()`
   configuration is used; URL, driver and credentials are ignored.
2. **Supplied `Driver`**: add `.driver(new org.postgresql.Driver())` to the URL configuration.
3. **Otherwise** the adapter loads the PostgreSQL driver itself.

The database metadata must match the selected type. SQLite settings such as busy timeout and WAL are rejected in
PostgreSQL mode.

The same configuration as properties:

```properties
jworkflow.engine.type=postgresql
jworkflow.jdbc.url=jdbc:postgresql://localhost:5432/orders?currentSchema=jworkflow
jworkflow.jdbc.username=...
jworkflow.jdbc.password=...
jworkflow.schema.initialize=false
jworkflow.setting.postgres.command-lock-timeout-ms=5000
```

Fill in credentials from your secret provider: the builder does not expand `${ENV}` text. `Driver` and `DataSource`
can only be set in code.

## Schema and migrations

- Pre-create the database and a trusted application schema.
- Set `currentSchema=jworkflow` in the pgJDBC URL or `DataSource`, the same for migration and runtime.
- Don't switch schemas on borrowed pooled sessions.

Choose one migration owner per schema (see [operations](operations.md#schema-and-migrations)):

| Owner | Resources and configuration | Runtime |
| --- | --- | --- |
| Built-in | `.initialize(true)` applies `db/postgresql/migration/V1__postgresql_baseline.sql`, `V2__active_instance_keyset_index.sql` and `V3__timer_instance_index.sql` atomically, under a schema-scoped lock, with checksum history | May rerun with its owning account; normal runtime can turn initialization off |
| Flyway | `locations("classpath:db/postgresql/migration")`, matching `defaultSchema`/`schemas`, `createSchemas(false)` | `.initialize(false)` |
| Liquibase | `db/postgresql/changelog/db.changelog-master.xml`, matching default and history schema | `.initialize(false)` |

- Do not scan `classpath:db`: SQLite's separate `db/migration` versions overlap.
- Histories cannot be adopted or swapped between owners. Do not edit applied migrations.
- V2 and V3 are additive, normal index builds. Run DDL before starting workers, or in a maintenance window.
- Stop old workers before an upgrade: mixed-version worker rollout is unsupported. See [upgrading](upgrading.md).

The runtime account needs CONNECT, schema USAGE and SELECT/INSERT/UPDATE/DELETE on the 13 application tables,
including `workflow_event_sequence`. That is a table, not a PostgreSQL sequence. With initialization off it needs
neither schema CREATE nor access to the migration history. Grant the application tables explicitly and leave out
the owner's history tables.

## Connections

The host owns the `DataSource` lifecycle, pool sizing, TLS, credentials and connect, socket, statement and lock
timeouts.
- **Borrowed connections:** they must be idle with auto-commit on. The adapter closes them, restores any state it
  changed, and never closes the host's pool.
- **Transactions:** the adapter uses READ COMMITTED, and nested calls join the same adapter connection. Unrelated
  host, JTA or Spring transactions are not joined.

Configure bounded timeouts:
- pgJDBC `connectTimeout` and `socketTimeout`, in seconds.
- PostgreSQL `statement_timeout` and `lock_timeout`, in milliseconds, through a URL-encoded `options` parameter or
  host configuration. For example:

```text
jdbc:postgresql://localhost:5432/orders?currentSchema=jworkflow&connectTimeout=10&socketTimeout=30&options=-c%20statement_timeout=10000%20-c%20lock_timeout=5000
```

For TLS use `sslmode=verify-full` with a trusted CA and matching hostname. See
[pgJDBC TLS](https://jdbc.postgresql.org/documentation/ssl/) and
[connection properties](https://jdbc.postgresql.org/documentation/use/). The loopback Docker example does not test
TLS.

## Retries, claims and delivery

- **Command idempotency:** a complete idempotency key is protected until the outer commit, and a conflicting type
  or content for the same key is rejected. When a commit's outcome is uncertain, retry with the **same** key.
  Writers with different keys still use optimistic locking.
- **No automatic replay:** deadlocks, timeouts and lost acknowledgements do not replay step handlers. External
  effects of a handler can repeat after a crash or a caller's retry.
- **Quarantine:** inbox and timer workers quarantine outcomes that would be unsafe to replay. If quarantining fails,
  that worker pauses in this process and needs an operator to reconcile it.
- **Claims:** they use bounded, ordered `FOR UPDATE SKIP LOCKED` transactions.
  - Every acquisition gets a new opaque token, even for the same worker id.
  - Built-in workers fence dependent workflow, attempt and status writes atomically.
  - An expired token may finish until release or reclaim invalidates it.
  - PostgreSQL rejects owner-only finalization, so custom workers must use the token-aware APIs.
- **SQLite APIs:** the legacy owner-only APIs are weaker, and the old constructors remain. The record components,
  equality and serialization of the claim types now include the token.
- **Custom repositories:** core custom repositories must implement fencing; there is no silent fallback. There is
  no separate in-memory durable inbox or outbox repository.
- **Clocks and leases:** keep worker clocks synchronized, and choose leases longer than the expected work plus
  pauses.
- **Outbox delivery is at least once:** publishing happens outside database transactions. A send followed by a
  crash or a failed recording may send again, so deduplicate at the destination.
- **Observers:** in-process after-commit observers are best effort, not durable delivery.

## Storage

PostgreSQL stores:
- JSON as versioned text
- ids as strings
- binary bodies as `bytea`
- long counters as `bigint`
- all 28 relational `Instant`s as exact `numeric(30,9)` epoch seconds

Times inside JSON stay ISO-8601 strings, and negative epochs and nanoseconds round-trip exactly through
`BigDecimal`. Don't convert authoritative values through `double` or PostgreSQL `timestamp`. For diagnostics (the
numeric value is authoritative; the timestamp display is approximate):

```sql
SELECT id, updated_at, floor(updated_at) AS epoch_second,
       (updated_at-floor(updated_at))*1000000000 AS nanos,
       to_timestamp(updated_at::double precision) AT TIME ZONE 'UTC' AS approximate_utc
FROM jworkflow.workflow_instance ORDER BY updated_at,id LIMIT 20;

SELECT id, COALESCE(next_attempt_at,due_at) AS eligible_at
FROM jworkflow.workflow_timer
WHERE status_value IN ('PENDING','RETRY_SCHEDULED')
  AND COALESCE(next_attempt_at,due_at) <= extract(epoch FROM statement_timestamp())::numeric(30,9)
ORDER BY COALESCE(next_attempt_at,due_at),created_at,id LIMIT 20;
```

- PostgreSQL text rejects raw NUL and enforces `varchar` bounds.
- Relational idempotency keys escape percent and NUL, and the 255-character limit applies after encoding. JSON
  payload encoding is unchanged.
- Exact persisted definition revisions survive a newer registration of the same name and version, and a restart.

## Limits

- **Not supported yet:** automatic durable event starts and tenant partitioning. Tenant-scoped routes are rejected.
- **Bounded:** lazy startup, active and routing pages, and claim and recovery batches. But deep-page scans grow
  with the data.
- **Timelines:** a full timeline loads the instance's entire history. The older time-only event cursor can miss
  events with the same timestamp.
- **Performance validation:** 20,000 snapshots, 100,000 events and 30,000 rows per queue, on a 2-CPU / 1-GiB
  PostgreSQL container with four workers. Every declared ceiling passed. This is not a throughput SLA, nor a memory
  guarantee for arbitrary sizes.
- **Left to deployment validation:** large definition histories, cold storage, failover and network partitions, TLS
  rotation and production capacity.

## Running the PostgreSQL tests

With Docker (or a compatible runtime) available:

```shell
mvn -B -ntp clean verify
mvn -B -ntp -Ppostgres-it clean verify
```

- **What the profile runs:** the ordinary Surefire tests plus the real `*PostgresIT` tests through Failsafe.
  Database unavailability fails the build; it does not skip the tests.
- **Image:** digest-pinned PostgreSQL 17.11 by default; choose another with `-Dpostgres.image=...`.
  Testcontainers 2.0.5 and the migration tools are test-only.
- **Reports:** `target/surefire-reports` and `target/failsafe-reports` in each module. Operational EXPLAIN output
  is in `jworkflow-jdbc/target/pg12-evidence`.

For a hands-on walkthrough (build, migrate, start, restart through the inbox, publish), see the
[PostgreSQL restart demonstration](../../jworkflow-example/README.md#postgresql-restart-demonstration).
