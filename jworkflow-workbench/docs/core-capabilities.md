# Pinned core capability mapping for M2

Profile: `org.jworkflow:jworkflow-core:0.1.1-SNAPSHOT`. This document describes only mappings exercised by `CoreMappingTests`; it does not expose every core construct in the M3 palette.

| Workbench concept | Pinned-core contract | Semantics proved now |
| --- | --- | --- |
| Sequence | `WorkflowDefinitionBuilder.step(...).onSuccess(target)` | Runtime `success` transition targets the next node. |
| Failure | `StepResult.failure(code, message)` plus `.onFailure(target)` | A failed action carries no implicit variables and follows the configured `failure` transition. |
| Two-way branch | `.branch(...)`, one conditional transition and `.otherwise(target)` | Runtime variable condition selects the conditional target; otherwise is represented by the transition without a condition. |
| Action | `.step(...).action(name)` | Action is a symbolic handler name. Workbench does not execute it or invent actions. |

Values supplied to `StepResult` use the core's `Map<String,Object>` variable contract. Exact JSON-compatible scalar/reference rules and additional core constructs are resolved when M3 exposes their blocks. Events, listeners and application commands discovered from project Java are source bindings; listeners are proposed as event-to-command translators, while service dispatch remains user wiring.

Execution trigger (M3 finding): a started instance waits at its first step. The in-memory engine runs a step's registered handler when the instance receives a signal or event; it does not run on start. `WorkflowGenerationServiceTests` proves generated definitions with this model: success, both branch outcomes at a decimal boundary, and failure routing. The M4 integration plan must therefore tell users to publish or signal the event that drives each step. M4 confirmed that each sequential step needs its own signal: `SourceIntegrationTests` used two signals for a two-step workflow. Generated listeners are registered with `WorkflowEngineBuilder.stepHandler(action, listener)`; the handler's `StepResult` drives `onSuccess`/`onFailure`.
