# JWorkflow Workbench

A local web app for drawing jworkflow workflows as blocks, checking them, and wiring them into your Java project.
It runs on your machine (`java -jar`, JDK 21+, Windows or macOS) and opens in your browser.

**Status:** release candidate (through milestone M7). Open manual and macOS evidence is tracked in the
[acceptance ledger](verification/m7.md).

## Try it

From this directory:

```sh
mvn -B -ntp package -DskipTests
java -jar target/jworkflow-workbench-0.1.2-SNAPSHOT.jar samples/claim-routing
```

Your browser opens on the Workbench. Select **Confirm project**, and the
[claim-routing](samples/README.md) workflow appears as blocks. Every workflow from the
[examples](../jworkflow-example/README.md) has a [sample project](samples/README.md) like this one.

The project directory on the command line is only a suggestion. Workbench reads nothing until you confirm it in the
browser.

## How you use it

1. **Confirm a project.** Point Workbench at an existing single-module Maven or Gradle Java project.
   - It detects the build tool, the Java target and the jworkflow-core version, and shows any value it cannot prove
     as *unresolved*.
   - It reads your sources as text only, never running Maven, Gradle or your classes. It proposes `*Event` and
     `*Listener` types and classes implementing `Command`.
   - It does not follow arbitrary build logic or inherited build properties.
2. **Draw the workflow.** The Blockly editor has keyboard insertion, an inspector and an outline.
   - **Save** writes the draft to `.jworkflow/workflow.jworkflow.json`, one workflow per project. An incomplete
     draft can be saved too.
   - Changing your Java sources refreshes discovery automatically.
3. **Check it.** **Generate** validates the blocks, both in the browser (Wasm rules) and with the pinned core.
   - It shows the Groovy read-only. The **Groovy tab** also works the other way: paste Groovy and it becomes blocks.
   - Every step action must be a discovered `Command` or a valid new Java class name, such as `ClaimAssess`.
4. **Wire it in.** Workbench proposes the source changes: a `StepHandler` listener for each step action, and a
   command record for each action that doesn't exist yet.
   - You approve the complete diff as one set. It is applied with a journal and recovery, and the latest set can be
     reverted.
   - The plan is written to `.jworkflow/integration-plan.md`.
   - `.gitignore` changes are shown separately and need their own approval.

The bundled offline user guide is at `/guide.html`, linked in the page footer.

## The terminal

The terminal panel accepts these commands:

| Command | Does |
| --- | --- |
| `/help` | Lists commands and whether they are available |
| `/core` | Shows the pinned core version |
| `/clear` | Deletes the current assistant conversation and starts a new one |
| `/build` | Reviews and runs a confined, offline build without tests |
| `/test` | Reviews and runs the full test suite, confined and offline |
| `/cancel` | Stops the running assistant request (deleting its conversation), or the running build or test |
| `/exit` | Shuts Workbench down |

Unknown slash commands are rejected. Ctrl+C (Cmd+C on macOS) copies the selected text; it does not cancel anything.

**Any other text goes to the assistant**, if `OPENAI_API_KEY` was set when Workbench started and a project is
confirmed.
- **Model:** the fixed `gpt-6-astra` model, over the OpenAI Responses API with `store=false`.
- **What it sees:** only the files and workflow you share in the Assistant panel during this session.
- **What it can do:** propose block edits, which you approve; one Undo reverts them. It has no file-edit tools.
- **History:** conversations are saved in `.jworkflow/conversations/`.

**`/build` and `/test`** run only inside an operating-system sandbox that a self-test has proven for this project in
this session: an AppContainer with a Job Object on Windows, `sandbox-exec` on macOS.
- **Approval:** you approve the exact command each time.
- **Output:** kept in memory only.
- **Limits:** on Windows they support Maven projects only (Gradle builds run outside Workbench), and macOS is not
  yet verified.

## Development

