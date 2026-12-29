# jworkflow guides

- [How durable execution works](durability.md): transactions, variables, SQLite setup, inbox/outbox and the
  guarantees the durable engines give.
- [PostgreSQL](postgresql.md): tested versions, connections, migrations, storage and limits.
- [Supported API](supported-api.md): the types covered by semantic versioning, and what `internal` means.
- [Operations](operations.md): background workers, settings, schema migrations, leases and recovery.
- [Threading and lifecycle](threading-and-lifecycle.md): which threads run your code, closing engines and workers,
  the process-wide engine.
- [Groovy DSL reference](dsl-reference.md): every supported construct, validation rules and limits.
- [Persisted data format](persisted-data-format.md): JSON values, number types, timestamps and other storage encodings.
- [Upgrading](upgrading.md): schema changes, newly rejected definitions and behaviour changes.

See also the [project README](../../README.md), the [changelog](../../CHANGELOG.md) and the
[example module](../../jworkflow-example/README.md).
