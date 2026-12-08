package com.example.docxmath;

import com.example.docxmath.word.DocxMathPatchMain;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class DocxToHtmlCliPatchSummaryJsonlTest {
    @Test
    void jsonlPreservesConversionDiagnosticCountsWithoutWarningLogs() throws Exception {
        var summary = new DocxMathPatchMain.PatchSummary(
                1, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, List.of(), null, null, null,
                java.util.Map.of("normal_text_symbol_requires_review", 1));
        String record = DocxToHtmlCli.buildPatchSummaryJsonRecord(
                Path.of("input.docx"), Path.of("output.docx"), null, summary);
        var json = new com.fasterxml.jackson.databind.ObjectMapper().readTree(record);
        org.junit.jupiter.api.Assertions.assertEquals(1,
                json.path("conversion_diagnostics").path("normal_text_symbol_requires_review").asInt());
    }

    @Test
    void jsonlDiagnosticsHaveStableAlphabeticalOrderAndImmutableSnapshot() throws Exception {
        var counts = new java.util.LinkedHashMap<String, Integer>();
        for (String key : List.of("normal_text_symbol_requires_review", "unusable_mathml",
                "missing_script_base", "conversion_exception", "empty_omml")) counts.put(key, 1);
        var summary = new DocxMathPatchMain.PatchSummary(
                5, 0, 0, 0, 5, 0, 0, 0, 0, 0, 0, List.of(), null, null, null, counts);
        counts.clear();
        String record = DocxToHtmlCli.buildPatchSummaryJsonRecord(
                Path.of("input.docx"), Path.of("output.docx"), null, summary);
        var diagnostics = new com.fasterxml.jackson.databind.ObjectMapper().readTree(record)
                .path("conversion_diagnostics");
        var keys = new java.util.ArrayList<String>();
        diagnostics.fieldNames().forEachRemaining(keys::add);
        org.junit.jupiter.api.Assertions.assertEquals(List.of("conversion_exception", "empty_omml",
                "missing_script_base", "normal_text_symbol_requires_review", "unusable_mathml"), keys);
        org.junit.jupiter.api.Assertions.assertThrows(UnsupportedOperationException.class,
                () -> summary.conversionDiagnostics().put("extra", 1));
    }

    @Test
    void omitsDriftFieldsFromJsonRecordWhenNoDriftExists() throws Exception {
        DocxMathPatchMain.PatchSummary summary = new DocxMathPatchMain.PatchSummary(
                1,
                0,
                0,
                1,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                java.util.List.of(),
                new DocxMathPatchMain.OmmlStructureSnapshot(1, 1, 0, "inline_only"),
                new DocxMathPatchMain.OmmlStructureSnapshot(1, 1, 0, "inline_only")
        );

        String record = DocxToHtmlCli.buildPatchSummaryJsonRecord(
                Path.of("/tmp/in.docx"),
                Path.of("/tmp/out.docx"),
                null,
                summary
        );

        assertTrue(record.contains("\"omml_preservation\":\"preserved\""));
        assertTrue(record.contains("\"conversion_diagnostics\":{}"), record);
        assertTrue(record.contains("\"omml_before\":\"eq:1,inline:1,block:0,shape:inline_only\""));
        assertTrue(record.contains("\"omml_after\":\"eq:1,inline:1,block:0,shape:inline_only\""));
        assertFalse(record.contains("\"omml_drift_warning\""));
        assertFalse(record.contains("\"omml_drift_class\""));
        assertFalse(record.contains("\"omml_drift_pair\""));
        assertFalse(record.contains("\"omml_drift_bundle\""));
    }

    @Test
    void includesStableDriftFieldsInJsonRecordWhenDriftExists() throws Exception {
        DocxMathPatchMain.PatchSummary summary = new DocxMathPatchMain.PatchSummary(
                1,
                1,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                java.util.List.of(),
                new DocxMathPatchMain.OmmlStructureSnapshot(0, 0, 0, "no_omml"),
                new DocxMathPatchMain.OmmlStructureSnapshot(1, 0, 1, "block_only")
        );

        String record = DocxToHtmlCli.buildPatchSummaryJsonRecord(
                Path.of("/tmp/in.docx"),
                Path.of("/tmp/out.docx"),
                Path.of("/tmp/manifest.tsv"),
                summary
        );

        assertTrue(record.contains("\"mathml_manifest\":\"/tmp/manifest.tsv\""));
        assertTrue(record.contains("\"omml_preservation\":\"drift_expected:eq|block|shape\""));
        assertTrue(record.contains("\"omml_drift_warning\":\"eq|block|shape\""));
        assertTrue(record.contains("\"omml_drift_class\":\"expected_patch_drift\""));
        assertTrue(record.contains("\"omml_drift_pair\":\"before(eq:0,inline:0,block:0,shape:no_omml)->after(eq:1,inline:0,block:1,shape:block_only)\""));
        assertTrue(record.contains("\"omml_drift_bundle\":\"warn:eq|block|shape;class:expected_patch_drift;pair:before(eq:0,inline:0,block:0,shape:no_omml)->after(eq:1,inline:0,block:1,shape:block_only)\""));
    }

    // New keys are additive: "scanned" keeps its meaning and the Patch summary line its fields.
    @Test
    void reportsObjectInventoryAdditivelyInJsonAndHumanSummary() throws Exception {
        var snapshot = new DocxMathPatchMain.OmmlStructureSnapshot(1, 1, 0, "inline_only");
        var summary = new DocxMathPatchMain.PatchSummary(1, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, java.util.List.of(),
                new DocxMathPatchMain.OmmlStructureSnapshot(0, 0, 0, "no_omml"), snapshot,
                new com.example.docxmath.word.ObjectInventory(4, 1, java.util.Map.of("sdt", 2, "part:header", 1)));

        String record = DocxToHtmlCli.buildPatchSummaryJsonRecord(Path.of("/tmp/in.docx"), Path.of("/tmp/out.docx"), null, summary);
        assertTrue(record.contains("\"scanned\":1,"));
        assertTrue(record.contains("\"discovered_objects\":4,\"scanned_objects\":1,\"unscanned_objects\":3,"
                + "\"unscanned_containers\":{\"part:header\":1,\"sdt\":2}"));

        String human = DocxToHtmlCli.renderPatchSummaryOutput(Path.of("/tmp/in.docx"), Path.of("/tmp/out.docx"), null, summary, false);
        String summaryLine = Arrays.stream(human.split(System.lineSeparator()))
                .filter(line -> line.startsWith("Patch summary: ")).findFirst().orElseThrow();
        assertFalse(summaryLine.contains("discovered"));
        assertTrue(human.contains("Object inventory: discovered=4 scanned_objects=1 unscanned=3 "
                + "unscanned_containers=part:header:1,sdt:2" + System.lineSeparator() + "Skip breakdown:"));

        var legacy = new DocxMathPatchMain.PatchSummary(1, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, java.util.List.of(), snapshot, snapshot);
        assertFalse(DocxToHtmlCli.buildPatchSummaryJsonRecord(null, null, null, legacy).contains("discovered_objects"));
        assertFalse(DocxToHtmlCli.renderPatchSummaryOutput(null, null, null, legacy, false).contains("Object inventory"));
    }

    @Test
    void rendersNoDriftStdoutJsonlRecord() throws Exception {
        DocxMathPatchMain.PatchSummary summary = new DocxMathPatchMain.PatchSummary(
                1,
                0,
                0,
                1,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                java.util.List.of(),
                new DocxMathPatchMain.OmmlStructureSnapshot(1, 1, 0, "inline_only"),
                new DocxMathPatchMain.OmmlStructureSnapshot(1, 1, 0, "inline_only")
        );

        String rendered = DocxToHtmlCli.renderPatchSummaryOutput(
                Path.of("/tmp/in.docx"),
                Path.of("/tmp/out.docx"),
                null,
                summary,
                true
        );

        assertTrue(rendered.startsWith("{"));
        assertTrue(rendered.endsWith(System.lineSeparator()));
        assertTrue(rendered.contains("\"omml_preservation\":\"preserved\""));
        assertTrue(rendered.contains("\"omml_before\":\"eq:1,inline:1,block:0,shape:inline_only\""));
        assertFalse(rendered.contains("\"omml_drift_warning\""));
        assertFalse(rendered.contains("Patch summary:"));
    }

    @Test
    void rendersDriftStdoutJsonlRecord() throws Exception {
        DocxMathPatchMain.PatchSummary summary = new DocxMathPatchMain.PatchSummary(
                1,
                1,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                java.util.List.of(),
                new DocxMathPatchMain.OmmlStructureSnapshot(0, 0, 0, "no_omml"),
                new DocxMathPatchMain.OmmlStructureSnapshot(1, 0, 1, "block_only")
        );

        String rendered = DocxToHtmlCli.renderPatchSummaryOutput(
                Path.of("/tmp/in.docx"),
                Path.of("/tmp/out.docx"),
                null,
                summary,
                true
        );

        assertTrue(rendered.contains("\"omml_preservation\":\"drift_expected:eq|block|shape\""));
        assertTrue(rendered.contains("\"omml_drift_warning\":\"eq|block|shape\""));
        assertTrue(rendered.contains("\"omml_drift_class\":\"expected_patch_drift\""));
        assertTrue(rendered.contains("\"omml_drift_pair\":\"before(eq:0,inline:0,block:0,shape:no_omml)->after(eq:1,inline:0,block:1,shape:block_only)\""));
        assertTrue(rendered.contains("\"omml_drift_bundle\":\"warn:eq|block|shape;class:expected_patch_drift;pair:before(eq:0,inline:0,block:0,shape:no_omml)->after(eq:1,inline:0,block:1,shape:block_only)\""));
    }

    @Test
    void rendersHumanSummaryWithStableOmmlPreservationToken() throws Exception {
        DocxMathPatchMain.PatchSummary summary = new DocxMathPatchMain.PatchSummary(
                1,
                0,
                0,
                1,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                java.util.List.of(),
                new DocxMathPatchMain.OmmlStructureSnapshot(1, 1, 0, "inline_only"),
                new DocxMathPatchMain.OmmlStructureSnapshot(1, 1, 0, "inline_only")
        );

        String rendered = DocxToHtmlCli.renderPatchSummaryOutput(
                Path.of("/tmp/in.docx"),
                Path.of("/tmp/out.docx"),
                null,
                summary,
                false
        );

        assertTrue(rendered.contains("Patch summary:"));
        assertTrue(rendered.contains(" omml_preservation=preserved "));
    }

    @Test
    void rendersHumanSummaryWithDeterministicExpectedDriftOmmlPreservationToken() throws Exception {
        DocxMathPatchMain.PatchSummary summary = new DocxMathPatchMain.PatchSummary(
                1,
                1,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                java.util.List.of(),
                new DocxMathPatchMain.OmmlStructureSnapshot(0, 0, 0, "no_omml"),
                new DocxMathPatchMain.OmmlStructureSnapshot(1, 0, 1, "block_only")
        );

        String rendered = DocxToHtmlCli.renderPatchSummaryOutput(
                Path.of("/tmp/in.docx"),
                Path.of("/tmp/out.docx"),
                null,
                summary,
                false
        );

        assertTrue(rendered.contains("Patch summary:"));
        assertTrue(rendered.contains(" omml_preservation=drift_expected:eq|block|shape "));
    }

    @Test
    void rendersHumanSummaryWithDeterministicUnexpectedDriftOmmlPreservationToken() throws Exception {
        DocxMathPatchMain.PatchSummary summary = new DocxMathPatchMain.PatchSummary(
                1,
                0,
                0,
                1,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                java.util.List.of(),
                new DocxMathPatchMain.OmmlStructureSnapshot(1, 1, 0, "inline_only"),
                new DocxMathPatchMain.OmmlStructureSnapshot(2, 1, 1, "mixed_inline_block")
        );

        String rendered = DocxToHtmlCli.renderPatchSummaryOutput(
                Path.of("/tmp/in.docx"),
                Path.of("/tmp/out.docx"),
                null,
                summary,
                false
        );

        assertTrue(rendered.contains("Patch summary:"));
        assertTrue(rendered.contains(" omml_preservation=drift_unexpected:eq|block|shape "));
    }

    @Test
    void keepsStableHumanSummaryFieldOrderingAroundOmmlPreservation() throws Exception {
        DocxMathPatchMain.PatchSummary summary = new DocxMathPatchMain.PatchSummary(
                1,
                0,
                0,
                1,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                java.util.List.of(),
                new DocxMathPatchMain.OmmlStructureSnapshot(1, 1, 0, "inline_only"),
                new DocxMathPatchMain.OmmlStructureSnapshot(1, 1, 0, "inline_only")
        );

        String rendered = DocxToHtmlCli.renderPatchSummaryOutput(
                Path.of("/tmp/in.docx"),
                Path.of("/tmp/out.docx"),
                null,
                summary,
                false
        );

        String summaryLine = Arrays.stream(rendered.split("\\R"))
                .filter(line -> line.startsWith("Patch summary: "))
                .findFirst()
                .orElse("");
        assertTrue(summaryLine.contains(" multi_skipped_ambiguous=0"));
        assertTrue(summaryLine.contains(" omml_preservation=preserved"));
        assertTrue(summaryLine.contains(" omml_before=eq:1,inline:1,block:0,shape:inline_only"));
        assertTrue(
                summaryLine.indexOf(" multi_skipped_ambiguous=0")
                        < summaryLine.indexOf(" omml_preservation=preserved")
                        && summaryLine.indexOf(" omml_preservation=preserved")
                        < summaryLine.indexOf(" omml_before=eq:1,inline:1,block:0,shape:inline_only")
        );
    }

    @Test
    void keepsStableHumanSummaryFieldOrderingAroundOmmlPreservationForExpectedDrift() throws Exception {
        DocxMathPatchMain.PatchSummary summary = new DocxMathPatchMain.PatchSummary(
                1,
                1,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                java.util.List.of(),
                new DocxMathPatchMain.OmmlStructureSnapshot(0, 0, 0, "no_omml"),
                new DocxMathPatchMain.OmmlStructureSnapshot(1, 0, 1, "block_only")
        );

        String rendered = DocxToHtmlCli.renderPatchSummaryOutput(
                Path.of("/tmp/in.docx"),
                Path.of("/tmp/out.docx"),
                null,
                summary,
                false
        );

        String summaryLine = Arrays.stream(rendered.split("\\R"))
                .filter(line -> line.startsWith("Patch summary: "))
                .findFirst()
                .orElse("");
        assertTrue(summaryLine.contains(" multi_skipped_ambiguous=0"));
        assertTrue(summaryLine.contains(" omml_preservation=drift_expected:eq|block|shape"));
        assertTrue(summaryLine.contains(" omml_before=eq:0,inline:0,block:0,shape:no_omml"));
        assertTrue(
                summaryLine.indexOf(" multi_skipped_ambiguous=0")
                        < summaryLine.indexOf(" omml_preservation=drift_expected:eq|block|shape")
                        && summaryLine.indexOf(" omml_preservation=drift_expected:eq|block|shape")
                        < summaryLine.indexOf(" omml_before=eq:0,inline:0,block:0,shape:no_omml")
        );
    }

    @Test
    void keepsStableHumanSummaryFieldOrderingAroundOmmlPreservationForUnexpectedDrift() throws Exception {
        DocxMathPatchMain.PatchSummary summary = new DocxMathPatchMain.PatchSummary(
                1,
                0,
                0,
                1,
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                java.util.List.of(),
                new DocxMathPatchMain.OmmlStructureSnapshot(1, 1, 0, "inline_only"),
                new DocxMathPatchMain.OmmlStructureSnapshot(2, 1, 1, "mixed_inline_block")
        );

        String rendered = DocxToHtmlCli.renderPatchSummaryOutput(
                Path.of("/tmp/in.docx"),
                Path.of("/tmp/out.docx"),
                null,
                summary,
                false
        );

        String summaryLine = Arrays.stream(rendered.split("\\R"))
                .filter(line -> line.startsWith("Patch summary: "))
                .findFirst()
                .orElse("");
        assertTrue(summaryLine.contains(" multi_skipped_ambiguous=0"));
        assertTrue(summaryLine.contains(" omml_preservation=drift_unexpected:eq|block|shape"));
        assertTrue(summaryLine.contains(" omml_before=eq:1,inline:1,block:0,shape:inline_only"));
        assertTrue(
                summaryLine.indexOf(" multi_skipped_ambiguous=0")
                        < summaryLine.indexOf(" omml_preservation=drift_unexpected:eq|block|shape")
                        && summaryLine.indexOf(" omml_preservation=drift_unexpected:eq|block|shape")
                        < summaryLine.indexOf(" omml_before=eq:1,inline:1,block:0,shape:inline_only")
        );
    }

    @Test
    void patchDocxCreatesMissingOutputParentDirectory() throws Exception {
        Path tempDir = Files.createTempDirectory("patch-docx-output-parent");
        Path input = tempDir.resolve("input.docx");
        Path output = tempDir.resolve("nested").resolve("deeper").resolve("output.docx");
        writeMinimalDocx(input, minimalDocumentXml());

        assertFalse(Files.exists(output.getParent()));
        DocxToHtmlCli.main(new String[]{"--patch-docx", input.toString(), output.toString(), "--patch-log-level", "summary"});

        assertTrue(Files.exists(output.getParent()));
        assertTrue(Files.exists(output));
    }

    @Test
    void patchSummaryJsonlStdoutImplicitlySwitchesPatchLogLevelToSummary() throws Exception {
        Path tempDir = Files.createTempDirectory("patch-docx-summary-implicit");
        Path input = tempDir.resolve("input.docx");
        Path output = tempDir.resolve("out.docx");
        writeMinimalDocx(input, minimalDocumentXml());

        ByteArrayOutputStream capturedOut = new ByteArrayOutputStream();
        PrintStream originalOut = System.out;
        try {
            System.setOut(new PrintStream(capturedOut, true, StandardCharsets.UTF_8));
            DocxToHtmlCli.main(new String[]{
                    "--patch-docx",
                    input.toString(),
                    output.toString(),
                    "--patch-summary-jsonl-stdout"
            });
        } finally {
            System.setOut(originalOut);
        }

        String rendered = capturedOut.toString(StandardCharsets.UTF_8);
        assertTrue(rendered.startsWith("{"));
        assertTrue(rendered.contains("\"patch_mode\":\"docx_to_docx_native_omml\""));
        assertTrue(Files.exists(output));
    }

    @Test
    void patchSummaryJsonlFileImplicitlySwitchesPatchLogLevelToSummary() throws Exception {
        Path tempDir = Files.createTempDirectory("patch-docx-summary-jsonl-implicit");
        Path input = tempDir.resolve("input.docx");
        Path output = tempDir.resolve("out.docx");
        Path summaryJsonl = tempDir.resolve("summary").resolve("patch-summary.jsonl");
        writeMinimalDocx(input, minimalDocumentXml());

        DocxToHtmlCli.main(new String[]{
                "--patch-docx",
                input.toString(),
                output.toString(),
                "--patch-summary-jsonl",
                summaryJsonl.toString()
        });

        assertTrue(Files.exists(output));
        assertTrue(Files.exists(summaryJsonl));
        String record = Files.readString(summaryJsonl, StandardCharsets.UTF_8);
        assertTrue(record.contains("\"patch_mode\":\"docx_to_docx_native_omml\""));
    }

    // Default --patch-docx path: --patch-summary-jsonl is appended after the output is written, so it must not
    // resolve to the input DOCX, the output DOCX, the manifest, or any sidecar named by the manifest.

    @Test
    void defaultCliRefusesSummaryJsonlCollidingWithSourceDocx() throws Exception {
        DefaultCliFixture fixture = new DefaultCliFixture(true);
        Path output = fixture.dir.resolve("nested").resolve("out.docx");
        CliRun run = cli(fixture.dir, "--patch-docx", fixture.input.toString(), output.toString(),
                "--mathml-manifest", fixture.manifest.toString(),
                "--patch-summary-jsonl", fixture.input.toString());

        assertDefaultRefused(run, fixture.input, fixture.input, "input DOCX", fixture, output);
        assertFalse(Files.exists(output.getParent(), LinkOption.NOFOLLOW_LINKS), "output parent directory was not created");

        // Zero-patched native OMML sample (copy of samples/sample-omml.docx) is protected as well.
        Path sampleDir = Files.createTempDirectory("default-jsonl-sample-src");
        Path sampleInput = sampleDir.resolve("sample-omml.docx");
        Path sampleOutput = sampleDir.resolve("nested").resolve("out.docx");
        Files.copy(Path.of("samples/sample-omml.docx"), sampleInput);
        byte[] sampleBytes = Files.readAllBytes(sampleInput);

        CliRun sampleRun = cli(sampleDir, "--patch-docx", sampleInput.toString(), sampleOutput.toString(),
                "--patch-summary-jsonl", sampleInput.toString());

        assertEquals(2, sampleRun.exit(), sampleRun.toString());
        assertEquals("", sampleRun.stdout(), "refused run prints no stdout");
        assertTrue(sampleRun.stderr().contains("--patch-summary-jsonl"), sampleRun.toString());
        assertTrue(sampleRun.stderr().contains("input DOCX " + sampleInput.toAbsolutePath().normalize()), sampleRun.toString());
        assertArrayEquals(sampleBytes, Files.readAllBytes(sampleInput), "sample source bytes are unchanged");
        assertFalse(Files.exists(sampleOutput, LinkOption.NOFOLLOW_LINKS), "sample output was not created");
        assertFalse(Files.exists(sampleOutput.getParent(), LinkOption.NOFOLLOW_LINKS), "sample output parent dir was not created");
    }

    @Test
    void defaultCliRefusesSummaryJsonlCollidingWithNewOutputDocx() throws Exception {
        DefaultCliFixture fixture = new DefaultCliFixture(true);
        Path output = fixture.dir.resolve("nested").resolve("out.docx");
        CliRun run = cli(fixture.dir, "--patch-docx", fixture.input.toString(), output.toString(),
                "--mathml-manifest", fixture.manifest.toString(),
                "--patch-summary-jsonl", output.toString());

        assertDefaultRefused(run, output, output, "output DOCX", fixture, output);
        assertFalse(Files.exists(output.getParent(), LinkOption.NOFOLLOW_LINKS), "output parent directory was not created");

        // Also on zero-patched native OMML sample.
        Path sampleDir = Files.createTempDirectory("default-jsonl-sample-out");
        Path sampleInput = sampleDir.resolve("sample-omml.docx");
        Path sampleOutput = sampleDir.resolve("nested").resolve("out.docx");
        Files.copy(Path.of("samples/sample-omml.docx"), sampleInput);
        byte[] sampleBytes = Files.readAllBytes(sampleInput);

        CliRun sampleRun = cli(sampleDir, "--patch-docx", sampleInput.toString(), sampleOutput.toString(),
                "--patch-summary-jsonl", sampleOutput.toString());

        assertEquals(2, sampleRun.exit(), sampleRun.toString());
        assertEquals("", sampleRun.stdout());
        assertTrue(sampleRun.stderr().contains("--patch-summary-jsonl"), sampleRun.toString());
        assertTrue(sampleRun.stderr().contains("output DOCX " + sampleOutput.toAbsolutePath().normalize()), sampleRun.toString());
        assertArrayEquals(sampleBytes, Files.readAllBytes(sampleInput));
        assertFalse(Files.exists(sampleOutput, LinkOption.NOFOLLOW_LINKS));
        assertFalse(Files.exists(sampleOutput.getParent(), LinkOption.NOFOLLOW_LINKS));
    }

    @Test
    void defaultCliRefusesSummaryJsonlCollidingWithExistingOutputDocxAndPreservesItsBytes() throws Exception {
        DefaultCliFixture fixture = new DefaultCliFixture(true);
        Path existingOutput = fixture.dir.resolve("existing-out.docx");
        writeMinimalDocx(existingOutput, minimalDocumentXml());
        byte[] existingBytes = Files.readAllBytes(existingOutput);

        CliRun run = cli(fixture.dir, "--patch-docx", fixture.input.toString(), existingOutput.toString(),
                "--mathml-manifest", fixture.manifest.toString(),
                "--patch-summary-jsonl", existingOutput.toString());

        assertEquals(2, run.exit(), run.toString());
        assertEquals("", run.stdout(), "refused run prints no stdout");
        assertTrue(run.stderr().contains("--patch-summary-jsonl"), run.toString());
        assertTrue(run.stderr().contains(existingOutput.toAbsolutePath().normalize().toString()), run.toString());
        assertTrue(run.stderr().contains("output DOCX " + existingOutput.toAbsolutePath().normalize()), run.toString());
        assertArrayEquals(existingBytes, Files.readAllBytes(existingOutput), "existing output bytes are preserved");
        assertArrayEquals(fixture.inputBytes, Files.readAllBytes(fixture.input), "input bytes are preserved");
        assertEquals(fixture.sidecarTreeBefore, snapshotTree(fixture.sidecarRoot), "manifest and sidecars are preserved");
    }

    @Test
    void defaultCliRefusesSummaryJsonlCollidingWithManifest() throws Exception {
        DefaultCliFixture fixture = new DefaultCliFixture(true);
        Path output = fixture.dir.resolve("out.docx");
        CliRun run = cli(fixture.dir, "--patch-docx", fixture.input.toString(), output.toString(),
                "--mathml-manifest", fixture.manifest.toString(),
                "--patch-summary-jsonl", fixture.manifest.toString());

        assertDefaultRefused(run, fixture.manifest, fixture.manifest, "MathML manifest", fixture, output);
    }

    @Test
    void defaultCliRefusesSummaryJsonlCollidingWithExistingSidecarUsedOrUnused() throws Exception {
        // Sidecar actually read and converted by this document.
        DefaultCliFixture used = new DefaultCliFixture(true);
        Path usedOut = used.dir.resolve("out.docx");
        CliRun usedRun = cli(used.dir, "--patch-docx", used.input.toString(), usedOut.toString(),
                "--mathml-manifest", used.manifest.toString(),
                "--patch-summary-jsonl", used.usedSidecar.toString());
        assertDefaultRefused(usedRun, used.usedSidecar, used.usedSidecar, "MathML sidecar", used, usedOut);

        // Sidecar declared in the manifest for another part and never read during this run.
        DefaultCliFixture unused = new DefaultCliFixture(true);
        Path unusedOut = unused.dir.resolve("out.docx");
        CliRun unusedRun = cli(unused.dir, "--patch-docx", unused.input.toString(), unusedOut.toString(),
                "--mathml-manifest", unused.manifest.toString(),
                "--patch-summary-jsonl", unused.unusedExistingSidecar.toString());
        assertDefaultRefused(unusedRun, unused.unusedExistingSidecar, unused.unusedExistingSidecar, "MathML sidecar", unused, unusedOut);
    }

    @Test
    void defaultCliRefusesSummaryJsonlCollidingWithDeclaredMissingSidecar() throws Exception {
        DefaultCliFixture fixture = new DefaultCliFixture(true);
        Path output = fixture.dir.resolve("out.docx");
        assertFalse(Files.exists(fixture.declaredMissingSidecar, LinkOption.NOFOLLOW_LINKS));

        CliRun run = cli(fixture.dir, "--patch-docx", fixture.input.toString(), output.toString(),
                "--mathml-manifest", fixture.manifest.toString(),
                "--patch-summary-jsonl", fixture.declaredMissingSidecar.toString());

        assertDefaultRefused(run, fixture.declaredMissingSidecar, fixture.declaredMissingSidecar, "MathML sidecar", fixture, output);
        assertFalse(Files.exists(fixture.declaredMissingSidecar, LinkOption.NOFOLLOW_LINKS),
                "declared missing sidecar was not created");
    }

    @Test
    void defaultCliRefusesAliasSpellingsAsSummaryJsonl() throws Exception {
        // Source via ".." segment.
        DefaultCliFixture dotDotInput = new DefaultCliFixture(true);
        Files.createDirectories(dotDotInput.dir.resolve("sub"));
        Path dotDotOut = dotDotInput.dir.resolve("out.docx");
        CliRun dotDotRun = cli(dotDotInput.dir, "--patch-docx", dotDotInput.input.toString(), dotDotOut.toString(),
                "--mathml-manifest", dotDotInput.manifest.toString(),
                "--patch-summary-jsonl", dotDotInput.dir + "/sub/../input.docx");
        assertDefaultRefused(dotDotRun, dotDotInput.input, dotDotInput.input, "input DOCX", dotDotInput, dotDotOut);

        // Not-yet-existing output via relative "./out.docx".
        DefaultCliFixture relOut = new DefaultCliFixture(true);
        Path relTarget = relOut.dir.resolve("out.docx");
        CliRun relRun = cli(relOut.dir, "--patch-docx", relOut.input.toString(), relTarget.toString(),
                "--mathml-manifest", relOut.manifest.toString(),
                "--patch-summary-jsonl", "./out.docx");
        assertDefaultRefused(relRun, relTarget, relTarget, "output DOCX", relOut, relTarget);

        // Not-yet-existing output via different letter case ("OUT.DOCX").
        DefaultCliFixture caseOut = new DefaultCliFixture(true);
        Path caseTarget = caseOut.dir.resolve("out.docx");
        Path upperSummary = caseOut.dir.resolve("OUT.DOCX");
        CliRun caseRun = cli(caseOut.dir, "--patch-docx", caseOut.input.toString(), caseTarget.toString(),
                "--mathml-manifest", caseOut.manifest.toString(),
                "--patch-summary-jsonl", upperSummary.toString());
        assertDefaultRefused(caseRun, upperSummary, caseTarget, "output DOCX", caseOut, caseTarget);

        // Sidecar via relative ".." spelling.
        DefaultCliFixture relSidecar = new DefaultCliFixture(true);
        Path relSidecarOut = relSidecar.dir.resolve("out.docx");
        CliRun relSidecarRun = cli(relSidecar.dir, "--patch-docx", relSidecar.input.toString(), relSidecarOut.toString(),
                "--mathml-manifest", relSidecar.manifest.toString(),
                "--patch-summary-jsonl", "sidecars/mathml/../mathml/eq1.mathml");
        assertDefaultRefused(relSidecarRun, relSidecar.usedSidecar, relSidecar.usedSidecar, "MathML sidecar", relSidecar, relSidecarOut);
    }

    @Test
    void defaultCliRefusesHardLinksAsSummaryJsonl() throws Exception {
        // Hard link to input DOCX (different name, same file identity).
        DefaultCliFixture inputLinkFixture = new DefaultCliFixture(true);
        Path hardToInput = inputLinkFixture.dir.resolve("report-alias.jsonl");
        assumeTrue(tryLink(() -> Files.createLink(hardToInput, inputLinkFixture.input)),
                "hard links are not supported on this platform");
        Path out1 = inputLinkFixture.dir.resolve("out.docx");
        CliRun run1 = cli(inputLinkFixture.dir, "--patch-docx", inputLinkFixture.input.toString(), out1.toString(),
                "--mathml-manifest", inputLinkFixture.manifest.toString(),
                "--patch-summary-jsonl", hardToInput.toString());
        assertDefaultRefused(run1, hardToInput, inputLinkFixture.input, "input DOCX", inputLinkFixture, out1);

        // Hard link to existing sidecar.
        DefaultCliFixture sidecarLinkFixture = new DefaultCliFixture(true);
        Path hardToSidecar = sidecarLinkFixture.dir.resolve("sidecar-alias.jsonl");
        assumeTrue(tryLink(() -> Files.createLink(hardToSidecar, sidecarLinkFixture.usedSidecar)),
                "hard links are not supported on this platform");
        Path out2 = sidecarLinkFixture.dir.resolve("out.docx");
        CliRun run2 = cli(sidecarLinkFixture.dir, "--patch-docx", sidecarLinkFixture.input.toString(), out2.toString(),
                "--mathml-manifest", sidecarLinkFixture.manifest.toString(),
                "--patch-summary-jsonl", hardToSidecar.toString());
        assertDefaultRefused(run2, hardToSidecar, sidecarLinkFixture.usedSidecar, "MathML sidecar", sidecarLinkFixture, out2);
    }

    @Test
    void defaultCliRefusesSymbolicLinksAndSymlinkedParentsAsSummaryJsonl() throws Exception {
        // Symlink to existing input DOCX.
        DefaultCliFixture toInput = new DefaultCliFixture(true);
        Path symInput = toInput.dir.resolve("summary.jsonl");
        assumeTrue(tryLink(() -> Files.createSymbolicLink(symInput, toInput.input)),
                "symbolic links are not supported on this platform");
        Path out1 = toInput.dir.resolve("out.docx");
        CliRun r1 = cli(toInput.dir, "--patch-docx", toInput.input.toString(), out1.toString(),
                "--mathml-manifest", toInput.manifest.toString(),
                "--patch-summary-jsonl", symInput.toString());
        assertDefaultRefused(r1, symInput, toInput.input, "input DOCX", toInput, out1);

        // Dangling symlink whose target is the not-yet-existing output DOCX.
        DefaultCliFixture dangling = new DefaultCliFixture(true);
        Path danglingLink = dangling.dir.resolve("summary.jsonl");
        Files.createSymbolicLink(danglingLink, Path.of("out.docx"));
        Path out2 = dangling.dir.resolve("out.docx");
        CliRun r2 = cli(dangling.dir, "--patch-docx", dangling.input.toString(), out2.toString(),
                "--mathml-manifest", dangling.manifest.toString(),
                "--patch-summary-jsonl", danglingLink.toString());
        assertDefaultRefused(r2, danglingLink, out2, "output DOCX", dangling, out2);
        assertTrue(Files.isSymbolicLink(danglingLink) && !Files.exists(danglingLink), "dangling symlink stays dangling");

        // Symlinked parent directory reaching not-yet-existing output DOCX.
        DefaultCliFixture parentDir = new DefaultCliFixture(true);
        Files.createSymbolicLink(parentDir.dir.resolve("alias"), parentDir.dir);
        Path out3 = parentDir.dir.resolve("out.docx");
        Path summaryViaDir = parentDir.dir.resolve("alias").resolve("out.docx");
        CliRun r3 = cli(parentDir.dir, "--patch-docx", parentDir.input.toString(), out3.toString(),
                "--mathml-manifest", parentDir.manifest.toString(),
                "--patch-summary-jsonl", summaryViaDir.toString());
        assertDefaultRefused(r3, summaryViaDir, out3, "output DOCX", parentDir, out3);

        // Symlinked parent directory reaching sidecar.
        DefaultCliFixture sidecarDir = new DefaultCliFixture(true);
        Files.createSymbolicLink(sidecarDir.dir.resolve("sc-alias"), sidecarDir.sidecarRoot);
        Path out4 = sidecarDir.dir.resolve("out.docx");
        Path summaryViaScDir = sidecarDir.dir.resolve("sc-alias").resolve("mathml").resolve("eq1.mathml");
        CliRun r4 = cli(sidecarDir.dir, "--patch-docx", sidecarDir.input.toString(), out4.toString(),
                "--mathml-manifest", sidecarDir.manifest.toString(),
                "--patch-summary-jsonl", summaryViaScDir.toString());
        assertDefaultRefused(r4, summaryViaScDir, sidecarDir.usedSidecar, "MathML sidecar", sidecarDir, out4);

        // Unresolvable symlink loop is refused safely.
        DefaultCliFixture loop = new DefaultCliFixture(true);
        Path loopA = loop.dir.resolve("a.jsonl");
        Path loopB = loop.dir.resolve("b.jsonl");
        Files.createSymbolicLink(loopA, loopB);
        Files.createSymbolicLink(loopB, loopA);
        Path out5 = loop.dir.resolve("out.docx");
        CliRun r5 = cli(loop.dir, "--patch-docx", loop.input.toString(), out5.toString(),
                "--mathml-manifest", loop.manifest.toString(),
                "--patch-summary-jsonl", loopA.toString());
        assertEquals(2, r5.exit(), r5.toString());
        assertEquals("", r5.stdout());
        assertTrue(r5.stderr().contains("--patch-summary-jsonl") && r5.stderr().contains(loopA.toString()), r5.toString());
        assertArrayEquals(loop.inputBytes, Files.readAllBytes(loop.input));
        assertFalse(Files.exists(out5, LinkOption.NOFOLLOW_LINKS));
        assertEquals(loop.sidecarTreeBefore, snapshotTree(loop.sidecarRoot));
    }

    @Test
    void defaultCliWritesAppendsSeparateReportAndSupportsStdoutOnly() throws Exception {
        DefaultCliFixture fixture = new DefaultCliFixture(true);
        Path first = fixture.dir.resolve("first.docx");
        Path second = fixture.dir.resolve("second.docx");
        Path third = fixture.dir.resolve("third.docx");
        Path report = fixture.dir.resolve("reports").resolve("run").resolve("summary.jsonl");
        ObjectMapper json = new ObjectMapper();

        // First run writes a separate JSONL report and valid default DOCX (retaining OLE part, no ole_asset_pruning).
        CliRun run1 = cli(fixture.dir, "--patch-docx", fixture.input.toString(), first.toString(),
                "--mathml-manifest", fixture.manifest.toString(),
                "--patch-summary-jsonl", report.toString());

        assertEquals(0, run1.exit(), run1.toString());
        assertTrue(run1.stdout().contains("Patch summary: scanned=1 block=1 inline=0"), run1.toString());
        assertFalse(run1.stdout().contains("OLE asset pruning:"), run1.toString());
        List<String> lines1 = Files.readAllLines(report, StandardCharsets.UTF_8);
        assertEquals(1, lines1.size());
        JsonNode rec1 = json.readTree(lines1.get(0));
        assertEquals("docx_to_docx_native_omml", rec1.path("patch_mode").asText());
        assertEquals(fixture.input.toAbsolutePath().normalize().toString(), rec1.path("input").asText());
        assertEquals(first.toAbsolutePath().normalize().toString(), rec1.path("output").asText());
        assertEquals(1, rec1.path("block").asInt());
        assertTrue(rec1.path("ole_asset_pruning").isMissingNode(), "default mode omits ole_asset_pruning");
        assertValidConvertedDefaultDocx(first);

        // Second run appends a new record and also supports overwriting an existing independent output DOCX.
        Files.writeString(second, "existing-independent-output");
        CliRun run2 = cli(fixture.dir, "--patch-docx", fixture.input.toString(), second.toString(),
                "--mathml-manifest", fixture.manifest.toString(),
                "--patch-summary-jsonl", report.toString(),
                "--patch-summary-jsonl-stdout");

        assertEquals(0, run2.exit(), run2.toString());
        List<String> lines2 = Files.readAllLines(report, StandardCharsets.UTF_8);
        assertEquals(2, lines2.size());
        assertEquals(lines1.get(0), lines2.get(0), "existing JSONL line is preserved");
        assertEquals(lines2.get(1), run2.stdout().strip(), "stdout matches appended JSONL record");
        assertEquals(second.toAbsolutePath().normalize().toString(), json.readTree(lines2.get(1)).path("output").asText());
        assertValidConvertedDefaultDocx(second);

        // Stdout-only mode works without a report file path and does not touch the report file.
        CliRun run3 = cli(fixture.dir, "--patch-docx", fixture.input.toString(), third.toString(),
                "--mathml-manifest", fixture.manifest.toString(),
                "--patch-summary-jsonl-stdout");

        assertEquals(0, run3.exit(), run3.toString());
        JsonNode rec3 = json.readTree(run3.stdout().strip());
        assertEquals(third.toAbsolutePath().normalize().toString(), rec3.path("output").asText());
        assertTrue(rec3.path("ole_asset_pruning").isMissingNode());
        assertEquals(2, Files.readAllLines(report, StandardCharsets.UTF_8).size());
        assertValidConvertedDefaultDocx(third);

        // Input, manifest and sidecars remained untouched across all runs.
        assertArrayEquals(fixture.inputBytes, Files.readAllBytes(fixture.input));
        assertEquals(fixture.sidecarTreeBefore, snapshotTree(fixture.sidecarRoot));
    }

    private record CliRun(int exit, String stdout, String stderr) {
    }

    private static CliRun cli(Path workingDirectory, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"),
                DocxToHtmlCli.class.getName()
        ));
        command.addAll(List.of(args));
        Path stdout = Files.createTempFile("default-jsonl-cli-", ".out");
        Path stderr = Files.createTempFile("default-jsonl-cli-", ".err");
        try {
            Process process = new ProcessBuilder(command)
                    .directory(workingDirectory.toFile())
                    .redirectOutput(stdout.toFile())
                    .redirectError(stderr.toFile())
                    .start();
            if (!process.waitFor(180, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new AssertionError("CLI did not finish: " + List.of(args));
            }
            return new CliRun(process.exitValue(), Files.readString(stdout), Files.readString(stderr));
        } finally {
            Files.deleteIfExists(stdout);
            Files.deleteIfExists(stderr);
        }
    }

    private static void assertDefaultRefused(
            CliRun run, Path summaryPath, Path collidedPath, String role, DefaultCliFixture fixture, Path output
    ) throws IOException {
        assertEquals(2, run.exit(), run.toString());
        assertEquals("", run.stdout(), "refused run prints no stdout");
        assertTrue(run.stderr().contains("--patch-summary-jsonl"), run.toString());
        assertTrue(run.stderr().contains(summaryPath.toAbsolutePath().normalize().toString()), run.toString());
        assertTrue(run.stderr().contains(role + " " + collidedPath.toAbsolutePath().normalize()), run.toString());
        assertArrayEquals(fixture.inputBytes, Files.readAllBytes(fixture.input), "input bytes are unchanged");
        assertFalse(Files.exists(output, LinkOption.NOFOLLOW_LINKS), "output was not created");
        assertEquals(fixture.sidecarTreeBefore, snapshotTree(fixture.sidecarRoot), "manifest and sidecars are unchanged");
    }

    private static void assertValidConvertedDefaultDocx(Path docx) throws IOException {
        Set<String> names = new TreeSet<>();
        try (ZipFile zip = new ZipFile(docx.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                assertTrue(names.add(entry.getName()), "duplicate ZIP entry: " + entry.getName());
                try (InputStream in = zip.getInputStream(entry)) {
                    in.readAllBytes();
                }
            }
        }
        assertTrue(names.contains("word/embeddings/oleObject1.bin"), "default mode retains OLE payload");
        assertTrue(names.contains("word/media/image1.wmf"), "default mode retains preview image");
        try (InputStream in = Files.newInputStream(docx); XWPFDocument doc = new XWPFDocument(in)) {
            int equations = 0;
            for (XWPFParagraph paragraph : doc.getParagraphs()) {
                equations += paragraph.getCTP().sizeOfOMathArray() + paragraph.getCTP().sizeOfOMathParaArray();
            }
            assertEquals(1, equations, "converted DOCX contains one OMML equation");
        }
    }

    private interface LinkAttempt {
        void create() throws IOException;
    }

    private static boolean tryLink(LinkAttempt attempt) {
        try {
            attempt.create();
            return true;
        } catch (IOException | UnsupportedOperationException | SecurityException ex) {
            return false;
        }
    }

    private static Map<String, String> snapshotTree(Path directory) throws IOException {
        Map<String, String> snapshot = new TreeMap<>();
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)).toList()) {
                snapshot.put(directory.relativize(path).toString(), HexFormat.of().formatHex(Files.readAllBytes(path)));
            }
        }
        return snapshot;
    }

    private static final class DefaultCliFixture {
        private static final String REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
        private static final String MATHML = "<math xmlns=\"http://www.w3.org/1998/Math/MathML\"><mi>x</mi><mo>+</mo><mn>1</mn></math>";

        final Path dir;
        final Path input;
        final Path sidecarRoot;
        final Path manifest;
        final Path usedSidecar;
        final Path unusedExistingSidecar;
        final Path declaredMissingSidecar;
        final byte[] inputBytes;
        final Map<String, String> sidecarTreeBefore;

        DefaultCliFixture(boolean withOleObject) throws IOException {
            this.dir = Files.createTempDirectory("default-jsonl-guard-");
            this.input = dir.resolve("input.docx");
            this.sidecarRoot = dir.resolve("sidecars");
            Files.createDirectories(sidecarRoot.resolve("mathml"));
            this.usedSidecar = sidecarRoot.resolve("mathml/eq1.mathml");
            this.unusedExistingSidecar = sidecarRoot.resolve("mathml/elsewhere.mathml");
            this.declaredMissingSidecar = sidecarRoot.resolve("mathml/later.mathml");
            Files.writeString(usedSidecar, MATHML, StandardCharsets.UTF_8);
            Files.writeString(unusedExistingSidecar, MATHML, StandardCharsets.UTF_8);
            this.manifest = sidecarRoot.resolve("manifest.tsv");
            Files.writeString(
                    manifest,
                    "/word/embeddings/oleObject1.bin\tmathml/eq1.mathml\n"
                            + "/word/media/elsewhere.wmf\tmathml/elsewhere.mathml\n"
                            + "/word/media/later.wmf\tmathml/later.mathml\n",
                    StandardCharsets.UTF_8
            );
            if (withOleObject) {
                writeSyntheticOleDocx(input);
            } else {
                writeMinimalDocx(input, minimalDocumentXml());
            }
            this.inputBytes = Files.readAllBytes(input);
            this.sidecarTreeBefore = snapshotTree(sidecarRoot);
        }

        private static void writeSyntheticOleDocx(Path docxPath) throws IOException {
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(docxPath))) {
                writeZipEntry(zip, "[Content_Types].xml",
                        "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                                + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                                + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                                + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
                                + "<Default Extension=\"bin\" ContentType=\"application/vnd.openxmlformats-officedocument.oleObject\"/>"
                                + "<Default Extension=\"wmf\" ContentType=\"image/x-wmf\"/>"
                                + "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>"
                                + "</Types>");
                writeZipEntry(zip, "_rels/.rels",
                        "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                                + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                                + "<Relationship Id=\"rId1\" Type=\"" + REL + "/officeDocument\" Target=\"word/document.xml\"/>"
                                + "</Relationships>");
                writeZipEntry(zip, "word/_rels/document.xml.rels",
                        "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                                + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                                + "<Relationship Id=\"rIdOle1\" Type=\"" + REL + "/oleObject\" Target=\"embeddings/oleObject1.bin\"/>"
                                + "<Relationship Id=\"rIdPreview1\" Type=\"" + REL + "/image\" Target=\"media/image1.wmf\"/>"
                                + "</Relationships>");
                writeZipEntry(zip, "word/document.xml",
                        "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                                + "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\""
                                + " xmlns:r=\"" + REL + "\" xmlns:o=\"urn:schemas-microsoft-com:office:office\" xmlns:v=\"urn:schemas-microsoft-com:vml\">"
                                + "<w:body><w:p><w:pPr><w:jc w:val=\"center\"/></w:pPr>"
                                + "<w:r><w:object>"
                                + "<v:shape id=\"_x0000_i101\" type=\"#_x0000_t75\" o:ole=\"\">"
                                + "<v:imagedata r:id=\"rIdPreview1\" o:title=\"\"/>"
                                + "</v:shape>"
                                + "<o:OLEObject Type=\"Embed\" ProgID=\"Equation.DSMT4\" ShapeID=\"_x0000_i101\" DrawAspect=\"Content\" ObjectID=\"_1\" r:id=\"rIdOle1\"/>"
                                + "</w:object></w:r></w:p></w:body></w:document>");
                writeZipEntry(zip, "word/embeddings/oleObject1.bin", "synthetic ole payload");
                writeZipEntry(zip, "word/media/image1.wmf", "synthetic preview bytes");
            }
        }
    }

    private static void writeMinimalDocx(Path docxPath, String documentXml) throws IOException {
        Files.createDirectories(docxPath.toAbsolutePath().normalize().getParent());
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(docxPath))) {
            writeZipEntry(
                    zip,
                    "[Content_Types].xml",
                    """
                            <?xml version="1.0" encoding="UTF-8"?>
                            <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                              <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                              <Default Extension="xml" ContentType="application/xml"/>
                              <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
                            </Types>
                            """
            );
            writeZipEntry(
                    zip,
                    "_rels/.rels",
                    """
                            <?xml version="1.0" encoding="UTF-8"?>
                            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
                            </Relationships>
                            """
            );
            writeZipEntry(
                    zip,
                    "word/_rels/document.xml.rels",
                    """
                            <?xml version="1.0" encoding="UTF-8"?>
                            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"/>
                            """
            );
            writeZipEntry(zip, "word/document.xml", documentXml);
        }
    }

    private static void writeZipEntry(ZipOutputStream zip, String name, String value) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(value.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static String minimalDocumentXml() {
        return String.join(
                "",
                List.of(
                        "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>",
                        "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">",
                        "<w:body><w:p><w:r><w:t>Hello</w:t></w:r></w:p></w:body>",
                        "</w:document>"
                )
        );
    }
}
