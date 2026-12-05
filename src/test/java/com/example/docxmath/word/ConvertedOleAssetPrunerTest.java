package com.example.docxmath.word;

import com.example.docxmath.DocxToHtmlCli;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.opc.PackageAccess;
import org.apache.poi.openxml4j.opc.PackagePart;
import org.apache.poi.openxml4j.opc.PackageRelationship;
import org.apache.poi.openxml4j.opc.PackagingURIHelper;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** {@code --patch-docx --prune-converted-ole-assets}: off by default, and narrow when on. */
final class ConvertedOleAssetPrunerTest {
    private static final String REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String MATHML = "<math xmlns=\"http://www.w3.org/1998/Math/MathML\"><mi>x</mi><mo>+</mo><mn>1</mn></math>";

    @Test
    void defaultPathKeepsEveryOlePartAndRelationship() throws Exception {
        Fixture fixture = new Fixture().object(1, true);
        Path output = fixture.dir.resolve("default.docx");

        DocxMathPatchMain patcher = fixture.patcher();
        DocxMathPatchMain.PatchSummary summary = patcher.patch(fixture.write(), output);

        assertEquals(1, summary.patchedBlocks() + summary.patchedInline());
        assertNull(patcher.lastPruneReport());
        assertTrue(names(output).containsAll(Set.of("word/embeddings/oleObject1.bin", "word/media/image1.wmf")));
        assertTrue(text(output, "word/_rels/document.xml.rels").contains("rIdOle1"));
        assertTrue(text(output, "word/_rels/document.xml.rels").contains("rIdPreview1"));
    }

    @Test
    void convertedObjectLosesItsOwnOleAndPreviewAndNothingElse() throws Exception {
        Fixture fixture = new Fixture().object(1, true).picture();
        Path input = fixture.write();
        Path plain = fixture.dir.resolve("default.docx");
        Path pruned = fixture.dir.resolve("pruned.docx");
        fixture.patcher().patch(input, plain);

        DocxMathPatchMain patcher = fixture.patcher();
        patcher.patch(input, pruned, true);

        ConvertedOleAssetPruner.Report report = patcher.lastPruneReport();
        assertEquals(List.of("/word/document.xml#rIdOle1", "/word/document.xml#rIdPreview1"), report.removedRelationships());
        assertEquals(List.of("/word/embeddings/oleObject1.bin", "/word/media/image1.wmf"), report.removedParts());
        Set<String> expected = new TreeSet<>(names(plain));
        expected.removeAll(Set.of("word/embeddings/oleObject1.bin", "word/media/image1.wmf"));
        assertEquals(expected, names(pruned));
        assertArrayEquals(bytes(plain, "word/document.xml"), bytes(pruned, "word/document.xml"));
        assertArrayEquals(bytes(plain, "word/media/picture.png"), bytes(pruned, "word/media/picture.png"));
        String relationships = text(pruned, "word/_rels/document.xml.rels");
        assertFalse(relationships.contains("rIdOle1"));
        assertFalse(relationships.contains("rIdPreview1"));
        assertTrue(relationships.contains("rIdPicture"), "an ordinary picture is outside the scope");
        assertTrue(relationships.contains("rIdLink"), "an external relationship is kept");
    }

    @Test
    void retainedObjectKeepsThePreviewItSharesWithAConvertedObject() throws Exception {
        // Object 1 is converted; object 2 has no sidecar and stays OLE. Both show the same preview relationship,
        // and both OLE payloads have the same bytes.
        Fixture fixture = new Fixture().object(1, true, "rIdShared", "media/shared.wmf").object(2, false, "rIdShared", "media/shared.wmf");
        Path pruned = fixture.dir.resolve("pruned.docx");

        DocxMathPatchMain patcher = fixture.patcher();
        DocxMathPatchMain.PatchSummary summary = patcher.patch(fixture.write(), pruned, true);

        assertEquals(1, summary.patchedBlocks() + summary.patchedInline());
        ConvertedOleAssetPruner.Report report = patcher.lastPruneReport();
        assertEquals(List.of("/word/document.xml#rIdOle1"), report.removedRelationships());
        assertEquals(List.of("/word/embeddings/oleObject1.bin"), report.removedParts());
        assertTrue(report.keptRelationships().get("/word/document.xml#rIdShared").startsWith("in use: 1 use site"));
        Set<String> names = names(pruned);
        assertFalse(names.contains("word/embeddings/oleObject1.bin"));
        assertTrue(names.contains("word/embeddings/oleObject2.bin"), "same bytes, different role: the retained payload stays");
        assertTrue(names.contains("word/media/shared.wmf"));
        String relationships = text(pruned, "word/_rels/document.xml.rels");
        assertTrue(relationships.contains("rIdShared"));
        assertTrue(relationships.contains("rIdOle2"));
        assertTrue(text(pruned, "word/document.xml").contains("r:id=\"rIdShared\""));
    }

    @Test
    void previewStillShownByTheHeaderIsKeptAndSameIdInAnotherOwnerIsAnotherRelationship() throws Exception {
        // The header shows the preview part of the converted object through its own relationship, which has the
        // same id string as the body relationship. The header also reuses the id string of the body OLE
        // relationship for an unrelated picture.
        Fixture fixture = new Fixture().object(1, true).header(
                "<Relationship Id=\"rIdPreview1\" Type=\"" + REL + "/image\" Target=\"media/image1.wmf\"/>"
                        + "<Relationship Id=\"rIdOle1\" Type=\"" + REL + "/image\" Target=\"media/header.png\"/>",
                List.of("rIdPreview1", "rIdOle1"));
        Path pruned = fixture.dir.resolve("pruned.docx");

        DocxMathPatchMain patcher = fixture.patcher();
        patcher.patch(fixture.write(), pruned, true);

        ConvertedOleAssetPruner.Report report = patcher.lastPruneReport();
        assertEquals(List.of("/word/document.xml#rIdOle1", "/word/document.xml#rIdPreview1"), report.removedRelationships());
        assertEquals(List.of("/word/embeddings/oleObject1.bin"), report.removedParts());
        assertEquals("1 other relationship(s) still point to it", report.keptParts().get("/word/media/image1.wmf"));
        Set<String> names = names(pruned);
        assertTrue(names.containsAll(Set.of("word/media/image1.wmf", "word/media/header.png", "word/header1.xml")));
        assertFalse(names.contains("word/embeddings/oleObject1.bin"));
        String headerRelationships = text(pruned, "word/_rels/header1.xml.rels");
        assertTrue(headerRelationships.contains("Id=\"rIdPreview1\""));
        assertTrue(headerRelationships.contains("Id=\"rIdOle1\""));
        String bodyRelationships = text(pruned, "word/_rels/document.xml.rels");
        assertFalse(bodyRelationships.contains("rIdPreview1"));
        assertFalse(bodyRelationships.contains("rIdOle1"));
    }

