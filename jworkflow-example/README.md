# jworkflow examples

Runnable code for every jworkflow feature. There are three parts:

- **Capability examples:** one small, self-contained program per feature, each with a test.
- **An order-fulfillment application:** shows how to keep workflow code out of your domain code.
- **A PostgreSQL restart demonstration:** a durable workflow surviving separate JVMs against a real database.

## Run an example

Every example is a JUnit test as well as a `main` class. Run them all:

```shell
mvn -B -ntp -pl jworkflow-example -am verify
```

Or run one and read what it logs:

```shell
mvn -B -ntp -pl jworkflow-example -am package -DskipTests org.apache.maven.plugins:maven-dependency-plugin:3.6.1:copy-dependencies -DincludeScope=runtime -DoutputDirectory=target/dependency

# Linux / macOS
java -cp "jworkflow-example/target/classes:jworkflow-example/target/dependency/*" org.jworkflow.example.capabilities.TimeoutsExample
# Windows
java -cp "jworkflow-example/target/classes;jworkflow-example/target/dependency/*" org.jworkflow.example.capabilities.TimeoutsExample
```

## Capability examples

The classes are in `org.jworkflow.example.capabilities`, and their workflows are Groovy files in
[`src/main/groovy/workflows`](src/main/groovy/workflows). SQLite examples use a temporary database.

**Defining workflows**

| Example | Shows | Workflow |
|---|---|---|
| `DefinitionStylesExample` | The same workflow in Groovy and with `WorkflowDefinitionBuilder`: equal model, equal checksum | `expense-approval` |
| `DefinitionLifecycleExample` | Two versions side by side; a broken replacement is rejected and the last good one kept; reading DSL errors | `discount-policy-v1`, `-v2` |
| `PropertiesConfigurationExample` (SQLite) | An engine built from a `.properties` file, and the process-wide `buildAndSetInstance()` / `instance()` | `expense-approval` |

**Moving through a workflow**

| Example | Shows | Workflow |
|---|---|---|
| `StepHandlersExample` | `StepHandler`, `StepContext`, `StepResult` success and failure; a throwing handler takes the failure route | `invoice-processing` |
| `GatewayBranchingExample` | `eq`, `contains`, `gt`, `ne`, a registered predicate with DSL arguments, `otherwise` | `claim-routing` |
| `BoundedLoopExample` | A loop that exits on its condition, and one that stops at `maxIterations` | `payment-reminders` |
| `ForkJoinExample` | `branch.started` events, join signals carrying `forkExecutionId`, stale fork ids ignored | `order-packing` |
| `SubWorkflowExample` | A pinned child version and input mapping; completed, failed and would-wait children | `loan-application`, `credit-check` |
| `ListenersAndEventStartExample` | `start when:`, steps that call listener objects, listeners publishing events | `account-opening`, `welcome-pack` |
| `WorkflowCommandsExample` | Start, signal, cancel and resume commands; idempotency keys; the typed command exceptions | `subscription` |

**Time and failure** (SQLite)

| Example | Shows | Workflow |
|---|---|---|
| `RetryAndRecoveryExample` | `retry` with backoff, `onFailure`, and an operator's `RetryFailedStepCommand` on a FAILED workflow | `payment-capture` |
| `TimeoutsExample` | An emit-only SLA timeout, a wait timeout, and a step timeout with `goTo` plus `emit` | `support-ticket` |
| `DurableRestartExample` | Three engine lifetimes on one database: reload without registering, and a 14-day timer firing later | `trial-period` |

**Integration and operations** (SQLite unless noted)

| Example | Shows | Workflow |
|---|---|---|
| `EventCorrelationExample` | `route(...)` by instance id, business key and correlation id; ambiguous routes; fan-out | `shipment-tracking` |
| `InboxOutboxExample` | Inbox dedup, translation, dead-letter and reprocess; outbox destinations, retry, dead-letter and republish | `order-dispatch` |
| `QueriesExample` | `findByBusinessKey`, `failed`, `stuck`, pending waits, timers and outbox, `timeline`, a projection | `document-review` |
| `EventRedactionExample` | The three capture policies, compared on stored inbox messages and variables | `shipment-tracking` |
| `ObservabilityExample` (in-memory) | Custom, metrics and `System.Logger` observers; a failing observer cannot change state | `invoice-processing` |

Every workflow is also a [Workbench sample project](../jworkflow-workbench/samples/README.md), so you can see it
drawn as blocks.

### Good to know

- **A started instance waits at its start node.** Its first step runs when it receives a signal or a routed event,
  so the examples drive their workflows with explicit signals.
- **Some features need a durable engine.** `route(...)` and queries do, so those examples use SQLite.
- **Timers don't sleep.** The timer examples advance an `ExampleClock` passed to `builder.clock(...)`; every engine
  type uses that clock.
- **Transition events are published.** A step's `onSuccess` / `then waitFor` event is published when a handler
  completes the step.
- **In-memory `publish(...)` is asynchronous.** It is processed on the engine's event thread, so the listener
  example waits for the result.
- **Actions are Java class names** (`AssessClaim`, `CapturePayment`). The engine accepts any name, but the Workbench
  generates a `Command` record per action.

## The order-fulfillment application

`OrderFulfillmentExample` shows an application using jworkflow without letting workflow events leak into client or
domain code:

```text
client ──► CreateOrderCommand ──► application service ──► order.created event
workflow event ──► listener ──► application command ──► application service ──► workflow event
```

