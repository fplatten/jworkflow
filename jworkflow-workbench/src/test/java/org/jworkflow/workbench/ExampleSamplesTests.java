package org.jworkflow.workbench;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Stream;
import org.jworkflow.definition.WorkflowDefinitionText;
import org.jworkflow.dsl.GroovyWorkflowDslCompiler;
import org.jworkflow.model.WorkflowDefinition;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The capability examples of {@code jworkflow-example} as Workbench sample projects, one per workflow, under
 * {@code samples/}. Each sample's draft is produced by {@link GroovyBlockConverter}, exactly as if the example were
 * pasted into the Groovy tab, so opening a sample shows what the Workbench makes of that workflow.
 *
 * <p>By default the tests check that every example converts and that each committed sample still describes the same
 * workflow as its example. Run with {@code -Dworkbench.samples.update=true} to (re)write the samples instead.
 */
class ExampleSamplesTests {
    static final Path EXAMPLES = Path.of("../jworkflow-example/src/main/groovy/workflows");
    static final Path SAMPLES = Path.of("samples");
    private static final String DRAFT = ".jworkflow/workflow.jworkflow.json";
    private static final boolean UPDATE = Boolean.getBoolean("workbench.samples.update");

    @TestFactory
    Stream<DynamicTest> everyExampleConvertsToBlocks() throws IOException {
        return examples().map(example -> DynamicTest.dynamicTest(name(example), () -> {
            GroovyBlockConverter.Conversion conversion = convert(example);
            assertEquals("converted", conversion.state(), () -> name(example) + " was refused: " + conversion.problems());
            if (UPDATE) writeSample(example, conversion);
        }));
    }

    @TestFactory
    Stream<DynamicTest> everySampleDescribesItsExample() throws IOException {
        Assumptions.assumeFalse(UPDATE, "samples are being rewritten");
        return examples().map(example -> DynamicTest.dynamicTest(name(example), () -> {
            Path draftFile = SAMPLES.resolve(name(example)).resolve(DRAFT);
            assertTrue(Files.isRegularFile(draftFile), () -> "missing " + draftFile + "; run with -Dworkbench.samples.update=true");
            assertTrue(Files.isRegularFile(SAMPLES.resolve(name(example)).resolve("pom.xml")));
            ProjectWorkspace.DraftView draft = read(draftFile);

            WorkflowDefinition expected = compile(Files.readString(example));
            var service = new WorkflowGenerationService();
            String emitted = service.emit(draft.engineId(), draft.version(), service.parse(draft.blockly(), new ArrayList<>())).source();
            assertEquals(List.of(), differences(expected, compile(emitted)),
                    () -> name(example) + " no longer matches its example; run with -Dworkbench.samples.update=true");

            WorkflowGenerationService.GenerationResult generated = service.generate(draft, null, false, "");
            List<WorkflowGenerationService.Diagnostic> errors = generated.diagnostics().stream()
                    .filter(diagnostic -> diagnostic.severity().equals("error")).toList();
            assertEquals(List.of(), errors, () -> name(example) + " has Generate errors");
            assertEquals("ready", generated.state());
        }));
    }

    @TempDir Path temp;

    /**
     * Opens a copy of each sample the way the Confirm project and Generate buttons do. In a project, Generate requires
     * each step action to be a discovered {@code Command} class or a valid new Java class name, which is why the
     * examples name actions like {@code AssessClaim} rather than {@code claim.assess}.
     */
    @TestFactory
    Stream<DynamicTest> everySampleOpensAndGeneratesInTheWorkspace() throws IOException {
        Assumptions.assumeFalse(UPDATE, "samples are being rewritten");
        return examples().map(example -> DynamicTest.dynamicTest(name(example), () -> {
            Path copy = temp.resolve("projects").resolve(name(example));
            Files.createDirectories(copy.resolve(".jworkflow"));
            Files.copy(SAMPLES.resolve(name(example)).resolve("pom.xml"), copy.resolve("pom.xml"));
            Files.copy(SAMPLES.resolve(name(example)).resolve(DRAFT), copy.resolve(DRAFT));

            var workspace = new ProjectWorkspace(new LastProjectPreference(temp.resolve("preference-" + name(example) + ".txt")));
            ProjectWorkspace.WorkspaceState state = workspace.confirm(copy.toString());
            assertEquals(new ProjectWorkspace.ProjectProfile("Maven", "17", "0.1.0-SNAPSHOT"), state.profile());
            assertTrue(state.draftExists());
            ProjectWorkspace.DraftView draft = workspace.loadDraft();
            assertEquals(javaPackage(name(example)), draft.javaPackage());

            WorkflowGenerationService.GenerationResult generated =
                    workspace.generate(new ProjectWorkspace.GenerateRequest(draft.revision(), draft.hash()));
            assertEquals("ready", generated.state(), () -> name(example) + ": " + generated.diagnostics());
            assertEquals(List.of(), differences(compile(Files.readString(example)), compile(generated.groovy())));
        }));
    }