    @Test
    void previewSharedWithHeaderAndFooterUnderAnotherLetterCaseIsTheSamePartAndStays() throws Exception {
        // Header and footer show the preview of the converted object through their own relationships, and both
        // spell the target in upper case. The package treats part names without regard to letter case, so these
        // are relationships to the one part word/media/image1.wmf.
        Fixture fixture = new Fixture().object(1, true)
                .header("<Relationship Id=\"rIdShared\" Type=\"" + REL + "/image\" Target=\"media/IMAGE1.WMF\"/>", List.of("rIdShared"))
                .footer("<Relationship Id=\"rIdFooterShared\" Type=\"" + REL + "/image\" Target=\"media/IMAGE1.WMF\"/>", List.of("rIdFooterShared"));
        Path input = fixture.write();
        Path plain = fixture.dir.resolve("default.docx");
        Path pruned = fixture.dir.resolve("pruned.docx");
        fixture.patcher().patch(input, plain);

        DocxMathPatchMain patcher = fixture.patcher();
        DocxMathPatchMain.PatchSummary summary = patcher.patch(input, pruned, true);

        assertEquals(1, summary.patchedBlocks() + summary.patchedInline());
        ConvertedOleAssetPruner.Report report = patcher.lastPruneReport();
        assertEquals(List.of("/word/document.xml#rIdOle1", "/word/document.xml#rIdPreview1"), report.removedRelationships());
        assertEquals(List.of("/word/embeddings/oleObject1.bin"), report.removedParts());
        assertEquals(Map.of("/word/media/image1.wmf", "2 other relationship(s) still point to it"), report.keptParts());
        // In the ZIP: the payload is gone, the image is one entry under its own name with its bytes.
        Set<String> names = names(pruned);
        assertFalse(names.contains("word/embeddings/oleObject1.bin"));
        assertEquals(List.of("word/media/image1.wmf"),
                names.stream().filter(name -> name.equalsIgnoreCase("word/media/image1.wmf")).toList());
        assertArrayEquals(bytes(input, "word/media/image1.wmf"), bytes(pruned, "word/media/image1.wmf"));
        String bodyRelationships = text(pruned, "word/_rels/document.xml.rels");
        assertFalse(bodyRelationships.contains("rIdOle1") || bodyRelationships.contains("rIdPreview1"));
        // The kept relationships are the ones of the default output, spelling included, and still reach the part
        // as the package resolves them.
        assertArrayEquals(bytes(plain, "word/_rels/header1.xml.rels"), bytes(pruned, "word/_rels/header1.xml.rels"));
        assertArrayEquals(bytes(plain, "word/_rels/footer1.xml.rels"), bytes(pruned, "word/_rels/footer1.xml.rels"));
        assertTrue(text(pruned, "word/_rels/header1.xml.rels").contains("Target=\"media/IMAGE1.WMF\""));
        assertTrue(text(pruned, "word/_rels/footer1.xml.rels").contains("Target=\"media/IMAGE1.WMF\""));
        assertArrayEquals(bytes(plain, "word/document.xml"), bytes(pruned, "word/document.xml"));
        assertEquals("/word/media/image1.wmf", resolvedTarget(pruned, "/word/header1.xml", "rIdShared"));
        assertEquals("/word/media/image1.wmf", resolvedTarget(pruned, "/word/footer1.xml", "rIdFooterShared"));
        try (InputStream in = Files.newInputStream(pruned); XWPFDocument document = new XWPFDocument(in)) {
            assertEquals(1, document.getHeaderList().size());
            assertEquals(1, document.getFooterList().size());
        }
    }

    @Test
    void bodyTargetInAnotherLetterCaseIsCountedAndRemovedUnderTheNameOfThePart() throws Exception {
        // The other way round: the body relationship of the converted object spells the preview target in upper
        // case, header and footer use the name of the entry. Still one part with three incoming relationships.
        Fixture shared = new Fixture().object(1, true).retarget("rIdPreview1", "media/IMAGE1.WMF")
                .header("<Relationship Id=\"rIdShared\" Type=\"" + REL + "/image\" Target=\"media/image1.wmf\"/>", List.of("rIdShared"))
                .footer("<Relationship Id=\"rIdFooterShared\" Type=\"" + REL + "/image\" Target=\"media/image1.wmf\"/>", List.of("rIdFooterShared"));
        Path sharedInput = shared.write();
        Path sharedPruned = shared.dir.resolve("pruned.docx");

        DocxMathPatchMain sharedPatcher = shared.patcher();
        sharedPatcher.patch(sharedInput, sharedPruned, true);

        assertEquals(List.of("/word/document.xml#rIdOle1", "/word/document.xml#rIdPreview1"), sharedPatcher.lastPruneReport().removedRelationships());
        assertEquals(List.of("/word/embeddings/oleObject1.bin"), sharedPatcher.lastPruneReport().removedParts());
        assertEquals(Map.of("/word/media/image1.wmf", "2 other relationship(s) still point to it"), sharedPatcher.lastPruneReport().keptParts());
        assertArrayEquals(bytes(sharedInput, "word/media/image1.wmf"), bytes(sharedPruned, "word/media/image1.wmf"));
        assertEquals("/word/media/image1.wmf", resolvedTarget(sharedPruned, "/word/header1.xml", "rIdShared"));
        assertEquals("/word/media/image1.wmf", resolvedTarget(sharedPruned, "/word/footer1.xml", "rIdFooterShared"));

        // Nobody else uses it: the part is removed, and the report and the ZIP name it as the package does.
        Fixture alone = new Fixture().object(1, true).retarget("rIdPreview1", "media/IMAGE1.WMF").picture();
        Path alonePruned = alone.dir.resolve("pruned.docx");

        DocxMathPatchMain alonePatcher = alone.patcher();
        alonePatcher.patch(alone.write(), alonePruned, true);

        assertEquals(List.of("/word/embeddings/oleObject1.bin", "/word/media/image1.wmf"), alonePatcher.lastPruneReport().removedParts());
        assertTrue(alonePatcher.lastPruneReport().keptParts().isEmpty());
        Set<String> names = names(alonePruned);
        assertTrue(names.stream().noneMatch(name -> name.equalsIgnoreCase("word/media/image1.wmf")), names.toString());
        assertTrue(names.contains("word/media/picture.png"));
    }

