package com.example.docxmath;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.docxmath.word.ConvertedOleAssetPruner;
import com.example.docxmath.word.DocxMathPatchMain;
import com.example.docxmath.word.ManifestMathSidecarRepository;
import com.example.docxmath.word.PatchSkipReason;
import org.apache.poi.openxml4j.util.ZipSecureFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemLoopException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.Normalizer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class DocxToHtmlCli {
    private static final ObjectMapper JSON = new ObjectMapper();

    private DocxToHtmlCli() {
    }

    public static void main(String[] args) throws Exception {
        configureZipSafetyLimitsForLargeDocx();

        if (args.length > 0 && "review-server".equals(args[0])) {
            ReviewServerCli.run(sliceArgs(args, 1));
            return;
        }
        if (args.length > 0 && "--patch-docx".equals(args[0])) {
            runPatchDocx(sliceArgs(args, 1));
            return;
        }

        if (args.length < 2) {
            usageAndExit(1);
        }

        Path input = Path.of(args[0]).toAbsolutePath().normalize();
        Path output = Path.of(args[1]).toAbsolutePath().normalize();
        boolean includeMathJax = true;
        Path mathmlManifest = null;
        Subject subject = null;
        OutputMode outputMode = OutputMode.PUBLISH;

        for (int i = 2; i < args.length; i++) {
            String arg = args[i];
            if ("--native-mathml-only".equals(arg)) {
                includeMathJax = false;
            } else if ("--mathml-manifest".equals(arg)) {
                if (i + 1 >= args.length) {
                    System.err.println("Missing value after --mathml-manifest");
                    usageAndExit(2);
                }
                mathmlManifest = Path.of(args[++i]).toAbsolutePath().normalize();
            } else if ("--subject".equals(arg)) {
                if (i + 1 >= args.length) {
                    System.err.println("Missing value after --subject");
                    usageAndExit(2);
                }
                try {
                    subject = Subject.fromCliValue(args[++i]);
                } catch (IllegalArgumentException ex) {
                    System.err.println(ex.getMessage());
                    usageAndExit(2);
                }
            } else if ("--output-mode".equals(arg)) {
                if (i + 1 >= args.length) {
                    System.err.println("Missing value after --output-mode");
                    usageAndExit(2);
                }
                try {
                    outputMode = OutputMode.fromCliValue(args[++i]);
                } catch (IllegalArgumentException ex) {
                    System.err.println(ex.getMessage());
                    usageAndExit(2);
                }
            } else {
                System.err.println("Unknown option: " + arg);
                usageAndExit(2);
            }
        }

        MathmlSidecarRegistry registry = mathmlManifest == null
                ? MathmlSidecarRegistry.empty()
                : MathmlSidecarRegistry.load(mathmlManifest);
        Subject effectiveSubject = subject == null ? SubjectDetector.detect(input) : subject;

        DocxToHtmlConverter converter = new DocxToHtmlConverter(includeMathJax, registry, effectiveSubject, outputMode);
        DocxToHtmlConverter.ConversionSummary summary = converter.convert(input, output);

        System.out.println("Input:  " + input);
        System.out.println("Output: " + output);
        System.out.println("Subject: " + effectiveSubject.cliName());
        System.out.println("Output mode: " + outputMode.cliName());
        if (mathmlManifest != null) {
            System.out.println("MathML manifest: " + mathmlManifest);
        }
        System.out.println("OMML equations converted: " + summary.ommlEquations());
        System.out.println("Transpect sidecar equations used: " + summary.sidecarMathmlEquations());
        System.out.println("DSMT4 total: " + summary.dsmt4Total());
        System.out.println("  DSMT4 sidecar resolved: " + summary.dsmt4SidecarResolved());
        System.out.println("  DSMT4 unresolved: " + summary.dsmt4Unresolved());
        System.out.println("  DSMT4 manifest missing: " + summary.dsmt4ManifestMissing());
        System.out.println("  DSMT4 manifest mismatch: " + summary.dsmt4ManifestMismatch());
        System.out.println("  DSMT4 fallback placeholders: " + summary.dsmt4FallbackPlaceholderCount());
        System.out.println("OLE fallback images used: " + summary.olePreviewImages());
        System.out.println("  OLE equation previews: " + summary.oleEquationPreviews());
        System.out.println("  OLE diagram/chemical previews: " + summary.oleDiagramPreviews());
        System.out.println("  OLE generic previews: " + summary.oleIllustrationPreviews());
        System.out.println("EMF/WMF previews encountered: " + summary.emfWmfPreviewImages());
        System.out.println("Unresolved Visio previews: " + summary.unresolvedVisioPreviews());
        System.out.println("Text normalizations applied: " + summary.normalizedTextFixes());
        System.out.println("Chemistry inline fixes applied: " + summary.chemistryInlineFixes());
        System.out.println("Chemistry arrow/symbol fixes applied: " + summary.chemistryArrowSymbolFixes());
        System.out.println("Chemistry unit fixes applied: " + summary.chemistryUnitFixes());
        System.out.println("Physics unit fixes applied: " + summary.physicsUnitFixes());
        System.out.println("Physics text fixes applied: " + summary.physicsTextFixes());
        System.out.println("Mixed math/text cleanup fixes applied: " + summary.mixedMathTextCleanupFixes());
        System.out.println("Math glyph/text fixes applied: " + summary.mathGlyphCleanupFixes());
        System.out.println("Empty paragraphs removed: " + summary.emptyParagraphRemovedCount());
        System.out.println("Table-adjacent empty paragraph cleanups: " + summary.tableAdjacentEmptyParagraphCleanupCount());
        System.out.println("Table-cell empty paragraphs removed: " + summary.tableCellEmptyParagraphRemovedCount());
        System.out.println("Math-block flow cleanups: " + summary.mathBlockFlowCleanupCount());
        System.out.println("Suppressed blank standalone images: " + summary.suppressedBlankStandaloneImageCount());
        System.out.println("Suppressed nonessential standalone context images: " + summary.suppressedNonessentialStandaloneImageCount());
        System.out.println("Restored context images kept: " + summary.restoredContextImageCount());
        System.out.println("EMF/WMF previews rasterized to PNG: " + summary.rasterizedMetafilePreviews());
        System.out.println("EMF/WMF raster-cache hits: " + summary.rasterizedMetafileCacheHits());
        System.out.println("Unsupported OLE placeholders: " + summary.olePlaceholders());
        long converterTotalMillis = summary.docxLoadMillis()
                + summary.bodyRenderMillis()
                + summary.essayPolicyMillis()
                + summary.htmlBuildMillis()
                + summary.publishSanitizeMillis()
                + summary.htmlWriteMillis();
        System.out.println("Conversion timings (ms):");
        System.out.println("  DOCX load: " + summary.docxLoadMillis());
        System.out.println("  Body render: " + summary.bodyRenderMillis());
        System.out.println("  OMML handling: " + summary.ommlHandlingMillis());
        System.out.println("  MathType sidecar handling: " + summary.mathTypeHandlingMillis());
        System.out.println("  Image/diagram rendering: " + summary.imageRenderingMillis());
        System.out.println("  HTML cleanup: " + summary.htmlCleanupMillis());
        System.out.println("  Essay figure policy: " + summary.essayPolicyMillis());
        System.out.println("  HTML build: " + summary.htmlBuildMillis());
        System.out.println("  Publish sanitize: " + summary.publishSanitizeMillis());
        System.out.println("  HTML write: " + summary.htmlWriteMillis());
        System.out.println("  Converter total: " + converterTotalMillis);
    }

    private static void usageAndExit(int code) {
        System.err.println(
                "Usage: java -jar docx-html-math.jar <input.docx> <output.html> "
                        + "[--native-mathml-only] [--mathml-manifest manifest.tsv] "
                        + "[--subject generic|physics|chemistry|math|biology|english|literature] "
                        + "[--output-mode internal|publish]\n"
                        + "   or: java -jar docx-html-math.jar --patch-docx <input.docx> <output.docx> "
                        + "[--mathml-manifest manifest.tsv] [--patch-log-level summary|warnings] "
                        + "[--patch-summary-jsonl summary.jsonl] [--patch-summary-jsonl-stdout] "
                        + "[--prune-converted-ole-assets]\n"
                        + "       --prune-converted-ole-assets (off by default) also removes, from a NEW output file, the OLE\n"
                        + "       payload and preview image of each body object converted to OMML in this run, when nothing\n"
                        + "       else in the package uses them; retained objects, shared images and all other parts stay.\n"
                        + "   or: java -jar docx-html-math.jar review-server --review-root <dir> "
                        + "[or --root <dir>] "
                        + "[--host 127.0.0.1] [--port 8080]"
        );
        System.exit(code);
    }

    private static String[] sliceArgs(String[] args, int fromIndex) {
        if (fromIndex >= args.length) {
            return new String[0];
        }
        String[] sliced = new String[args.length - fromIndex];
        System.arraycopy(args, fromIndex, sliced, 0, sliced.length);
        return sliced;
    }

    private static void configureZipSafetyLimitsForLargeDocx() {
        String configured = System.getProperty("docxmath.poi.maxFileCount", "").trim();
        long limit = 200_000L;
        if (!configured.isEmpty()) {
            try {
                limit = Long.parseLong(configured);
            } catch (NumberFormatException ignored) {
                // keep default if custom value is invalid
            }
        }
        ZipSecureFile.setMaxFileCount(limit);
    }

    private static void runPatchDocx(String[] args) throws Exception {
        if (args.length < 2) {
            usageAndExit(1);
        }
        Path input = Path.of(args[0]).toAbsolutePath().normalize();
        Path output = Path.of(args[1]).toAbsolutePath().normalize();
        Path mathmlManifest = null;
        Path patchSummaryJsonl = null;
        boolean patchSummaryJsonlStdout = false;
        boolean pruneConvertedOleAssets = false;
        DocxMathPatchMain.LogLevel patchLogLevel = DocxMathPatchMain.LogLevel.WARNINGS;

        for (int i = 2; i < args.length; i++) {
            String arg = args[i];
            if ("--mathml-manifest".equals(arg)) {
                if (i + 1 >= args.length) {
                    System.err.println("Missing value after --mathml-manifest");
                    usageAndExit(2);
                }
                mathmlManifest = Path.of(args[++i]).toAbsolutePath().normalize();
            } else if ("--patch-log-level".equals(arg)) {
                if (i + 1 >= args.length) {
                    System.err.println("Missing value after --patch-log-level");
                    usageAndExit(2);
                }
                String value = args[++i].trim().toLowerCase();
                if ("summary".equals(value)) {
                    patchLogLevel = DocxMathPatchMain.LogLevel.SUMMARY;
                } else if ("warnings".equals(value)) {
                    patchLogLevel = DocxMathPatchMain.LogLevel.WARNINGS;
                } else {
                    System.err.println("Unsupported value for --patch-log-level: " + value);
                    usageAndExit(2);
                }
            } else if ("--patch-summary-jsonl".equals(arg)) {
                if (i + 1 >= args.length) {
                    System.err.println("Missing value after --patch-summary-jsonl");
                    usageAndExit(2);
                }
                patchSummaryJsonl = Path.of(args[++i]).toAbsolutePath().normalize();
            } else if ("--patch-summary-jsonl-stdout".equals(arg)) {
                patchSummaryJsonlStdout = true;
            } else if ("--prune-converted-ole-assets".equals(arg)) {
                pruneConvertedOleAssets = true;
            } else {
                System.err.println("Unknown option for --patch-docx: " + arg);
                usageAndExit(2);
            }
        }
        if ((patchSummaryJsonl != null || patchSummaryJsonlStdout)
                && patchLogLevel != DocxMathPatchMain.LogLevel.SUMMARY) {
            patchLogLevel = DocxMathPatchMain.LogLevel.SUMMARY;
        }

        ManifestMathSidecarRepository repository = mathmlManifest == null
                ? ManifestMathSidecarRepository.empty()
                : ManifestMathSidecarRepository.load(mathmlManifest);
        // The summary record is appended after the output has been written, so the summary path must not be
        // one of the files of the run: the input, the output, the manifest, or a sidecar the manifest names
        // (read or not in this run). Checked before anything is patched, created or opened for writing.
        Collection<Path> sidecarFiles = repository.sidecarFiles();
        refuseSummaryJsonlOnAFileOfTheRun(patchSummaryJsonl, input, output, mathmlManifest, sidecarFiles,
                "no file was written");
        if (!pruneConvertedOleAssets) {
            Path outputParent = output.getParent();
            if (outputParent != null) {
                Files.createDirectories(outputParent);
            }
            DocxMathPatchMain.PatchSummary summary = new DocxMathPatchMain(repository, patchLogLevel).patch(input, output);
            if (patchSummaryJsonl != null) {
                // Again by file identity now that the output exists, in case the paths changed during the run.
                refuseSummaryJsonlOnAFileOfTheRun(patchSummaryJsonl, input, output, mathmlManifest, sidecarFiles,
                        "the output was written, the summary record was not");
                appendPatchSummaryJsonlRecord(patchSummaryJsonl, input, output, mathmlManifest, summary);
            }
            System.out.print(renderPatchSummaryOutput(input, output, mathmlManifest, summary, patchSummaryJsonlStdout));
            return;
        }

        // Opt-in: the default path above is not touched by this branch.
        DocxMathPatchMain patcher = new DocxMathPatchMain(repository, patchLogLevel);
        DocxMathPatchMain.PatchSummary summary;
        try {
            summary = patcher.patch(input, output, true);
        } catch (ConvertedOleAssetPruner.PruneRefusedException refused) {
            System.err.println("--prune-converted-ole-assets: " + refused.getMessage());
            System.exit(2);
            return;
        }
        ConvertedOleAssetPruner.Report pruning = patcher.lastPruneReport();
        String record = withPruning(buildPatchSummaryJsonRecord(input, output, mathmlManifest, summary), pruning);
        if (patchSummaryJsonl != null) {
            // Again by file identity now that the output exists, in case the paths changed during the run.
            refuseSummaryJsonlOnAFileOfTheRun(patchSummaryJsonl, input, output, mathmlManifest, sidecarFiles,
                    "the output was written, the summary record was not");
            Files.createDirectories(patchSummaryJsonl.getParent());
            Files.writeString(patchSummaryJsonl, record + System.lineSeparator(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }
        if (patchSummaryJsonlStdout) {
            System.out.print(record + System.lineSeparator());
        } else {
            System.out.print(renderPatchSummaryOutput(input, output, mathmlManifest, summary, false));
            System.out.print(renderPruningOutput(pruning));
        }
    }

    /**
     * Exits with status 2 when appending to {@code summary} would write into the input, the output, the manifest
     * or one of its sidecar files.
     */
    private static void refuseSummaryJsonlOnAFileOfTheRun(
            Path summary, Path input, Path output, Path mathmlManifest, Collection<Path> sidecarFiles,
            String whatHappened) {
        if (summary == null) {
            return;
        }
        String conflict;
        try {
            conflict = summaryJsonlConflict(summary, input, output, mathmlManifest, sidecarFiles);
        } catch (IOException ex) {
            // Not knowing is not a reason to go on.
            conflict = summary + " cannot be told apart from the files of this run (" + ex + ")";
        }
        if (conflict != null) {
            System.err.println("--patch-summary-jsonl: " + conflict + "; the summary needs a file of its own; "
                    + whatHappened);
            System.exit(2);
        }
    }

    /**
     * How an append to {@code summary} would land on the input DOCX, the output DOCX, the MathML manifest or a
     * sidecar file the manifest names, or null when it lands on none of them. {@code summary} is the exact path
     * that is appended to; {@code sidecarFiles} are the paths the manifest loader resolved.
     */
    private static String summaryJsonlConflict(
            Path summary, Path input, Path output, Path mathmlManifest, Collection<Path> sidecarFiles)
            throws IOException {
        SummaryPath summaryPath = new SummaryPath(summary);
        String conflict = summaryPath.conflictWith("input DOCX", input);
        if (conflict == null) {
            conflict = summaryPath.conflictWith("output DOCX", output);
        }
        if (conflict == null && mathmlManifest != null) {
            conflict = summaryPath.conflictWith("MathML manifest", mathmlManifest);
        }
        for (Path sidecar : sidecarFiles) {
            if (conflict != null) {
                break;
            }
            conflict = summaryPath.conflictWith("MathML sidecar", sidecar);
        }
        return conflict;
    }

    /** The summary path of one check; where a write to it lands is resolved once and reused for every file. */
    private static final class SummaryPath {
        private final Path path;
        private WriteTarget target;

        SummaryPath(Path path) {
            this.path = path;
        }

        /** Null when writing to the summary and to {@code file} reaches different files; otherwise the diagnostic. */
        String conflictWith(String role, Path file) throws IOException {
            String how = sameWriteTargetAs(file);
            return how == null ? null : path + " " + how + " the " + role + " " + file;
        }

        private String sameWriteTargetAs(Path other) throws IOException {
            if (path.equals(other)) {
                return "is";
            }
            if (target == null) {
                target = WriteTarget.of(path);
            }
            WriteTarget a = target;
            WriteTarget b = WriteTarget.of(other);
            if (a.missing().size() != b.missing().size() || !Files.isSameFile(a.existing(), b.existing())) {
                return null;
            }
            for (int i = 0; i < a.missing().size(); i++) {
                if (!sameNameOnSomeFileSystem(a.missing().get(i), b.missing().get(i))) {
                    return null;
                }
            }
            // Both exist: the same file under another name, through a symbolic link or as a hard link.
            return a.missing().isEmpty() ? "is the same file as" : "would be the same file as";
        }
    }

    /**
     * A name that does not exist yet has no file identity to compare. Letter case and Unicode composition are
     * taken as equal, as macOS and Windows volumes do; on a case-sensitive volume this refuses a pair of names
     * that differ only in that way, which is the safe side.
     */
    private static boolean sameNameOnSomeFileSystem(String first, String second) {
        return Normalizer.normalize(first, Normalizer.Form.NFC)
                .equalsIgnoreCase(Normalizer.normalize(second, Normalizer.Form.NFC));
    }

    /**
     * Where a write to a path lands: the deepest part of it that exists, with every symbolic link followed, and
     * the names below it that do not exist yet. A dangling link is followed to the file it would create.
     */
    private record WriteTarget(Path existing, List<String> missing) {
        private static final int MAX_LINKS = 40;

        static WriteTarget of(Path path) throws IOException {
            Path absolute = path.toAbsolutePath();
            Deque<String> pending = new ArrayDeque<>();
            absolute.forEach(name -> pending.addLast(name.toString()));
            Path current = absolute.getRoot();
            List<String> missing = new ArrayList<>();
            int links = 0;
            while (!pending.isEmpty()) {
                String name = pending.removeFirst();
                if (name.isEmpty() || ".".equals(name)) {
                    continue;
                }
                if ("..".equals(name)) {
                    if (!missing.isEmpty()) {
                        missing.remove(missing.size() - 1);
                    } else if (current.getParent() != null) {
                        current = current.getParent();
                    }
                    continue;
                }
                if (!missing.isEmpty()) {
                    missing.add(name);
                    continue;
                }
                Path next = current.resolve(name);
                BasicFileAttributes attributes;
                try {
                    attributes = Files.readAttributes(next, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                } catch (NoSuchFileException absent) {
                    missing.add(name);
                    continue;
                }
                if (!attributes.isSymbolicLink()) {
                    current = next;
                    continue;
                }
                if (++links > MAX_LINKS) {
                    throw new FileSystemLoopException(path.toString());
                }
                Path target = Files.readSymbolicLink(next);
                if (target.isAbsolute()) {
                    current = target.getRoot();
                }
                List<String> targetNames = new ArrayList<>();
                target.forEach(targetName -> targetNames.add(targetName.toString()));
                for (int i = targetNames.size() - 1; i >= 0; i--) {
                    pending.addFirst(targetNames.get(i));
                }
            }
            return new WriteTarget(current.toRealPath(), List.copyOf(missing));
        }
    }

    /** Adds the pruning result to a summary record; only used when pruning was requested. */
    static String withPruning(String summaryJsonRecord, ConvertedOleAssetPruner.Report pruning) throws Exception {
        Map<String, Object> payload = JSON.readValue(summaryJsonRecord, LinkedHashMap.class);
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("converted_objects", pruning.convertedObjects());
        block.put("relationships_removed", pruning.removedRelationships().size());
        block.put("parts_removed", pruning.removedParts().size());
        block.put("relationships_kept_in_use", pruning.relationshipsKept("in use"));
        block.put("relationships_kept_undetermined", pruning.relationshipsKept("undetermined"));
        block.put("parts_kept_shared", pruning.keptParts().size());
        payload.put("ole_asset_pruning", block);
        return JSON.writeValueAsString(payload);
    }

    static String renderPruningOutput(ConvertedOleAssetPruner.Report pruning) {
        StringBuilder rendered = new StringBuilder();
        rendered.append(pruning.summaryLine()).append(System.lineSeparator());
        pruning.keptRelationships().forEach((edge, reason) ->
                rendered.append("- kept relationship ").append(edge).append(": ").append(reason).append(System.lineSeparator()));
        pruning.keptParts().forEach((part, reason) ->
                rendered.append("- kept part ").append(part).append(": ").append(reason).append(System.lineSeparator()));
        return rendered.toString();
    }

    static String buildPatchSummaryJsonRecord(
            Path input,
            Path output,
            Path mathmlManifest,
            DocxMathPatchMain.PatchSummary summary
    ) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("patch_mode", "docx_to_docx_native_omml");
        payload.put("input", input == null ? "" : input.toString());
        payload.put("output", output == null ? "" : output.toString());
        if (mathmlManifest != null) {
            payload.put("mathml_manifest", mathmlManifest.toString());
        }
        payload.put("scanned", summary.totalOccurrences());
        payload.put("block", summary.patchedBlocks());
        payload.put("inline", summary.patchedInline());
        payload.put("native", summary.nativeOmmlUntouched());
        payload.put("unresolved", summary.unresolved());
        payload.put("conversion_diagnostics", summary.conversionDiagnostics());
        payload.put("skipped_unsafe_inline", summary.skippedUnsafeInlineObjects());
        payload.put("skipped_multi", summary.skippedMultiObjectParagraphs());
        payload.put("skipped_unknown", summary.skippedUnknownOrAmbiguous());
        payload.put("multi_patched", summary.multiObjectPatchedParagraphs());
        payload.put("multi_skipped_unsafe", summary.multiObjectSkippedUnsafeParagraphs());
        payload.put("multi_skipped_ambiguous", summary.multiObjectSkippedAmbiguousParagraphs());
        // Additive: "scanned" above stays the walker's occurrence count (native OMML included).
        if (summary.objectInventory() != null) {
            payload.put("discovered_objects", summary.objectInventory().discovered());
            payload.put("scanned_objects", summary.objectInventory().scanned());
            payload.put("unscanned_objects", summary.objectInventory().unscanned());
            payload.put("unscanned_containers", summary.objectInventory().unscannedByContainer());
        }
        if (!summary.ommlPreservationToken().isEmpty()) {
            payload.put("omml_preservation", summary.ommlPreservationToken());
        }
        payload.put("omml_before", formatOmmlSnapshot(summary.structureBeforePatch()));
        payload.put("omml_after", formatOmmlSnapshot(summary.structureAfterPatch()));
        if (!summary.ommlDriftWarningToken().isEmpty()) {
            payload.put("omml_drift_warning", summary.ommlDriftWarningToken());
        }
        if (!summary.ommlDriftClass().isEmpty()) {
            payload.put("omml_drift_class", summary.ommlDriftClass());
        }
        if (!summary.ommlDriftPair().isEmpty()) {
            payload.put("omml_drift_pair", summary.ommlDriftPair());
        }
        if (!summary.ommlDriftBundle().isEmpty()) {
            payload.put("omml_drift_bundle", summary.ommlDriftBundle());
        }
        return JSON.writeValueAsString(payload);
    }

    private static String formatOmmlSnapshot(DocxMathPatchMain.OmmlStructureSnapshot snapshot) {
        if (snapshot == null) {
            return "";
        }
        return "eq:" + snapshot.equationCount()
                + ",inline:" + snapshot.inlineEquationCount()
                + ",block:" + snapshot.blockEquationCount()
                + ",shape:" + snapshot.shapeSummary();
    }

    private static void appendPatchSummaryJsonlRecord(
            Path summaryPath,
            Path input,
            Path output,
            Path mathmlManifest,
            DocxMathPatchMain.PatchSummary summary
    ) throws Exception {
        Files.createDirectories(summaryPath.toAbsolutePath().normalize().getParent());
        String record = buildPatchSummaryJsonRecord(input, output, mathmlManifest, summary) + System.lineSeparator();
        Files.writeString(
                summaryPath,
                record,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND
        );
    }

    static String renderPatchSummaryOutput(
            Path input,
            Path output,
            Path mathmlManifest,
            DocxMathPatchMain.PatchSummary summary,
            boolean patchSummaryJsonlStdout
    ) throws Exception {
        if (patchSummaryJsonlStdout) {
            return buildPatchSummaryJsonRecord(input, output, mathmlManifest, summary) + System.lineSeparator();
        }

        String ommlDriftWarning = summary.ommlDriftWarningToken();
        String ommlDriftClass = summary.ommlDriftClass();
        String ommlDriftPair = summary.ommlDriftPair();
        String ommlDriftBundle = summary.ommlDriftBundle();
        StringBuilder rendered = new StringBuilder();
        rendered.append("Input:  ").append(input).append(System.lineSeparator());
        rendered.append("Output: ").append(output).append(System.lineSeparator());
        if (mathmlManifest != null) {
            rendered.append("MathML manifest: ").append(mathmlManifest).append(System.lineSeparator());
        }
        rendered.append("Patch mode: DOCX -> DOCX (native OMML)").append(System.lineSeparator());
        rendered.append("Patch summary: ")
                .append("scanned=").append(summary.totalOccurrences())
                .append(" block=").append(summary.patchedBlocks())
                .append(" inline=").append(summary.patchedInline())
                .append(" native=").append(summary.nativeOmmlUntouched())
                .append(" unresolved=").append(summary.unresolved())
                .append(" skipped_unsafe_inline=").append(summary.skippedUnsafeInlineObjects())
                .append(" skipped_multi=").append(summary.skippedMultiObjectParagraphs())
                .append(" skipped_unknown=").append(summary.skippedUnknownOrAmbiguous())
                .append(" multi_patched=").append(summary.multiObjectPatchedParagraphs())
                .append(" multi_skipped_unsafe=").append(summary.multiObjectSkippedUnsafeParagraphs())
                .append(" multi_skipped_ambiguous=").append(summary.multiObjectSkippedAmbiguousParagraphs())
                .append(" omml_preservation=").append(summary.ommlPreservationToken())
                .append(" omml_before=").append(formatOmmlSnapshot(summary.structureBeforePatch()))
                .append(" omml_after=").append(formatOmmlSnapshot(summary.structureAfterPatch()));
        if (!ommlDriftWarning.isEmpty()) {
            rendered.append(" omml_drift_warning=").append(ommlDriftWarning);
        }
        if (!ommlDriftClass.isEmpty()) {
            rendered.append(" omml_drift_class=").append(ommlDriftClass);
        }
        if (!ommlDriftPair.isEmpty()) {
            rendered.append(" omml_drift_pair=").append(ommlDriftPair);
        }
        if (!ommlDriftBundle.isEmpty()) {
            rendered.append(" omml_drift_bundle=").append(ommlDriftBundle);
        }
        rendered.append(System.lineSeparator());
        if (summary.objectInventory() != null) {
            // Own line: parsers read the "Patch summary:" line, which keeps its keys.
            rendered.append("Object inventory: discovered=").append(summary.objectInventory().discovered())
                    .append(" scanned_objects=").append(summary.objectInventory().scanned())
                    .append(" unscanned=").append(summary.objectInventory().unscanned())
                    .append(" unscanned_containers=").append(summary.objectInventory().unscannedContainersToken())
                    .append(System.lineSeparator());
        }
        rendered.append("Skip breakdown:").append(System.lineSeparator());
        for (PatchSkipReason reason : PatchSkipReason.values()) {
            rendered.append("- ").append(reason.name()).append("=").append(summary.skipBreakdownCount(reason))
                    .append(System.lineSeparator());
        }
        return rendered.toString();
    }
}
