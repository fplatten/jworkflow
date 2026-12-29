# Workbench sample projects

Each folder is a small Maven project holding one workflow from
[`jworkflow-example`](../../jworkflow-example/README.md#capability-examples), already saved as a Workbench Blockly
draft in `.jworkflow/workflow.jworkflow.json`. Open one to see the workflow as blocks and to try the Workbench on a
real workflow.

The drafts come from the Workbench's own Groovy-to-blocks converter, so a sample shows exactly what you would get by
pasting `jworkflow-example/src/main/groovy/workflows/<name>.groovy` into the editor's Groovy tab.

## Open a sample

From `jworkflow-workbench`:

```sh
mvn -B -ntp package -DskipTests
java -jar target/jworkflow-workbench-0.1.0-SNAPSHOT.jar samples/claim-routing
```

Select **Confirm project**. The blocks appear in the editor. Use the Groovy tab to see the generated DSL and
**Generate** to validate it. Each project holds only one workflow, so restart with another folder to see the next.

## Samples

| Sample | Example class | What the blocks show |
|---|---|---|
| `account-opening` | `ListenersAndEventStartExample` | `start when:` event, listener `run` steps |
| `claim-routing` | `GatewayBranchingExample` | Exclusive gateway: `eq`, `contains`, a predicate with arguments, `gt`, `ne`, `otherwise` |
| `credit-check` | `SubWorkflowExample` | The child workflow called by `loan-application`: steps, a wait and a gateway |
| `discount-policy-v1` | `DefinitionLifecycleExample` | Version 1 of a policy workflow |
| `discount-policy-v2` | `DefinitionLifecycleExample` | Version 2, with the same engine id |
| `document-review` | `QueriesExample` | A step and a wait with a timeout |
| `expense-approval` | `DefinitionStylesExample`, `PropertiesConfigurationExample` | A step and a wait |
| `invoice-processing` | `StepHandlersExample`, `ObservabilityExample` | Success and failure routes |
| `loan-application` | `SubWorkflowExample` | Sub-workflow call with pinned version, input mapping and both routes |
| `order-dispatch` | `InboxOutboxExample` | A single step fed by the inbox |
| `order-fulfillment` | `OrderFulfillmentExample` (the original order example) | `start when:`, listener `run` steps, `retry`, timeouts and a wait |
| `order-packing` | `ForkJoinExample` | Fork with two branches and a join that emits an event |
| `payment-capture` | `RetryAndRecoveryExample` | `retry` with backoff, `onFailure` |
| `payment-reminders` | `BoundedLoopExample` | `loop` with a condition and `maxIterations`, and a gateway |
| `shipment-tracking` | `EventCorrelationExample`, `EventRedactionExample` | Waits with `correlateBy` |
| `subscription` | `WorkflowCommandsExample` | Two waits, driven by commands |
| `support-ticket` | `TimeoutsExample` | Emit-only, `goTo` and wait timeouts |
| `trial-period` | `DurableRestartExample` | A 14-day wait timeout |
| `welcome-pack` | `ListenersAndEventStartExample` | The workflow started by a listener event |

## Action names

Step actions are written as Java class names, such as `AssessClaim`. In a project, **Generate** requires each action
to be a discovered `Command` class or a name it can create as one, and rejects dotted names like `claim.assess`
(`ACTION_UNKNOWN`) even though the engine accepts them. Every sample generates cleanly.

## Keeping the samples in step

`src/test/java/org/jworkflow/workbench/ExampleSamplesTests.java` checks four things:

- Every example converts to blocks.
- Every sample still describes the same workflow as its example.
- Generate accepts every sample's blocks.
- Each copy opens through `ProjectWorkspace` and Generate reports it `ready`.

After changing an example, regenerate:

```sh
mvn -B -ntp test -Dtest=ExampleSamplesTests -Dworkbench.samples.update=true
```

Block ids are random, so regenerating changes every draft file even when the workflow is unchanged.