    @Test
    void paragraphWhoseMultiObjectPlanWasRolledBackKeepsItsAssets() throws Exception {
        // Objects 1 and 2 share a paragraph whose plan is rejected by the injector; object 3 converts on its own.
        Fixture fixture = new Fixture().inlinePair(1, 2).object(3, true);
        Path pruned = fixture.dir.resolve("pruned.docx");
        boolean[] planSeen = {false};
        XmlBeansOmmlInjector real = new XmlBeansOmmlInjector();
        OmmlInjector rejectingPlans = new OmmlInjector() {
            @Override
            public boolean inject(MathOccurrence occurrence, String ommlXml) {
                return real.inject(occurrence, ommlXml);
            }

            @Override
            public boolean inject(MultiObjectPatchPlan patchPlan) {
                planSeen[0] = true;
                return false;
            }
        };
        DocxMathPatchMain patcher = new DocxMathPatchMain(
                ManifestMathSidecarRepository.load(fixture.manifest()), new BasicMathmlNormalizer(),
                new XsltMathmlToOmmlConverter(), rejectingPlans, new DocxWalker(new PoiMathSourceDetector()),
                new InlineSafetyEvaluator(), new MultiObjectSafetyEvaluator(), DocxMathPatchMain.LogLevel.SUMMARY);

        DocxMathPatchMain.PatchSummary summary = patcher.patch(fixture.write(), pruned, true);

        assertTrue(planSeen[0], "the multi-object plan reached the injector");
        assertEquals(1, summary.patchedBlocks() + summary.patchedInline());
        assertEquals(List.of("/word/embeddings/oleObject3.bin", "/word/media/image3.wmf"), patcher.lastPruneReport().removedParts());
        assertTrue(names(pruned).containsAll(Set.of("word/embeddings/oleObject1.bin", "word/media/image1.wmf",
                "word/embeddings/oleObject2.bin", "word/media/image2.wmf")));
        String relationships = text(pruned, "word/_rels/document.xml.rels");
        assertTrue(relationships.contains("rIdOle1") && relationships.contains("rIdPreview2"));
    }

    @Test
    void nothingConvertedMeansAByteCopyAndNothingPruned() throws Exception {
        Fixture fixture = new Fixture().object(1, false);
        Path input = fixture.write();
        Path output = fixture.dir.resolve("pruned.docx");

        DocxMathPatchMain patcher = fixture.patcher();
        patcher.patch(input, output, true);

        assertArrayEquals(Files.readAllBytes(input), Files.readAllBytes(output));
        assertEquals(0, patcher.lastPruneReport().removedRelationships().size());
    }

    @Test
    void refusesAnExistingOutputAndTheInputItselfWithoutTouchingThem() throws Exception {
        Fixture fixture = new Fixture().object(1, true);
        Path input = fixture.write();
        Path existing = fixture.dir.resolve("existing.docx");
        Files.writeString(existing, "keep me");
        byte[] inputBytes = Files.readAllBytes(input);

        assertThrows(ConvertedOleAssetPruner.PruneRefusedException.class, () -> fixture.patcher().patch(input, existing, true));
        assertThrows(ConvertedOleAssetPruner.PruneRefusedException.class, () -> fixture.patcher().patch(input, input, true));

        assertEquals("keep me", Files.readString(existing));
        assertArrayEquals(inputBytes, Files.readAllBytes(input));
        try (var files = Files.list(fixture.dir)) {
            assertTrue(files.noneMatch(path -> path.getFileName().toString().contains(".tmp")), "no temporary file is left behind");
        }
    }

    @Test
    void cliFlagPrunesAndReportsWhileTheSameCommandWithoutItDoesNot() throws Exception {
        Fixture fixture = new Fixture().object(1, true).object(2, false);
        Path input = fixture.write();
        Path manifest = fixture.manifest();
        Path plain = fixture.dir.resolve("cli-default.docx");
        Path pruned = fixture.dir.resolve("cli-pruned.docx");
        Path plainLog = fixture.dir.resolve("default.jsonl");
        Path prunedLog = fixture.dir.resolve("pruned.jsonl");

        DocxToHtmlCli.main(new String[]{"--patch-docx", input.toString(), plain.toString(),
                "--mathml-manifest", manifest.toString(), "--patch-summary-jsonl", plainLog.toString()});
        DocxToHtmlCli.main(new String[]{"--patch-docx", input.toString(), pruned.toString(),
                "--mathml-manifest", manifest.toString(), "--patch-summary-jsonl", prunedLog.toString(),
                "--prune-converted-ole-assets"});

        assertTrue(names(plain).contains("word/embeddings/oleObject1.bin"));
        assertFalse(Files.readString(plainLog).contains("ole_asset_pruning"));
        assertFalse(names(pruned).contains("word/embeddings/oleObject1.bin"));
        assertTrue(names(pruned).containsAll(Set.of("word/embeddings/oleObject2.bin", "word/media/image2.wmf")));
        assertArrayEquals(bytes(plain, "word/document.xml"), bytes(pruned, "word/document.xml"));
        String record = Files.readString(prunedLog);
        assertTrue(record.contains("\"ole_asset_pruning\":{\"converted_objects\":1,\"relationships_removed\":2,\"parts_removed\":2,"
                + "\"relationships_kept_in_use\":0,\"relationships_kept_undetermined\":0,\"parts_kept_shared\":0}"), record);
        String withoutPruning = record.replaceAll(",\"ole_asset_pruning\":\\{[^}]*}", "").replace("cli-pruned.docx", "cli-default.docx");
        assertEquals(Files.readString(plainLog), withoutPruning, "the rest of the record is the default record");
    }

    // --patch-summary-jsonl with the flag: the record is appended after the output is published, so the summary
    // path must not be one of the files of the run. These tests go through the real entry point in a child JVM.