    private static Stream<Path> examples() throws IOException {
        assertTrue(Files.isDirectory(EXAMPLES), () -> "examples not found at " + EXAMPLES.toAbsolutePath());
        try (Stream<Path> files = Files.list(EXAMPLES)) {
            List<Path> groovy = files.filter(path -> path.toString().endsWith(".groovy")).sorted().toList();
            assertFalse(groovy.isEmpty(), "no example workflows found");
            return groovy.stream();
        }
    }

    private static String name(Path example) {
        String file = example.getFileName().toString();
        return file.substring(0, file.length() - ".groovy".length());
    }

    private static GroovyBlockConverter.Conversion convert(Path example) throws IOException {
        return new GroovyBlockConverter().convert(Files.readString(example), "{}");
    }

    private static WorkflowDefinition compile(String groovy) {
        return new GroovyWorkflowDslCompiler().compile(new WorkflowDefinitionText("sample.groovy", groovy));
    }

    /** The comparison {@link GroovyBlockConverter} uses: everything but where the source was loaded from. */
    private static List<String> differences(WorkflowDefinition first, WorkflowDefinition second) {
        List<String> out = new ArrayList<>();
        if (!first.name().equals(second.name())) out.add("workflow name");
        if (!first.version().equals(second.version())) out.add("version");
        if (!first.startNode().equals(second.startNode())) out.add("start node");
        Map<String, String> firstMetadata = new TreeMap<>(first.metadata()), secondMetadata = new TreeMap<>(second.metadata());
        firstMetadata.remove("source");
        secondMetadata.remove("source");
        if (!firstMetadata.equals(secondMetadata)) out.add("metadata " + firstMetadata + " vs " + secondMetadata);
        TreeSet<String> names = new TreeSet<>(first.nodes().keySet());
        names.addAll(second.nodes().keySet());
        for (String name : names) if (!Objects.equals(first.nodes().get(name), second.nodes().get(name))) out.add("node '" + name + "'");
        return out;
    }

    private static ProjectWorkspace.DraftView read(Path draftFile) throws IOException {
        var mapper = WorkflowGenerationService.workflowJson();
        byte[] bytes = Files.readAllBytes(draftFile);
        JsonNode json = mapper.readTree(bytes);
        assertEquals(1, json.path("schemaVersion").asInt());
        return new ProjectWorkspace.DraftView(json.path("documentId").asText(), json.path("name").asText(),
                json.path("engineId").asText(), json.path("version").asText(), json.path("javaPackage").asText(),
                json.path("outputDirectory").asText(), json.path("revision").asLong(), "",
                mapper.writeValueAsString(json.path("blockly")));
    }

    private static void writeSample(Path example, GroovyBlockConverter.Conversion conversion) throws IOException {
        String name = name(example);
        Path project = SAMPLES.resolve(name);
        Files.createDirectories(project.resolve(".jworkflow"));
        Files.writeString(project.resolve("pom.xml"), pom(name), StandardCharsets.UTF_8);

        var mapper = WorkflowGenerationService.workflowJson();
        var document = mapper.createObjectNode();
        // The fields ProjectWorkspace.saveDraft writes, in the same order.
        document.put("schemaVersion", 1);
        document.put("documentId", UUID.nameUUIDFromBytes(("jworkflow-sample:" + name).getBytes(StandardCharsets.UTF_8)).toString());
        document.put("revision", 1);
        document.put("workbenchVersion", "0.1.0-SNAPSHOT");
        document.put("coreProfile", "0.1.0-SNAPSHOT");
        document.put("name", conversion.engineId());
        document.put("engineId", conversion.engineId());
        document.put("version", conversion.version());
        document.put("javaPackage", javaPackage(name));
        document.put("outputDirectory", "src/main/resources/workflows");
        document.set("blockly", mapper.readTree(conversion.blockly()));
        Files.write(project.resolve(DRAFT), mapper.writeValueAsBytes(document));
    }

    static String javaPackage(String name) {
        return "org.jworkflow.samples." + name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private static String pom(String name) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <!-- Workbench sample: the %1$s workflow from jworkflow-example. Generated by ExampleSamplesTests. -->
                <project xmlns="http://maven.apache.org/POM/4.0.0"
                         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>org.jworkflow.samples</groupId>
                    <artifactId>%1$s</artifactId>
                    <version>0.1.0-SNAPSHOT</version>
                    <properties>
                        <maven.compiler.release>17</maven.compiler.release>
                        <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
                    </properties>
                    <dependencies>
                        <dependency>
                            <groupId>org.jworkflow</groupId>
                            <artifactId>jworkflow-core</artifactId>
                            <version>0.1.0-SNAPSHOT</version>
                        </dependency>
                    </dependencies>
                </project>
                """.formatted(name);
    }
}
