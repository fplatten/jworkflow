# jworkflow

[![Durable backend contracts](https://github.com/fplatten/jworkflow/actions/workflows/postgresql.yml/badge.svg?branch=main)](https://github.com/fplatten/jworkflow/actions/workflows/postgresql.yml)

jworkflow is a workflow engine you embed in a Java 17+ application. You describe a process (steps, waits for
events, timeouts, branches) in a small Groovy DSL or with a Java builder. The engine moves each running instance
through it as your code sends it commands and events.

- **Runs in memory** for tests and short-lived processes, or **durably on SQLite or PostgreSQL**, so a workflow can
  wait for days and survive restarts.
- **No framework required:** no Spring, message broker, Flyway or Liquibase at runtime.
- **Status:** version `0.1.0`, the first release. The JARs are attached to the
  [GitHub release](https://github.com/fplatten/jworkflow/releases/tag/v0.1.0); they are not on Maven Central.

## How it works

```text
  start("expense-approval")        signal "expense.submitted"        signal "expense.approved"
            │                                 │                                  │
            ▼                                 ▼                                  ▼
     ┌─────────────┐   your handler   ┌───────────────────┐   event arrives   ┌──────────┐
     │   submit    │ ───────────────► │  awaitApproval    │ ────────────────► │ approved │
     │   (step)    │  SubmitExpense   │  (wait for event) │  payload merged   │  (end)   │
     └─────────────┘                  └───────────────────┘   into variables  └──────────┘
```

| Term | Meaning |
| --- | --- |
| **Definition** | The process, as an immutable graph of named nodes. |
| **Instance** | One run of a definition, identified by a business key such as `exp-42`, with its own variables. |
| **Step** | A node that runs your code: a `StepHandler` registered for the step's action. |
| **Signal / event** | How the outside world moves an instance on. A signal runs the current step, or completes a wait. |
| **Snapshot** | The instance's current node, status and variables. |

A new instance waits at its start node. It moves only when it receives a signal, a routed event or a timer, and
after each move it carries on until it reaches a node that has to wait again.

## Quick start

Add the core module (build it locally with `mvn install` first):

```xml
<dependency>
    <groupId>org.jworkflow</groupId>
    <artifactId>jworkflow-core</artifactId>
    <version>0.1.0</version>
</dependency>
```

Describe the workflow in `src/main/resources/workflows/expense-approval.groovy`:

```groovy
workflow("expense-approval") {
    version "1.0.0"
    correlateBy "expenseId"
    start at: "submit"

    step("submit") {
        action "SubmitExpense"
        onSuccess goTo: "awaitApproval"
    }

    waitFor("awaitApproval") {
        event "expense.approved"
        correlateBy "expenseId"
        then goTo: "approved"
    }

    end("approved")
}
```

Run it:

```java
try (WorkflowEngine engine = WorkflowEngine.builder()
        .definitions(new ClasspathWorkflowDefinitionSource(List.of("workflows/expense-approval.groovy")))
        .stepHandler("SubmitExpense", context -> {
            System.out.println("  handler: submitting " + context.variables().get("expenseId"));
            return StepResult.success(Map.of("submitted", true));
        })
        .build()) {

    WorkflowInstanceId id = engine.start("expense-approval", "exp-42",
            Map.of("expenseId", "exp-42", "amount", 120));
    print("started", engine.snapshot(id));

    engine.signal(id, signal("expense.submitted", Map.of()));
    print("submitted", engine.snapshot(id));

    engine.signal(id, signal("expense.approved", Map.of("approvedBy", "dana")));
    print("approved", engine.snapshot(id));
}

static WorkflowSignal signal(String event, Map<String, Object> payload) {
    return new WorkflowSignal(event, "exp-42", null, "exp-42", Instant.now(), Map.of(),
            payload.isEmpty() ? EventMessage.empty() : EventMessage.json(payload));
}
```

Output (`print` shows the snapshot's state, status and variables):

```text
started: state=submit status=RUNNING variables={amount=120, expenseId=exp-42}
  handler: submitting exp-42
submitted: state=awaitApproval status=RUNNING variables={amount=120, expenseId=exp-42, submitted=true}
approved: state=approved status=COMPLETED variables={amount=120, approvedBy=dana, expenseId=exp-42, submitted=true}
```

- The first signal ran the `submit` step's handler, and the handler's result was added to the variables.
- The wait completed when `expense.approved` arrived, and its payload (`approvedBy`) was merged in.
- An instance that is waiting reports `RUNNING`. It is `COMPLETED` once it reaches an end node.

## Make it durable

Switch the engine to SQLite (add `jworkflow-jdbc` and `org.xerial:sqlite-jdbc`). The same workflow now survives a
restart. The second engine below registers no definition and no handler: it reads the definition and the waiting
instance back from the database.

```java
// First process: start the expense, submit it, shut down.
try (WorkflowEngine engine = WorkflowEngine.builder()
        .type(WorkflowEngine.Type.SQLITE)
        .jdbcUrl("jdbc:sqlite:var/expenses.sqlite")
        .initialize()
        .definitions(new ClasspathWorkflowDefinitionSource(List.of("workflows/expense-approval.groovy")))
        .stepHandler("SubmitExpense", context -> StepResult.success(Map.of("submitted", true)))
        .build()) {
    id = engine.start("expense-approval", "exp-42", Map.of("expenseId", "exp-42"));
    engine.signal(id, signal("expense.submitted", Map.of()));
    System.out.println("before restart: " + engine.snapshot(id).state());
}

// Later, in another process: the approval arrives.
try (WorkflowEngine engine = WorkflowEngine.builder()
        .type(WorkflowEngine.Type.SQLITE)
        .jdbcUrl("jdbc:sqlite:var/expenses.sqlite")
        .build()) {
    System.out.println("after restart:  " + engine.snapshot(id).state());
    engine.signal(id, signal("expense.approved", Map.of("approvedBy", "dana")));
    WorkflowSnapshot done = engine.snapshot(id);
    System.out.println("finished:       " + done.state() + " " + done.status());
}
```

```text
before restart: awaitApproval
after restart:  awaitApproval
finished:       approved COMPLETED
```

Each command is one database transaction: the new state, the workflow events, timers and outgoing messages are
committed together. See [how durable execution works](docs/guide/durability.md), and [PostgreSQL](docs/guide/postgresql.md)
for the PostgreSQL engine.

## What a workflow can do

Each fragment comes from a runnable example in [`jworkflow-example`](jworkflow-example/README.md#capability-examples).

**Retry, then fail over.** Retry a step automatically, and route failures somewhere useful
([payment-capture](jworkflow-example/src/main/groovy/workflows/payment-capture.groovy)):

```groovy
step("capturePayment") {
    action "CapturePayment"
    retry maxAttempts: 3, backoff: "PT30S"
    onSuccess goTo: "sendReceipt"
}
step("sendReceipt") {
    action "SendReceipt"
    onSuccess goTo: "completed"
    onFailure goTo: "completedWithoutReceipt"
}
```

**Timeouts.** Move on, announce a breach and stay put, or both
([support-ticket](jworkflow-example/src/main/groovy/workflows/support-ticket.groovy)):

```groovy
timeout "PT4H", emit: "ticket.sla_breached"                  // publish an event, stay in the step
timeout "P2D", goTo: "autoClosed"                            // give up waiting
timeout "PT8H", goTo: "escalated", emit: "ticket.escalated"  // both
```

**Decide.** The first matching route wins
([claim-routing](jworkflow-example/src/main/groovy/workflows/claim-routing.groovy)):

```groovy
gateway("route", type: "exclusive") {
    when variable: "suspectedFraud", eq: true, goTo: "fraudInvestigation"
    when variable: "flags", contains: "legal", goTo: "legalReview"
    when predicate: "isLongStandingCustomer", arguments: [minimumYears: 5], goTo: "fastTrack"
    when variable: "amount", gt: 10000, goTo: "seniorAdjuster"
    otherwise goTo: "standardHandling"
}
```

A `predicate` is a Java function you register with `branchPredicate(name, (variables, arguments) -> ...)`.

**Loop, with a limit** ([payment-reminders](jworkflow-example/src/main/groovy/workflows/payment-reminders.groovy)):

```groovy
loop("remind") {
    whileCondition variable: "paid", eq: false
    maxIterations 3
    doStep "sendReminder"
    then goTo: "closeOut"
}
```

**Fork and join.** Entering the fork publishes a `branch.started` event per branch. Your workers do the work and
report back, and the join waits for the required branches
([order-packing](jworkflow-example/src/main/groovy/workflows/order-packing.groovy)):

```groovy
fork("prepare") {
    branch "pick", goTo: "pickItems"
    branch "invoice", goTo: "issueInvoice"
    join "packed", whenComplete: ["pick", "invoice"], goTo: "ship", emit: "order.packed"
}
```

**Call another workflow.** The child runs to completion inside the call
([loan-application](jworkflow-example/src/main/groovy/workflows/loan-application.groovy)):

```groovy
subWorkflow("checkCredit") {
    workflow "credit-check", version: "1"
    input variable: "creditScore", as: "score"
    onSuccess emit: "credit.approved", goTo: "approved"
    onFailure emit: "credit.rejected", goTo: "referred"
}
```

**Start on an event, call your objects.** Instead of a step handler, a step can call a method on a listener object
you register with `listener("identityListener", object)`
([account-opening](jworkflow-example/src/main/groovy/workflows/account-opening.groovy)):

```groovy
start when: "account.requested"

step("verifyIdentity") {
    on "account.requested"
    run { event, context -> context.listener("identityListener").verify(event) }
    then waitFor "kyc.verified", goTo: "openAccount"
}
```

The [DSL reference](docs/guide/dsl-reference.md) lists every construct. The Groovy is parsed and checked against an
allow-list, never executed. Naming conventions:
- **Event names** are `subject.past_tense`, such as `order.created`: one dot, lowercase letters, digits and
  underscores.
- **Actions** are best written as Java class names, such as `CapturePayment`, which
  [Workbench](jworkflow-workbench/README.md) needs in order to generate a command per action.

Prefer Java? `WorkflowDefinitionBuilder` builds the same model:

```java
WorkflowDefinition definition = WorkflowDefinitionBuilder.workflow("expense-approval")
        .version("1.0.0")
        .startAt("submit")
        .step("submit", step -> step.action("SubmitExpense").onSuccess("awaitApproval"))
        .waitFor("awaitApproval", wait -> wait.event("expense.approved").correlateBy("expenseId").then("approved"))
        .end("approved")
        .build();
```

## Commands

Every operation is also a command object: `StartWorkflowCommand`, `SignalWorkflowCommand`, `CancelWorkflowCommand`,
`ResumeWorkflowCommand` and `RetryFailedStepCommand`. They return typed results:

```java
engine.cancel(new CancelWorkflowCommand(id,
        WorkflowCommandMetadata.defaults("expense-approval", null, id, "exp-42")));
```

Give a command an idempotency key, and sending it again returns the original result instead of acting twice. See
[WorkflowCommandsExample](jworkflow-example/src/main/java/org/jworkflow/example/capabilities/WorkflowCommandsExample.java).

## Talking to other systems

Durable engines come with an **inbox** and an **outbox**:
- **Inbox:** stores incoming messages once, ignoring duplicates, and turns each into commands.
- **Outbox:** commits outgoing workflow events with the workflow change, then publishes them, retrying until they
  succeed or are dead-lettered.

```java
try (JdbcWorkflowEngine engine = (JdbcWorkflowEngine) WorkflowEngine.builder()
        .type(WorkflowEngine.Type.SQLITE)
        .jdbcUrl("jdbc:sqlite:var/jworkflow.sqlite")
        .initialize()
        .definitions(new ClasspathWorkflowDefinitionSource(List.of("workflows/expense-approval.groovy")))
        .setting("outbox.destination.workflow.completed", "finance")
        .build();
     JdbcOutboxApplication outbox = engine.outbox(Map.of(
             "finance", message -> financeApi.send(message),        // workflow.completed events
             "workflow.events", message -> auditLog.write(message)  // everything else
     ));
     JdbcInboxApplication inbox = engine.inbox(message -> List.of(
             new StartWorkflowCommand("expense-approval", null, message.correlationId(),
                     Map.of("expenseId", message.correlationId()), null)))) {
    outbox.start();
    inbox.start();
    // inbox.accept(...) stores an external message; duplicates (same source and id) are ignored.
}
```

Delivery is **at least once**, so make receivers idempotent. Workers, settings, leases and recovery are covered in
[operations](docs/guide/operations.md).

## Queries, observing and redaction

Durable engines answer questions about running workflows:

```java
WorkflowQueryService queries = engine.queries();

Optional<WorkflowDetail> expense = queries.findByBusinessKey("expense-approval", "exp-42");
WorkflowTimeline history = queries.timeline(id);                // events the engine recorded
List<WorkflowInstanceSummary> failed = queries.failed(100);
List<PendingTimerView> timers = queries.pendingTimers(100);
List<OutboxStateView> undelivered = queries.pendingOutbox(100); // includes dead letters
```

Every engine can report lifecycle events, and keep sensitive data out of history and messages:

```java
WorkflowEngine engine = WorkflowEngine.builder()
        .lifecycleObserver(event -> System.out.println(event.type() + " " + event.workflowKey() + " " + event.state()))
        .eventCapturePolicy(new FilteringEventCapturePolicy(
                Set.of("authorization", "cookie"),   // headers to drop
                Set.of("secret"),                    // message attributes to drop
                true))                               // and redact payloads
        .build();
```

Engines can also be configured from a `Properties` file (`jworkflow.engine.type=sqlite`, `jworkflow.jdbc.url=...`,
`jworkflow.setting.<name>=...`) with `WorkflowEngine.builder().properties(properties)`.

## Engines

| Engine | Module | Use it for |
| --- | --- | --- |
| `IN_MEMORY` (default) | `jworkflow-core` | Tests and processes that don't need to survive a restart |
| `SQLITE` | `jworkflow-jdbc` + `org.xerial:sqlite-jdbc` | Embedded and single-node applications |
| `POSTGRESQL` | `jworkflow-jdbc` + `org.postgresql:postgresql` | Shared databases and multiple workers ([details](docs/guide/postgresql.md)) |

Explicit event routing with `route(...)`, queries, the inbox and the outbox need a durable engine. On the in-memory
engine, signal instances directly.

## Repository

| Directory | What's in it |
| --- | --- |
| [`jworkflow-core`](jworkflow-core) | Definitions, DSL compiler, commands, in-memory engine, query and messaging APIs |
| [`jworkflow-jdbc`](jworkflow-jdbc) | SQLite and PostgreSQL engines, schema migrations, inbox/outbox workers |
| [`jworkflow-example`](jworkflow-example/README.md) | One runnable example per feature, plus an order-fulfillment application |
| [`jworkflow-workbench`](jworkflow-workbench/README.md) | A local web app for drawing workflows as blocks (separate build) |

Build and test (JDK 17+, Maven 3.8+):

```shell
mvn clean install                         # all modules, with tests
mvn -B -ntp clean verify                  # also checks Javadoc (warnings fail the build)
mvn -B -ntp -Ppostgres-it clean verify    # adds PostgreSQL tests (needs Docker)
```

Each module's `target/` then holds its JAR, `-sources.jar` and `-javadoc.jar`, with the API reference in
`target/reports/apidocs/index.html`. CI tests Java 17 and 21, and PostgreSQL 16, 17 and 18. Sonar reads its server
from `-Dsonar.host.url=...` or `SONAR_HOST_URL`.

## Documentation

| Guide | Covers |
| --- | --- |
| [Groovy DSL reference](docs/guide/dsl-reference.md) | Every construct, the validation rules and limits |
| [How durable execution works](docs/guide/durability.md) | Transactions, variables, SQLite setup, inbox/outbox, guarantees |
| [PostgreSQL](docs/guide/postgresql.md) | Tested versions, connections, migrations, storage, limits |
| [Operations](docs/guide/operations.md) | Background workers, settings, migrations, leases and recovery |
| [Threading and lifecycle](docs/guide/threading-and-lifecycle.md) | Which thread runs your code, closing engines |
| [Supported API](docs/guide/supported-api.md) | What semantic versioning covers from 0.1.0 |
| [Persisted data format](docs/guide/persisted-data-format.md) | How values are stored |
| [Upgrading](docs/guide/upgrading.md) and the [changelog](CHANGELOG.md) | Changes between versions |

## License

Apache License 2.0.