    @Test
    void cliRefusesASummaryJsonlThatIsTheSourceDocxBeforeWritingAnything() throws Exception {
        Fixture fixture = new Fixture().object(1, true);
        Path input = fixture.write();
        Path output = fixture.dir.resolve("out.docx");
        byte[] inputBytes = Files.readAllBytes(input);

        CliRun run = cli(fixture.dir, "--patch-docx", input.toString(), output.toString(),
                "--mathml-manifest", fixture.manifest().toString(), "--prune-converted-ole-assets",
                "--patch-summary-jsonl", input.toString());

        assertRefusedBeforeWriting(run, input, "input DOCX", fixture, inputBytes, output);
    }

    @Test
    void cliRefusesASummaryJsonlThatIsTheOutputDocxAboutToBeCreated() throws Exception {
        Fixture fixture = new Fixture().object(1, true);
        Path input = fixture.write();
        Path output = fixture.dir.resolve("out.docx");
        byte[] inputBytes = Files.readAllBytes(input);

        CliRun run = cli(fixture.dir, "--patch-docx", input.toString(), output.toString(),
                "--mathml-manifest", fixture.manifest().toString(), "--prune-converted-ole-assets",
                "--patch-summary-jsonl", output.toString());

        assertRefusedBeforeWriting(run, output, "output DOCX", fixture, inputBytes, output);
    }

    @Test
    void cliRefusesTheSameCollisionsWhenNothingIsConverted() throws Exception {
        // Without a sidecar the opt-in path publishes a byte copy of the input; the summary must not land in it.
        Fixture fixture = new Fixture().object(1, false);
        Path input = fixture.write();
        Path output = fixture.dir.resolve("out.docx");
        byte[] inputBytes = Files.readAllBytes(input);

        CliRun onInput = cli(fixture.dir, "--patch-docx", input.toString(), output.toString(),
                "--prune-converted-ole-assets", "--patch-summary-jsonl", input.toString());
        assertRefusedBeforeWriting(onInput, input, "input DOCX", fixture, inputBytes, output);

        CliRun onOutput = cli(fixture.dir, "--patch-docx", input.toString(), output.toString(),
                "--prune-converted-ole-assets", "--patch-summary-jsonl", output.toString());
        assertRefusedBeforeWriting(onOutput, output, "output DOCX", fixture, inputBytes, output);
    }

    @Test
    void cliKeepsRefusingAnExistingOutputWhetherOrNotTheSummaryNamesIt() throws Exception {
        Fixture fixture = new Fixture().object(1, true);
        Path input = fixture.write();
        Path existing = fixture.dir.resolve("existing.docx");
        Files.writeString(existing, "keep me");
        Path summary = fixture.dir.resolve("summary.jsonl");
        byte[] inputBytes = Files.readAllBytes(input);

        CliRun summaryIsOutput = cli(fixture.dir, "--patch-docx", input.toString(), existing.toString(),
                "--mathml-manifest", fixture.manifest().toString(), "--prune-converted-ole-assets",
                "--patch-summary-jsonl", existing.toString());
        CliRun separateSummary = cli(fixture.dir, "--patch-docx", input.toString(), existing.toString(),
                "--mathml-manifest", fixture.manifest().toString(), "--prune-converted-ole-assets",
                "--patch-summary-jsonl", summary.toString());

        assertEquals(2, summaryIsOutput.exit(), summaryIsOutput.toString());
        assertTrue(summaryIsOutput.stderr().contains("--patch-summary-jsonl"), summaryIsOutput.toString());
        assertTrue(summaryIsOutput.stderr().contains(existing.toString()), summaryIsOutput.toString());
        assertEquals(2, separateSummary.exit(), separateSummary.toString());
        assertTrue(separateSummary.stderr().contains("--prune-converted-ole-assets: pruning does not overwrite an existing output: " + existing),
                separateSummary.toString());
        assertEquals("keep me", Files.readString(existing));
        assertArrayEquals(inputBytes, Files.readAllBytes(input));
        assertFalse(Files.exists(summary), "a refused run leaves no summary record");
        assertNoTemporaryFiles(fixture.dir);
    }

    @Test
    void cliRefusesOtherSpellingsOfTheSourceAndOfTheOutputAsSummaryJsonl() throws Exception {
        // input.docx through a ".." segment
        Alias dotDot = new Alias();
        Files.createDirectories(dotDot.dir.resolve("sub"));
        dotDot.refused(dotDot.dir + "/sub/../input.docx", dotDot.input, "input DOCX");

        // the output through a relative path and a "." segment, resolved against the working directory
        Alias relative = new Alias();
        relative.refused("./out.docx", relative.output, "output DOCX");

        // the output named with another letter case: the same file on macOS and Windows volumes
        Alias letterCase = new Alias();
        letterCase.refused(letterCase.dir.resolve("OUT.DOCX").toString(), letterCase.output, "output DOCX");

        // the manifest is an input of the run as well
        Alias manifest = new Alias();
        Path manifestPath = manifest.fixture.manifest();
        byte[] manifestBytes = Files.readAllBytes(manifestPath);
        manifest.refused(manifestPath.toString(), manifestPath, "MathML manifest");
        assertArrayEquals(manifestBytes, Files.readAllBytes(manifestPath));
    }

    @Test
    void cliRefusesLinksThatLeadToTheSourceOrToTheOutputAsSummaryJsonl() throws Exception {
        // a hard link to the input: another name, the same file
        Alias hardLink = new Alias();
        Path linked = hardLink.dir.resolve("summary.jsonl");
        assumeTrue(link(() -> Files.createLink(linked, hardLink.input)), "hard links are not available here");
        hardLink.refused(linked.toString(), hardLink.input, "input DOCX");

        // a symbolic link to the input
        Alias toInput = new Alias();
        Path link = toInput.dir.resolve("summary.jsonl");
        assumeTrue(link(() -> Files.createSymbolicLink(link, toInput.input)), "symbolic links are not available here");
        toInput.refused(link.toString(), toInput.input, "input DOCX");

        // a dangling symbolic link whose target is the output that the run is about to create
        Alias dangling = new Alias();
        Path danglingLink = dangling.dir.resolve("summary.jsonl");
        Files.createSymbolicLink(danglingLink, Path.of("out.docx"));
        dangling.refused(danglingLink.toString(), dangling.output, "output DOCX");
        assertTrue(Files.isSymbolicLink(danglingLink) && !Files.exists(danglingLink), "the link is still dangling");

        // the output reached through a directory that is a symbolic link
        Alias parent = new Alias();
        Files.createSymbolicLink(parent.dir.resolve("alias"), parent.dir);
        parent.refused(parent.dir.resolve("alias").resolve("out.docx").toString(), parent.output, "output DOCX");

        // a link that cannot be resolved is not a reason to go on
        Alias loop = new Alias();
        Path a = loop.dir.resolve("a.jsonl");
        Path b = loop.dir.resolve("b.jsonl");
        Files.createSymbolicLink(a, b);
        Files.createSymbolicLink(b, a);
        CliRun unresolved = loop.run(a.toString());
        assertEquals(2, unresolved.exit(), unresolved.toString());
        assertTrue(unresolved.stderr().contains("--patch-summary-jsonl") && unresolved.stderr().contains(a.toString()), unresolved.toString());
        loop.assertNothingWritten();
    }

