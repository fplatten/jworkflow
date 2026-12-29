/**
 * Runnable examples, one per jworkflow capability. Every workflow is defined in the Groovy DSL under
 * {@code src/main/groovy/workflows}; each class has a {@code main} method and a matching test.
 *
 * <p>Two engine behaviours shape these examples:
 * <ul>
 *   <li>A started instance waits at its start node. A step runs when the instance receives a signal (or an
 *       event routed to it), so each example drives its workflow with explicit signals.</li>
 *   <li>Explicit routing ({@code route(...)}), queries and the injected {@link java.time.Clock} need a durable
 *       engine, so those examples use a file-backed SQLite database in a temporary directory.</li>
 * </ul>
 */
package org.jworkflow.example.capabilities;
