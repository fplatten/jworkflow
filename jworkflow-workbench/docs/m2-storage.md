# M2 storage and discovery contracts

The confirmed project contains at most one Workbench workflow document at `.jworkflow/workflow.jworkflow.json`. Saves write a same-directory temporary file and replace the document. The client supplies the last read SHA-256; an external change returns a conflict instead of overwriting it. Schema version 1 uses stable `documentId`, monotonic `revision`, separate user version and engine ID, confirmed Java package/output directory, and an opaque Blockly object. Unknown schema versions are retained byte-for-byte and cannot be saved by this version.

Published schemas are bundled at `schemas/workflow-document-v1.schema.json`, `schemas/project-profile-v1.schema.json`, and `schemas/discovery-bindings-v1.schema.json` in the application resources.

Project discovery reads exactly one `pom.xml`, `build.gradle`, or `build.gradle.kts`, plus `.java` files under `src/main/java`. It never launches build tools, loads target classes, contacts AI or writes source. The confirmed real root and every resolved operation path are checked before reads/writes. Source binding results include role, package, type, record fields and source location. Package/output confirmation is explicit and becomes durable on Save.