    @Test
    void cliRefusesASummaryJsonlThatIsAMathmlSidecarOfTheManifest() throws Exception {
        // the sidecar of the object that would be converted
        Alias direct = new Alias();
        direct.refused(direct.sidecar(1).toString(), direct.sidecar(1), "MathML sidecar");

        // the same file through a relative path with a ".." segment
        Alias relative = new Alias();
        relative.refused("sidecars/mathml/../mathml/eq1.mathml", relative.sidecar(1), "MathML sidecar");

        // a sidecar that the manifest lists for a part this document does not have: loaded, not read in this run
        Alias unused = new Alias(fixture -> fixture.sidecarLine("/word/media/elsewhere.wmf", "mathml/elsewhere.mathml", true));
        Path elsewhere = unused.dir.resolve("sidecars/mathml/elsewhere.mathml");
        unused.refused(elsewhere.toString(), elsewhere, "MathML sidecar");

        // a sidecar that the manifest names and that does not exist yet: the summary would create it
        Alias absent = new Alias(fixture -> fixture.sidecarLine("/word/media/later.wmf", "mathml/later.mathml", false));
        Path later = absent.dir.resolve("sidecars/mathml/later.mathml");
        absent.refused(later.toString(), later, "MathML sidecar");
        assertFalse(Files.exists(later));
    }

    @Test
    void cliRefusesLinksToAMathmlSidecarAsSummaryJsonl() throws Exception {
        Alias hardLink = new Alias();
        Path linked = hardLink.dir.resolve("summary.jsonl");
        assumeTrue(link(() -> Files.createLink(linked, hardLink.sidecar(1))), "hard links are not available here");
        hardLink.refused(linked.toString(), hardLink.sidecar(1), "MathML sidecar");

        Alias symbolic = new Alias();
        Path link = symbolic.dir.resolve("summary.jsonl");
        assumeTrue(link(() -> Files.createSymbolicLink(link, symbolic.sidecar(1))), "symbolic links are not available here");
        symbolic.refused(link.toString(), symbolic.sidecar(1), "MathML sidecar");

        // the sidecar reached through a directory that is a symbolic link
        Alias parent = new Alias();
        Files.createSymbolicLink(parent.dir.resolve("alias"), parent.dir.resolve("sidecars"));
        parent.refused(parent.dir.resolve("alias/mathml/eq1.mathml").toString(), parent.sidecar(1), "MathML sidecar");
    }

    @Test
    void cliWritesASeparateSummaryJsonlAppendsToItAndPrintsTheRecordOnStdoutWhenAsked() throws Exception {
        Fixture fixture = new Fixture().object(1, true).object(2, false);
        Path input = fixture.write();
        Path manifest = fixture.manifest();
        Path first = fixture.dir.resolve("first.docx");
        Path second = fixture.dir.resolve("second.docx");
        Path third = fixture.dir.resolve("third.docx");
        Path summary = fixture.dir.resolve("reports").resolve("run").resolve("summary.jsonl");
        byte[] inputBytes = Files.readAllBytes(input);
        Map<String, String> sidecarsBefore = tree(manifest.getParent());
        ObjectMapper json = new ObjectMapper();

        CliRun run = cli(fixture.dir, "--patch-docx", input.toString(), first.toString(), "--mathml-manifest", manifest.toString(),
                "--prune-converted-ole-assets", "--patch-summary-jsonl", summary.toString());

        assertEquals(0, run.exit(), run.toString());
        assertArrayEquals(inputBytes, Files.readAllBytes(input));
        assertTrue(run.stdout().contains("Patch summary: scanned=2 block=1 inline=0"), run.toString());
        assertTrue(run.stdout().contains("OLE asset pruning: converted_objects=1 relationships_removed=2 parts_removed=2"), run.toString());
        List<String> lines = Files.readAllLines(summary);
        assertEquals(1, lines.size());
        JsonNode record = json.readTree(lines.get(0));
        assertEquals("docx_to_docx_native_omml", record.path("patch_mode").asText());
        assertEquals(input.toAbsolutePath().normalize().toString(), record.path("input").asText());
        assertEquals(first.toAbsolutePath().normalize().toString(), record.path("output").asText());
        assertEquals(1, record.path("block").asInt() + record.path("inline").asInt());
        JsonNode pruning = record.path("ole_asset_pruning");
        assertEquals(Set.of("converted_objects", "relationships_removed", "parts_removed", "relationships_kept_in_use",
                "relationships_kept_undetermined", "parts_kept_shared"), fieldNames(pruning));
        assertEquals(1, pruning.path("converted_objects").asInt());
        assertEquals(2, pruning.path("relationships_removed").asInt());
        assertEquals(2, pruning.path("parts_removed").asInt());
        assertEquals(0, pruning.path("relationships_kept_in_use").asInt());
        assertEquals(0, pruning.path("relationships_kept_undetermined").asInt());
        assertEquals(0, pruning.path("parts_kept_shared").asInt());

        // The output is a new, readable DOCX: checked as a ZIP and through the document API.
        Set<String> names = names(first);
        assertFalse(names.contains("word/embeddings/oleObject1.bin") || names.contains("word/media/image1.wmf"));
        assertTrue(names.containsAll(Set.of("word/embeddings/oleObject2.bin", "word/media/image2.wmf")));
        try (InputStream in = Files.newInputStream(first); XWPFDocument document = new XWPFDocument(in)) {
            assertNull(document.getPackagePart().getRelationship("rIdOle1"));
            assertNull(document.getPackagePart().getRelationship("rIdPreview1"));
            assertNotNull(document.getPackagePart().getRelationship("rIdOle2"));
            assertNotNull(document.getPackagePart().getRelationship("rIdPreview2"));
            int equations = 0;
            for (XWPFParagraph paragraph : document.getParagraphs()) {
                equations += paragraph.getCTP().sizeOfOMathArray() + paragraph.getCTP().sizeOfOMathParaArray();
            }
            assertEquals(1, equations, "one object became OMML");
        }
        String body = text(first, "word/document.xml");
        assertTrue(body.contains("r:id=\"rIdOle2\"") && !body.contains("rIdOle1"), "the retained object still names its payload");

        // A second run appends to the same report; with the stdout switch the record is also what stdout carries.
        CliRun again = cli(fixture.dir, "--patch-docx", input.toString(), second.toString(), "--mathml-manifest", manifest.toString(),
                "--prune-converted-ole-assets", "--patch-summary-jsonl", summary.toString(), "--patch-summary-jsonl-stdout");

        assertEquals(0, again.exit(), again.toString());
        List<String> appended = Files.readAllLines(summary);
        assertEquals(2, appended.size());
        assertEquals(lines.get(0), appended.get(0), "the earlier record is left as it was");
        assertEquals(second.toAbsolutePath().normalize().toString(), json.readTree(appended.get(1)).path("output").asText());
        assertEquals(appended.get(1), again.stdout().strip(), "stdout carries exactly the appended record");
        assertArrayEquals(bytes(first, "word/document.xml"), bytes(second, "word/document.xml"));

        // The stdout route alone writes no report file.
        CliRun stdoutOnly = cli(fixture.dir, "--patch-docx", input.toString(), third.toString(), "--mathml-manifest", manifest.toString(),
                "--prune-converted-ole-assets", "--patch-summary-jsonl-stdout");

        assertEquals(0, stdoutOnly.exit(), stdoutOnly.toString());
        JsonNode printed = json.readTree(stdoutOnly.stdout().strip());
        assertEquals(third.toAbsolutePath().normalize().toString(), printed.path("output").asText());
        assertEquals(pruning, printed.path("ole_asset_pruning"));
        assertEquals(2, Files.readAllLines(summary).size());
        assertArrayEquals(inputBytes, Files.readAllBytes(input));
        assertEquals(sidecarsBefore, tree(manifest.getParent()), "manifest and sidecars are as they were");
        assertNoTemporaryFiles(fixture.dir);
    }