1. From the repository root, install the core snapshot that Workbench pins:
   `mvn -B -ntp -pl jworkflow-core -am install -DskipTests`. Record the revision and the installed core JAR's hash.
2. Build this directory: `./mvnw -B -ntp clean package` (`mvnw.cmd` on Windows; the wrapper pins Maven 3.9.11).

This directory has its own Spring Boot build. It is not a module of the root reactor, and it does not use
`jworkflow-jdbc`. Java 21 is the baseline. Coordinates: `org.jworkflow:jworkflow-workbench:0.1.2-SNAPSHOT`,
package `org.jworkflow.workbench`.

| Task | Command |
| --- | --- |
| Tests | `mvn test` (needs no API key; add `-o` once dependencies are downloaded) |
| Coverage gates | `mvn verify`: line ≥ 80% **and** branch ≥ 80%, on Workbench code only. Required for final MVP acceptance, not every milestone |
| Frontend | `npm ci --ignore-scripts`, `npm run vendor`, `npm test` |
| Real-browser suite | `mvn -Dtest=BrowserSmokeIT test` (installed Chrome; `WORKBENCH_BROWSER=msedge` for Edge) |
| JAR smoke test | After `package`: `node scripts/jar-smoke.mjs`. It runs the JAR from a path with spaces and Unicode, on Chrome (`/exit`) and Edge (tab close). Needs `npm rebuild node-pty` once after `npm ci --ignore-scripts` |
| Release | `node scripts/release.mjs` (output in `target/release/`) |
| Sample projects | `mvn test -Dtest=ExampleSamplesTests -Dworkbench.samples.update=true` regenerates [`samples/`](samples/README.md) |

The xterm.js assets are committed with their MIT license, so users need neither Node nor a CDN.

On Windows the `java` launcher passes arguments through the ANSI code page. A JAR or project path with characters
outside it (for example `漢字`) fails or is mangled, so run from inside that folder with relative paths:
`java -jar jworkflow-workbench.jar .`.

## Security and limits

- **Network:** the backend binds IPv4 loopback on an ephemeral port and opens the default browser once it is ready.
- **Sign-in:** a one-use bootstrap travels in the URL fragment. The page removes it immediately and exchanges it
  for a session credential, which is sent in WebSocket headers, never in a query string.
- **Fallback:** fallback links go only to an interactive console, never to redirected application logs.
  `--workbench.browser.enabled=false` offers the console link without opening a browser.
- **One browser session:** one authenticated socket owns the backend.
  - A page refresh has 5 seconds to reconnect, heartbeat loss times out after 20 seconds, and an unclaimed launch
    expires after 120 seconds. Clean-up checks run every second.
  - These are implementation values, not approved product limits.
- **Frontend:** it removes terminal control characters and bounds scrollback. The CSP allows scripts and
  connections only from this origin. xterm's grid needs inline *styles*, but inline scripts stay forbidden.
- **Remembered project:** the last-project preference only suggests a path; it never opens a project or reads its
  sources.
- **Assistant adapter:** `ResponsesChatModel` is the only model adapter. It reads the API key only when it sends a
  request, and never contacts the provider at startup.

The MVP ships as a runnable JAR, qualified on Windows x64 and macOS Apple Silicon with Chrome and Edge. Native
packaging was retired on October 3, 2026.

## Evidence and requirements

- Requirements: [`docs/current-projects/jworkflow-workbench-prd.md`](../docs/current-projects/jworkflow-workbench-prd.md),
  confirmed by the owner as authoritative.
- Milestone evidence: [M1](verification/m1.md) (including open prerequisites), [M3](verification/m3.md),
  [M4](verification/m4.md), [M5](verification/m5.md), [M6](verification/m6.md), and [M7](verification/m7.md).
- [Native acceptance](verification/native-acceptance.md) is kept as M1 history. [WB-04](verification/wb-04.md)
  removed the native build and records the JAR evidence.