| Package | Role |
|---|---|
| `org.jworkflow.example.domain` | The order model, with no jworkflow dependency |
| `...application.command` / `...application.result` | Commands the application accepts and the results it returns |
| `...application.service` | Handles commands; never publishes workflow events |
| `...application.port` | The command-facing port clients use |
| `...infrastructure.workflow` | The anti-corruption boundary. Listeners turn workflow events into commands, and a dispatcher turns results back into events |

`OrderFulfillmentExample` is the composition root, the only place where application and infrastructure objects are
wired together. The workflow is [`order-fulfillment.groovy`](src/main/groovy/workflows/order-fulfillment.groovy).
Related tests: `ParallelOrderRoutingExampleTest` and `DurableOrderRestartExampleTest`.

## PostgreSQL restart demonstration

Needs JDK 17 or 21, Maven 3.9.6 and Docker. From the repository root:

```shell
./jworkflow-example/demo-postgresql.sh       # Linux / macOS
./jworkflow-example/demo-postgresql.ps1      # Windows PowerShell
```

The script builds the modules and starts a throwaway PostgreSQL 17.11 container on a random loopback port. It then
runs each phase below in a **separate JVM**:

| Phase | What happens |
|---|---|
| `init` | Applies the built-in migrations. Running it again changes nothing. |
| `start` | Registers the order definition and starts `order-1001`, which waits for approval (RUNNING). Stores an unprocessed approval message in the inbox. |
| `status` | Replays the original start command: the same instance and revision, still RUNNING. |
| `resume` | Reloads the stored definition without registering it, processes the inbox message, and completes the order. |
| `status` | The same original result, now showing COMPLETED. |
| `publish` | Prints the stable message ids from the outbox. A second `publish` prints zero. |

At the end, SQL shows one COMPLETED workflow, one PROCESSED inbox message and PUBLISHED outbox rows.

Notes:
- **Secrets:** the password is generated into the process environment and never printed or committed. Docker
  administrators can see container environments, so use a secret manager in real deployments.
- **Clean-up:** the script removes only its own container, in `finally`, and restores your environment. Pass
  `--skip-build` (`-SkipBuild` in PowerShell) only after a successful build.
- **Publishing:** the publisher writes ids to stdout; it is not a broker. Printing isn't transactional, so a crash
  between printing and recording can print a message again. Real destinations deduplicate on the stable message id.
- **Schema:** the demo uses one fixed order and consumes the schema's inbox and outbox. Never point it at a shared
  application schema.
- **Order of phases:** run `start` before `status`, which reconciles the original start command.

### Against your own database

Use a dedicated, pre-provisioned database and schema, with credentials from your environment or secret provider:

```shell
# Linux / macOS. Also set JWORKFLOW_JDBC_USERNAME and JWORKFLOW_JDBC_PASSWORD.
export JWORKFLOW_JDBC_URL='jdbc:postgresql://localhost:5432/orders?currentSchema=jworkflow&connectTimeout=10&socketTimeout=30&options=-c%20statement_timeout=10000%20-c%20lock_timeout=5000'
./jworkflow-example/run-postgresql.sh --build init
for phase in start status resume status publish publish; do ./jworkflow-example/run-postgresql.sh "$phase"; done
```

```powershell
# Also set JWORKFLOW_JDBC_USERNAME and JWORKFLOW_JDBC_PASSWORD.
$env:JWORKFLOW_JDBC_URL = 'jdbc:postgresql://localhost:5432/orders?currentSchema=jworkflow&connectTimeout=10&socketTimeout=30&options=-c%20statement_timeout=10000%20-c%20lock_timeout=5000'
./jworkflow-example/run-postgresql.ps1 -Build -Phase init
foreach ($phase in 'start','status','resume','status','publish','publish') { ./jworkflow-example/run-postgresql.ps1 -Phase $phase }
```

Run `init` only as the built-in migration owner, with DDL rights. If Flyway or Liquibase owns the schema, skip
`init` and run the phases with DML-only runtime credentials. Never switch migration owners, and never initialize
with a restricted runtime account. See [PostgreSQL](../docs/guide/postgresql.md) for configuration, resource paths,
privileges and TLS; loopback Docker does not test production TLS.

Without the scripts (no Maven Local install needed):

```shell
mvn -B -ntp package org.apache.maven.plugins:maven-dependency-plugin:3.6.1:copy-dependencies -DincludeScope=runtime -DexcludeArtifactIds=sqlite-jdbc -DoutputDirectory=target/dependency
# Linux / macOS
java -cp "jworkflow-example/target/classes:jworkflow-jdbc/target/classes:jworkflow-jdbc/target/dependency/*" org.jworkflow.example.PostgresqlOrderExample start
# Windows
java -cp "jworkflow-example/target/classes;jworkflow-jdbc/target/classes;jworkflow-jdbc/target/dependency/*" org.jworkflow.example.PostgresqlOrderExample start
```

The scripts exclude any stale `sqlite-jdbc` jar from the classpath; with the manual command, use a fresh build
directory. The runtime dependencies contain no migration tool or pool.

### Automated tests

```shell
mvn -B -ntp -Ppostgres-it clean verify
mvn -B -ntp -pl jworkflow-jdbc -am -Ppostgres-it -Dit.test=MigrationsPostgresIT -Dfailsafe.failIfNoSpecifiedTests=false verify
```

- **`DurableOrderPostgresIT`:** runs the inbox, restart and outbox assertions against a real disposable server.
  `DurableOrderInboxRestartScenario` also runs on SQLite.
- **The migration tests:** run the built-in, Flyway 13.7.0 (with the PostgreSQL module) and Liquibase 4.29.2 owners.
  They compare the resulting catalogs, rerun each owner, and exercise restricted runtime privileges.
- **Failures:** a database that fails to start fails the build, rather than skipping the tests. The examples don't
  replace the full concurrency and recovery contracts.