    // ---------------------------------------------------------------------------------------------------------

    private record CliRun(int exit, String stdout, String stderr) {
    }

    /** Runs the real entry point in a child JVM, so the exit code and both streams are the ones a user gets. */
    private static CliRun cli(Path workingDirectory, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), DocxToHtmlCli.class.getName()));
        command.addAll(List.of(args));
        Path stdout = Files.createTempFile("prune-cli-", ".out");
        Path stderr = Files.createTempFile("prune-cli-", ".err");
        try {
            Process process = new ProcessBuilder(command).directory(workingDirectory.toFile())
                    .redirectOutput(stdout.toFile()).redirectError(stderr.toFile()).start();
            if (!process.waitFor(180, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new AssertionError("the CLI did not finish: " + List.of(args));
            }
            return new CliRun(process.exitValue(), Files.readString(stdout), Files.readString(stderr));
        } finally {
            Files.deleteIfExists(stdout);
            Files.deleteIfExists(stderr);
        }
    }

    /** One collision case in a directory of its own: input.docx exists, out.docx does not. */
    private static final class Alias {
        private final Fixture fixture = new Fixture().object(1, true);
        private final Path dir = fixture.dir;
        private final Path input;
        private final Path manifest;
        private final Path output = dir.resolve("out.docx");
        private final byte[] inputBytes;

        Alias() throws IOException {
            this(fixture -> { });
        }

        Alias(java.util.function.Consumer<Fixture> more) throws IOException {
            more.accept(fixture);
            input = fixture.write();
            manifest = fixture.manifest();
            inputBytes = Files.readAllBytes(input);
        }

        Path sidecar(int n) {
            return dir.resolve("sidecars").resolve("mathml").resolve("eq" + n + ".mathml");
        }

        CliRun run(String summaryArgument) throws Exception {
            return cli(dir, "--patch-docx", input.toString(), output.toString(), "--mathml-manifest", manifest.toString(),
                    "--prune-converted-ole-assets", "--patch-summary-jsonl", summaryArgument);
        }

        void refused(String summaryArgument, Path collidesWith, String role) throws Exception {
            Map<String, String> sidecarsBefore = tree(manifest.getParent());
            CliRun run = run(summaryArgument);
            assertRefusedBeforeWriting(run, collidesWith, role, fixture, inputBytes, output);
            assertEquals(sidecarsBefore, tree(manifest.getParent()), "manifest and sidecars are byte-identical");
        }

        void assertNothingWritten() throws IOException {
            assertArrayEquals(inputBytes, Files.readAllBytes(input));
            assertFalse(Files.exists(output, LinkOption.NOFOLLOW_LINKS), "the output was not created");
            assertNoTemporaryFiles(dir);
        }
    }

    private static void assertRefusedBeforeWriting(CliRun run, Path collidesWith, String role, Fixture fixture,
                                                   byte[] inputBytes, Path output) throws IOException {
        assertEquals(2, run.exit(), run.toString());
        assertEquals("", run.stdout(), "a refused run prints no summary");
        assertTrue(run.stderr().contains("--patch-summary-jsonl"), run.toString());
        assertTrue(run.stderr().contains(role + " " + collidesWith.toAbsolutePath().normalize()), run.toString());
        assertArrayEquals(inputBytes, Files.readAllBytes(fixture.dir.resolve("input.docx")), "the input is byte-identical");
        assertFalse(Files.exists(output, LinkOption.NOFOLLOW_LINKS), "the output was not created");
        assertNoTemporaryFiles(fixture.dir);
    }

    private static void assertNoTemporaryFiles(Path dir) throws IOException {
        try (var files = Files.list(dir)) {
            assertTrue(files.noneMatch(path -> path.getFileName().toString().contains(".tmp")), "no temporary file is left behind");
        }
    }

    private interface LinkAttempt {
        void create() throws IOException;
    }

    /** False where the platform or the account cannot create this kind of link. */
    private static boolean link(LinkAttempt attempt) {
        try {
            attempt.create();
            return true;
        } catch (IOException | UnsupportedOperationException | SecurityException ex) {
            return false;
        }
    }

    /** Every regular file below a directory, with its content: the manifest and the sidecars it points to. */
    private static Map<String, String> tree(Path directory) throws IOException {
        Map<String, String> files = new TreeMap<>();
        try (var paths = Files.walk(directory)) {
            for (Path file : paths.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)).toList()) {
                files.put(directory.relativize(file).toString(), Files.readString(file));
            }
        }
        return files;
    }

    /** Name of the part that a relationship of {@code owner} reaches, resolved the way the package does it. */
    private static String resolvedTarget(Path docx, String owner, String relationshipId) throws Exception {
        try (OPCPackage pkg = OPCPackage.open(docx.toFile(), PackageAccess.READ)) {
            PackageRelationship relationship = pkg.getPart(PackagingURIHelper.createPartName(owner)).getRelationship(relationshipId);
            PackagePart target = pkg.getPart(PackagingURIHelper.createPartName(relationship.getTargetURI()));
            return target == null ? null : target.getPartName().getName();
        }
    }

    private static Set<String> fieldNames(JsonNode node) {
        Set<String> names = new TreeSet<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private static Set<String> names(Path docx) throws IOException {
        try (ZipFile zip = new ZipFile(docx.toFile())) {
            Set<String> names = new TreeSet<>();
            zip.stream().forEach(entry -> names.add(entry.getName()));
            return names;
        }
    }

    private static byte[] bytes(Path docx, String entry) throws IOException {
        try (ZipFile zip = new ZipFile(docx.toFile())) {
            return zip.getInputStream(zip.getEntry(entry)).readAllBytes();
        }
    }

    private static String text(Path docx, String entry) throws IOException {
        return new String(bytes(docx, entry), StandardCharsets.UTF_8);
    }

    /** A minimal synthetic package; object {@code n} uses rIdOle{n} and, unless told otherwise, rIdPreview{n}. */
    private static final class Fixture {
        private final Path dir;
        private final List<String> paragraphs = new ArrayList<>();
        private final Map<String, String> relationships = new LinkedHashMap<>();
        private final Map<String, byte[]> parts = new LinkedHashMap<>();
        private final List<Integer> withSidecar = new ArrayList<>();
        private String headerRelationships;
        private List<String> headerPictureIds = List.of();
        private String footerRelationships;
        private List<String> footerPictureIds = List.of();
        private final List<String[]> extraSidecarLines = new ArrayList<>(); // part name, relative file, "true" to create it

        Fixture() throws IOException {
            dir = Files.createTempDirectory("prune-converted-ole");
        }

        Fixture object(int n, boolean sidecar) {
            return object(n, sidecar, "rIdPreview" + n, "media/image" + n + ".wmf");
        }

        Fixture object(int n, boolean sidecar, String previewId, String previewTarget) {
            declare(n, sidecar, previewId, previewTarget);
            paragraphs.add("<w:p><w:pPr><w:jc w:val=\"center\"/></w:pPr>" + objectRun(n, previewId) + "</w:p>");
            return this;
        }

        Fixture inlinePair(int first, int second) {
            declare(first, true, "rIdPreview" + first, "media/image" + first + ".wmf");
            declare(second, true, "rIdPreview" + second, "media/image" + second + ".wmf");
            paragraphs.add("<w:p><w:r><w:t xml:space=\"preserve\">Cho </w:t></w:r>" + objectRun(first, "rIdPreview" + first)
                    + "<w:r><w:t xml:space=\"preserve\"> và </w:t></w:r>" + objectRun(second, "rIdPreview" + second)
                    + "<w:r><w:t>.</w:t></w:r></w:p>");
            return this;
        }

        Fixture picture() {
            relationships.put("rIdPicture", "<Relationship Id=\"rIdPicture\" Type=\"" + REL + "/image\" Target=\"media/picture.png\"/>");
            relationships.put("rIdLink", "<Relationship Id=\"rIdLink\" Type=\"" + REL + "/hyperlink\" Target=\"https://example.invalid/\" TargetMode=\"External\"/>");
            parts.put("word/media/picture.png", "ordinary picture".getBytes(StandardCharsets.UTF_8));
            paragraphs.add("<w:p><w:r><w:pict><v:shape id=\"pic\" style=\"width:10pt;height:10pt\"><v:imagedata r:id=\"rIdPicture\"/></v:shape></w:pict></w:r>"
                    + "<w:hyperlink r:id=\"rIdLink\"><w:r><w:t>link</w:t></w:r></w:hyperlink></w:p>");
            return this;
        }

        Fixture header(String headerRelationshipsXml, List<String> pictureIds) {
            headerRelationships = headerRelationshipsXml;
            headerPictureIds = pictureIds;
            relationships.put("rIdHeader1", "<Relationship Id=\"rIdHeader1\" Type=\"" + REL + "/header\" Target=\"header1.xml\"/>");
            parts.put("word/media/header.png", "header picture".getBytes(StandardCharsets.UTF_8));
            return this;
        }

        Fixture footer(String footerRelationshipsXml, List<String> pictureIds) {
            footerRelationships = footerRelationshipsXml;
            footerPictureIds = pictureIds;
            relationships.put("rIdFooter1", "<Relationship Id=\"rIdFooter1\" Type=\"" + REL + "/footer\" Target=\"footer1.xml\"/>");
            return this;
        }

        /** Spells the target of a body relationship differently; the part keeps its name. */
        Fixture retarget(String id, String target) {
            relationships.computeIfPresent(id, (key, xml) -> xml.replaceFirst("Target=\"[^\"]*\"", "Target=\"" + target + "\""));
            return this;
        }

        /** One more manifest line, for a part the document may not have. */
        Fixture sidecarLine(String partName, String relativeFile, boolean createFile) {
            extraSidecarLines.add(new String[]{partName, relativeFile, Boolean.toString(createFile)});
            return this;
        }

        private void declare(int n, boolean sidecar, String previewId, String previewTarget) {
            relationships.put("rIdOle" + n, "<Relationship Id=\"rIdOle" + n + "\" Type=\"" + REL + "/oleObject\" Target=\"embeddings/oleObject" + n + ".bin\"/>");
            relationships.put(previewId, "<Relationship Id=\"" + previewId + "\" Type=\"" + REL + "/image\" Target=\"" + previewTarget + "\"/>");
            parts.put("word/embeddings/oleObject" + n + ".bin", "same payload bytes".getBytes(StandardCharsets.UTF_8));
            parts.put("word/" + previewTarget, ("preview " + previewTarget).getBytes(StandardCharsets.UTF_8));
            if (sidecar) {
                withSidecar.add(n);
            }
        }

        private static String objectRun(int n, String previewId) {
            return "<w:r><w:object><v:shape id=\"_x0000_i10" + n + "\" type=\"#_x0000_t75\" o:ole=\"\"><v:imagedata r:id=\"" + previewId
                    + "\" o:title=\"\"/></v:shape><o:OLEObject Type=\"Embed\" ProgID=\"Equation.DSMT4\" ShapeID=\"_x0000_i10" + n
                    + "\" DrawAspect=\"Content\" ObjectID=\"_" + n + "\" r:id=\"rIdOle" + n + "\"/></w:object></w:r>";
        }

        DocxMathPatchMain patcher() throws IOException {
            return new DocxMathPatchMain(ManifestMathSidecarRepository.load(manifest()), DocxMathPatchMain.LogLevel.SUMMARY);
        }

        Path manifest() throws IOException {
            Path sidecars = dir.resolve("sidecars");
            Files.createDirectories(sidecars.resolve("mathml"));
            StringBuilder lines = new StringBuilder();
            for (int n : withSidecar) {
                lines.append("/word/embeddings/oleObject").append(n).append(".bin\tmathml/eq").append(n).append(".mathml\n");
                Files.writeString(sidecars.resolve("mathml/eq" + n + ".mathml"), MATHML);
            }
            for (String[] line : extraSidecarLines) {
                lines.append(line[0]).append('\t').append(line[1]).append('\n');
                if (Boolean.parseBoolean(line[2])) {
                    Files.writeString(sidecars.resolve(line[1]), MATHML);
                }
            }
            Path manifest = sidecars.resolve("manifest.tsv");
            Files.writeString(manifest, lines.toString());
            return manifest;
        }

        Path write() throws IOException {
            String namespaces = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" xmlns:r=\"" + REL
                    + "\" xmlns:o=\"urn:schemas-microsoft-com:office:office\" xmlns:v=\"urn:schemas-microsoft-com:vml\""
                    + " xmlns:m=\"http://schemas.openxmlformats.org/officeDocument/2006/math\"";
            String section = "<w:sectPr>" + (headerRelationships == null ? "" : "<w:headerReference w:type=\"default\" r:id=\"rIdHeader1\"/>")
                    + (footerRelationships == null ? "" : "<w:footerReference w:type=\"default\" r:id=\"rIdFooter1\"/>")
                    + "<w:pgSz w:w=\"11906\" w:h=\"16838\"/></w:sectPr>";
            Path input = dir.resolve("input.docx");
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(input))) {
                put(zip, "[Content_Types].xml", ("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                        + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                        + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                        + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
                        + "<Default Extension=\"bin\" ContentType=\"application/vnd.openxmlformats-officedocument.oleObject\"/>"
                        + "<Default Extension=\"wmf\" ContentType=\"image/x-wmf\"/><Default Extension=\"png\" ContentType=\"image/png\"/>"
                        + "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>"
                        + (headerRelationships == null ? "" : "<Override PartName=\"/word/header1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.header+xml\"/>")
                        + (footerRelationships == null ? "" : "<Override PartName=\"/word/footer1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.footer+xml\"/>")
                        + "</Types>").getBytes(StandardCharsets.UTF_8));
                put(zip, "_rels/.rels", ("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                        + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                        + "<Relationship Id=\"rId1\" Type=\"" + REL + "/officeDocument\" Target=\"word/document.xml\"/></Relationships>").getBytes(StandardCharsets.UTF_8));
                put(zip, "word/document.xml", ("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><w:document " + namespaces + "><w:body>"
                        + String.join("", paragraphs) + section + "</w:body></w:document>").getBytes(StandardCharsets.UTF_8));
                put(zip, "word/_rels/document.xml.rels", ("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                        + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                        + String.join("", relationships.values()) + "</Relationships>").getBytes(StandardCharsets.UTF_8));
                if (headerRelationships != null) {
                    StringBuilder pictures = new StringBuilder();
                    for (String id : headerPictureIds) {
                        pictures.append("<w:r><w:pict><v:shape id=\"h").append(id).append("\" style=\"width:10pt;height:10pt\"><v:imagedata r:id=\"")
                                .append(id).append("\"/></v:shape></w:pict></w:r>");
                    }
                    put(zip, "word/header1.xml", ("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><w:hdr " + namespaces + "><w:p>"
                            + pictures + "</w:p></w:hdr>").getBytes(StandardCharsets.UTF_8));
                    put(zip, "word/_rels/header1.xml.rels", ("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                            + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                            + headerRelationships + "</Relationships>").getBytes(StandardCharsets.UTF_8));
                }
                if (footerRelationships != null) {
                    StringBuilder pictures = new StringBuilder();
                    for (String id : footerPictureIds) {
                        pictures.append("<w:r><w:pict><v:shape id=\"f").append(id).append("\" style=\"width:10pt;height:10pt\"><v:imagedata r:id=\"")
                                .append(id).append("\"/></v:shape></w:pict></w:r>");
                    }
                    put(zip, "word/footer1.xml", ("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><w:ftr " + namespaces + "><w:p>"
                            + pictures + "</w:p></w:ftr>").getBytes(StandardCharsets.UTF_8));
                    put(zip, "word/_rels/footer1.xml.rels", ("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                            + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                            + footerRelationships + "</Relationships>").getBytes(StandardCharsets.UTF_8));
                }
                for (Map.Entry<String, byte[]> part : parts.entrySet()) {
                    put(zip, part.getKey(), part.getValue());
                }
            }
            return input;
        }

        private static void put(ZipOutputStream zip, String name, byte[] data) throws IOException {
            zip.putNextEntry(new ZipEntry(name));
            zip.write(data);
            zip.closeEntry();
        }
    }
}
