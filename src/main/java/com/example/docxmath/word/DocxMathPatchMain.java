package com.example.docxmath.word;

import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

public final class DocxMathPatchMain {
    private static final String OMML_NS = "http://schemas.openxmlformats.org/officeDocument/2006/math";

    public enum LogLevel {
        SUMMARY,
        WARNINGS
    }

    private final MathSidecarRepository sidecarRepository;
    private final MathmlNormalizer mathmlNormalizer;
    private final MathmlToOmmlConverter mathmlToOmmlConverter;
    private final OmmlInjector ommlInjector;
    private final DocxWalker walker;
    private final InlineSafetyEvaluator inlineSafetyEvaluator;
    private final MultiObjectSafetyEvaluator multiObjectSafetyEvaluator;
    private final LogLevel logLevel;
    private final Map<String, Integer> conversionDiagnostics = new java.util.LinkedHashMap<>();
    // Objects replaced by OMML in the last patch(...) call; only read by the opt-in pruning pass.
    private final List<ConvertedOleAssetPruner.ConvertedObject> convertedObjects = new ArrayList<>();
    private ConvertedOleAssetPruner.Report lastPruneReport;

    public DocxMathPatchMain(MathSidecarRepository sidecarRepository) {
        this(sidecarRepository, LogLevel.WARNINGS);
    }

    public DocxMathPatchMain(MathSidecarRepository sidecarRepository, LogLevel logLevel) {
        this(
                sidecarRepository,
                new BasicMathmlNormalizer(),
                new XsltMathmlToOmmlConverter(),
                new XmlBeansOmmlInjector(),
                new DocxWalker(new PoiMathSourceDetector()),
                new InlineSafetyEvaluator(),
                new MultiObjectSafetyEvaluator(),
                logLevel
        );
    }

    DocxMathPatchMain(
            MathSidecarRepository sidecarRepository,
            MathmlNormalizer mathmlNormalizer,
            MathmlToOmmlConverter mathmlToOmmlConverter,
            OmmlInjector ommlInjector,
            DocxWalker walker,
            InlineSafetyEvaluator inlineSafetyEvaluator,
            MultiObjectSafetyEvaluator multiObjectSafetyEvaluator,
            LogLevel logLevel
    ) {
        this.sidecarRepository = sidecarRepository;
        this.mathmlNormalizer = mathmlNormalizer;
        this.mathmlToOmmlConverter = mathmlToOmmlConverter;
        this.ommlInjector = ommlInjector;
        this.walker = walker;
        this.inlineSafetyEvaluator = inlineSafetyEvaluator;
        this.multiObjectSafetyEvaluator = multiObjectSafetyEvaluator;
        this.logLevel = logLevel == null ? LogLevel.WARNINGS : logLevel;
    }

    public PatchSummary patch(Path inputDocx, Path outputDocx) throws IOException {
        Files.createDirectories(outputDocx.toAbsolutePath().normalize().getParent());
        try (InputStream in = Files.newInputStream(inputDocx);
             XWPFDocument document = new XWPFDocument(in)) {
            PatchSummary summary = patch(document);
            if (summary.patchedBlocks() == 0 && summary.patchedInline() == 0) {
                Files.copy(inputDocx, outputDocx, StandardCopyOption.REPLACE_EXISTING);
                return summary;
            }
            try (OutputStream out = Files.newOutputStream(outputDocx)) {
                document.write(out);
            }
            return summary;
        }
    }

    /**
     * Same as {@link #patch(Path, Path)} unless {@code pruneConvertedOleAssets} is set. With it, the OLE payloads
     * and preview images of the objects converted in this run are removed from the output package when nothing
     * else uses them. The output must be a new file: it is written beside the target, verified and then moved
     * into place, so a failure leaves no output behind.
     */
    public PatchSummary patch(Path inputDocx, Path outputDocx, boolean pruneConvertedOleAssets) throws IOException {
        lastPruneReport = null;
        if (!pruneConvertedOleAssets) {
            return patch(inputDocx, outputDocx);
        }
        Path input = inputDocx.toAbsolutePath().normalize();
        Path output = outputDocx.toAbsolutePath().normalize();
        if (Files.exists(output)) {
            throw new ConvertedOleAssetPruner.PruneRefusedException(Files.isSameFile(input, output)
                    ? "pruning needs an output file different from the input: " + output
                    : "pruning does not overwrite an existing output: " + output);
        }
        Files.createDirectories(output.getParent());
        Path patched = Files.createTempFile(output.getParent(), output.getFileName() + ".patched-", ".tmp");
        Path pruned = patched.resolveSibling(patched.getFileName() + ".pruned");
        try {
            PatchSummary summary;
            try (InputStream in = Files.newInputStream(input);
                 XWPFDocument document = new XWPFDocument(in)) {
                summary = patch(document);
                if (summary.patchedBlocks() == 0 && summary.patchedInline() == 0) {
                    // Nothing was converted, so there is nothing to prune: same result as the default path.
                    Files.copy(input, output);
                    lastPruneReport = ConvertedOleAssetPruner.Report.nothingConverted();
                    return summary;
                }
                try (OutputStream out = Files.newOutputStream(patched)) {
                    document.write(out);
                }
            }
            lastPruneReport = ConvertedOleAssetPruner.prune(patched, pruned, List.copyOf(convertedObjects));
            Files.move(pruned, output);
            return summary;
        } finally {
            Files.deleteIfExists(patched);
            Files.deleteIfExists(pruned);
        }
    }

    /** Report of the pruning pass of the last {@link #patch(Path, Path, boolean)} call, or null when not requested. */
    public ConvertedOleAssetPruner.Report lastPruneReport() {
        return lastPruneReport;
    }

    private void recordConverted(MathOccurrence occurrence) {
        convertedObjects.add(new ConvertedOleAssetPruner.ConvertedObject(
                occurrence.document().getPackagePart().getPartName().getName(),
                occurrence.oleRelationshipId(),
                occurrence.previewRelationshipId()));
    }

    PatchSummary patch(XWPFDocument document) throws IOException {
        conversionDiagnostics.clear();
        convertedObjects.clear();
        int totalOccurrences = 0;
        int nativeOmmlUntouched = 0;
        int patchedBlocks = 0;
        int patchedInline = 0;
        int unresolved = 0;
        int skippedUnsafeInlineObjects = 0;
        int skippedMultiObjectParagraphs = 0;
        int multiObjectPatchedParagraphs = 0;
        int multiObjectSkippedUnsafeParagraphs = 0;
        int multiObjectSkippedAmbiguousParagraphs = 0;
        int skippedUnknownOrAmbiguous = 0;
        EnumMap<PatchSkipReason, Integer> skipBreakdown = zeroedSkipBreakdown();
        OmmlStructureSnapshot structureBeforePatch = inspectOmmlStructure(document);

        List<MathOccurrence> occurrences = walker.collect(document);
        totalOccurrences = occurrences.size();
        // Taken before patching, while every collected object is still in the tree.
        ObjectInventory objectInventory = ObjectInventory.of(document, occurrences);
        if (objectInventory.unscanned() > 0 || !objectInventory.unscannedByContainer().isEmpty()) {
            warn("unsupported: " + objectInventory.unscanned() + " embedded object(s) outside the walked paragraphs ("
                    + objectInventory.unscannedContainersToken() + "); not scanned, original retained");
        }
        for (ParagraphBatch paragraphBatch : groupByParagraph(occurrences)) {
            List<MathOccurrence> paragraphOccurrences = paragraphBatch.occurrences();
            for (MathOccurrence occurrence : paragraphOccurrences) {
                if (occurrence.sourceType() == MathOccurrence.SourceType.NATIVE_OMML) {
                    nativeOmmlUntouched++;
                }
            }

            List<MathOccurrence> objectOccurrences = paragraphOccurrences.stream()
                    .filter(occurrence -> occurrence.sourceType() != MathOccurrence.SourceType.NATIVE_OMML)
                    .toList();
            if (objectOccurrences.isEmpty()) {
                continue;
            }

            if (objectOccurrences.size() > 1) {
                MultiParagraphOutcome outcome = patchMultiObjectParagraph(objectOccurrences);
                patchedInline += outcome.patchedInlineObjects();
                unresolved += outcome.unresolvedOccurrences();
                if (outcome.skippedParagraph()) {
                    skippedMultiObjectParagraphs++;
                    incrementSkipBreakdown(skipBreakdown, outcome.classification());
                    if (outcome.skipReason() != null) {
                        if (outcome.skipReason().category() == MultiObjectPatchPlan.SkipCategory.UNSAFE) {
                            multiObjectSkippedUnsafeParagraphs++;
                        } else {
                            multiObjectSkippedAmbiguousParagraphs++;
                        }
                    }
                }
                if (outcome.patchedParagraph()) {
                    multiObjectPatchedParagraphs++;
                    // The whole plan was applied to the live paragraph; a rolled-back plan never gets here.
                    objectOccurrences.forEach(this::recordConverted);
                }
                continue;
            }

            SingleOccurrenceOutcome outcome = patchSingleOccurrence(objectOccurrences.get(0));
            if (outcome.patchedBlocks() + outcome.patchedInline() > 0) {
                recordConverted(objectOccurrences.get(0));
            }
            patchedBlocks += outcome.patchedBlocks();
            patchedInline += outcome.patchedInline();
            unresolved += outcome.unresolved();
            skippedUnsafeInlineObjects += outcome.skippedUnsafeInlineObjects();
            skippedUnknownOrAmbiguous += outcome.skippedUnknownOrAmbiguous();
            incrementSkipBreakdown(skipBreakdown, outcome.classification());
        }
        OmmlStructureSnapshot structureAfterPatch = inspectOmmlStructure(document);

        return new PatchSummary(
                totalOccurrences,
                patchedBlocks,
                patchedInline,
                nativeOmmlUntouched,
                unresolved,
                skippedUnsafeInlineObjects,
                skippedMultiObjectParagraphs,
                skippedUnknownOrAmbiguous,
                multiObjectPatchedParagraphs,
                multiObjectSkippedUnsafeParagraphs,
                multiObjectSkippedAmbiguousParagraphs,
                buildBreakdownEntries(skipBreakdown),
                structureBeforePatch,
                structureAfterPatch,
                objectInventory,
                conversionDiagnostics
        );
    }

    private SingleOccurrenceOutcome patchSingleOccurrence(MathOccurrence occurrence) throws IOException {
        if (occurrence.sourceType() == MathOccurrence.SourceType.UNKNOWN) {
            warn("Skipped math object: detector classified occurrence as UNKNOWN");
            return SingleOccurrenceOutcome.skippedUnknown(
                    SkipClassification.of(PatchSkipReason.UNKNOWN_SOURCE_KIND, "detector classified occurrence as UNKNOWN")
            );
        }
        if (occurrence.blockCandidate() && occurrence.paragraphHasNativeOmml()) {
            SkipClassification classification = SkipClassification.of(
                    PatchSkipReason.NATIVE_OMML_PRESENT,
                    "native OMML already present in paragraph"
            );
            warn("Skipped block math object: " + describeClassification(classification));
            return SingleOccurrenceOutcome.skippedNoPatchWork(classification);
        }

        InlinePatchPlan inlinePlan = null;
        if (!occurrence.blockCandidate()) {
            inlinePlan = inlineSafetyEvaluator.plan(occurrence);
            if (!inlinePlan.safe() && inlinePlan.skipReason() == InlinePatchPlan.SkipReason.NATIVE_OMML_PRESENT) {
                warn("Skipped inline math object: " + describeClassification(inlinePlan.classification()));
                return SingleOccurrenceOutcome.skippedUnsafeInline(inlinePlan.classification());
            }
        }

        ResolutionResult resolution = resolveOccurrence(occurrence);
        if (resolution.resolvedOccurrence() == null) {
            return SingleOccurrenceOutcome.unresolvedOutcome(resolution.classification());
        }
        ResolvedMathOccurrence resolvedOccurrence = resolution.resolvedOccurrence();

        if (occurrence.blockCandidate()) {
            if (!ommlInjector.inject(occurrence, resolvedOccurrence.ommlXml())) {
                warn("Failed to inject block OMML for " + resolvedOccurrence.resolvedPartName());
                return SingleOccurrenceOutcome.unresolvedOutcome(
                        SkipClassification.of(PatchSkipReason.XML_MUTATION_ROLLBACK, "failed to inject block OMML")
                );
            }
            return SingleOccurrenceOutcome.blockPatched();
        }

        if (inlinePlan == null) {
            inlinePlan = inlineSafetyEvaluator.plan(occurrence);
        }
        if (!inlinePlan.safe()) {
            warn("Skipped inline math object: " + describeClassification(inlinePlan.classification()));
            return switch (inlinePlan.skipReason()) {
                case NATIVE_OMML_PRESENT, SPACING_REQUIRES_REVIEW -> SingleOccurrenceOutcome.skippedUnsafeInline(inlinePlan.classification());
                case UNKNOWN_SOURCE, AMBIGUOUS_RUN_SPAN -> SingleOccurrenceOutcome.skippedUnknown(inlinePlan.classification());
                case MULTI_OBJECT_PARAGRAPH -> SingleOccurrenceOutcome.skippedUnknown(inlinePlan.classification());
            };
        }

        if (!ommlInjector.inject(occurrence, resolvedOccurrence.ommlXml())) {
            warn("Failed to inject inline OMML for " + resolvedOccurrence.resolvedPartName());
            return SingleOccurrenceOutcome.unresolvedOutcome(
                    SkipClassification.of(PatchSkipReason.XML_MUTATION_ROLLBACK, "failed to inject inline OMML")
            );
        }
        return SingleOccurrenceOutcome.inlinePatched();
    }

    private MultiParagraphOutcome patchMultiObjectParagraph(List<MathOccurrence> occurrences) throws IOException {
        if (occurrences.stream().anyMatch(MathOccurrence::paragraphHasNativeOmml)
                && !NativeOmmlCoexistence.nativeMathStandsApartFromObjects(occurrences.get(0).paragraph())) {
            warn("Skipped multi-object paragraph: native OMML already present in paragraph");
            return MultiParagraphOutcome.skipped(
                    MultiObjectPatchPlan.SkipReason.NATIVE_OMML_PRESENT,
                    SkipClassification.of(PatchSkipReason.NATIVE_OMML_PRESENT, "native OMML already present in paragraph")
            );
        }

        List<ResolvedMathOccurrence> resolvedOccurrences = new ArrayList<>();
        for (MathOccurrence occurrence : occurrences) {
            if (occurrence.sourceType() == MathOccurrence.SourceType.UNKNOWN) {
                warn("Skipped multi-object paragraph: at least one object has unknown source type");
                return MultiParagraphOutcome.skipped(
                        MultiObjectPatchPlan.SkipReason.UNKNOWN_SOURCE,
                        SkipClassification.of(PatchSkipReason.UNKNOWN_SOURCE_KIND, "at least one object has unknown source type")
                );
            }
            ResolutionResult resolution = resolveOccurrence(occurrence);
            if (resolution.resolvedOccurrence() == null) {
                warn("Skipped multi-object paragraph: at least one object could not be resolved from manifest");
                return MultiParagraphOutcome.skippedWithUnresolved(
                        MultiObjectPatchPlan.SkipReason.UNRESOLVED_MANIFEST,
                        resolution.classification(),
                        1
                );
            }
            resolvedOccurrences.add(resolution.resolvedOccurrence());
        }

        MultiObjectPatchPlan plan = multiObjectSafetyEvaluator.plan(resolvedOccurrences);
        if (!plan.safe()) {
            warn("Skipped multi-object paragraph: " + describeClassification(plan.classification()));
            return MultiParagraphOutcome.skipped(plan.skipReason(), plan.classification());
        }

        if (!ommlInjector.inject(plan)) {
            warn("Skipped multi-object paragraph: XML mutation failed while applying tier 3A patch plan");
            return MultiParagraphOutcome.skippedWithUnresolved(
                    MultiObjectPatchPlan.SkipReason.XML_MUTATION_FAILED,
                    SkipClassification.of(
                            PatchSkipReason.XML_MUTATION_ROLLBACK,
                            "XML mutation failed while applying tier 3A patch plan"
                    ),
                    occurrences.size()
            );
        }
        return MultiParagraphOutcome.patched(occurrences.size());
    }

    private ResolutionResult resolveOccurrence(MathOccurrence occurrence) throws IOException {
        List<String> candidatePartNames = candidatePartNames(occurrence);
        String resolvedPartName = null;
        String mathml = null;
        for (String partName : candidatePartNames) {
            if (partName == null || partName.isBlank()) {
                continue;
            }
            mathml = sidecarRepository.readMathml(partName);
            if (mathml != null && !mathml.isBlank()) {
                resolvedPartName = partName;
                break;
            }
        }
        if (resolvedPartName == null) {
            warn("unsupported: unresolved math object, no manifest match for "
                    + String.join(" | ", candidatePartNames.stream().filter(s -> s != null && !s.isBlank()).toList()));
            return ResolutionResult.failure(
                    SkipClassification.of(PatchSkipReason.UNRESOLVED_MANIFEST, "no manifest match for occurrence")
            );
        }

        String ommlXml;
        try {
            String normalizedMathml = mathmlNormalizer.normalize(mathml);
            if (!com.example.docxmath.MathmlContent.hasFormula(normalizedMathml)) {
                conversionDiagnostics.merge("unusable_mathml", 1, Integer::sum);
                warn("unsupported: empty or invalid MathML for " + resolvedPartName + "; original OLE retained");
                return ResolutionResult.failure(SkipClassification.of(
                        PatchSkipReason.OMML_CONVERSION_FAILED, "unsupported: empty or invalid MathML"));
            }
            ommlXml = mathmlToOmmlConverter.convert(normalizedMathml);
            String rejection = com.example.docxmath.MathmlContent.ommlRejectionReason(ommlXml);
            if (rejection != null) {
                conversionDiagnostics.merge(rejection, 1, Integer::sum);
                String detail = "failed: OMML conversion for " + resolvedPartName + ": OMML rejected: " + rejection;
                warn(detail + "; original OLE retained");
                return ResolutionResult.failure(
                        SkipClassification.of(PatchSkipReason.OMML_CONVERSION_FAILED, detail));
            }
        } catch (RuntimeException ex) {
            conversionDiagnostics.merge("conversion_exception", 1, Integer::sum);
            warn("failed: OMML conversion for " + resolvedPartName + "; original OLE retained: " + ex.getMessage());
            return ResolutionResult.failure(
                    SkipClassification.of(PatchSkipReason.OMML_CONVERSION_FAILED,
                            "failed: OMML conversion for " + resolvedPartName + ": " + ex.getMessage())
            );
        }
        return ResolutionResult.success(new ResolvedMathOccurrence(occurrence, resolvedPartName, ommlXml));
    }

    private static List<String> candidatePartNames(MathOccurrence occurrence) {
        if (occurrence.sourceType() == MathOccurrence.SourceType.OLE_BIN) {
            return List.of(occurrence.olePartName(), occurrence.previewPartName());
        }
        if (occurrence.sourceType() == MathOccurrence.SourceType.WMF_PREVIEW) {
            return List.of(occurrence.previewPartName(), occurrence.olePartName());
        }
        return List.of(occurrence.olePartName(), occurrence.previewPartName());
    }

    private void warn(String message) {
        if (logLevel != LogLevel.WARNINGS) {
            return;
        }
        System.err.println("[docx-omml-patch] " + message);
    }

    private static String describeClassification(SkipClassification classification) {
        if (classification == null) {
            return PatchSkipReason.OTHER_UNSAFE_MODEL.name();
        }
        return classification.detailOrReason();
    }

    private static List<ParagraphBatch> groupByParagraph(List<MathOccurrence> occurrences) {
        // Keyed by node identity: identity hash codes of two paragraphs can collide.
        Map<Node, ParagraphBatchBuilder> byParagraph = new IdentityHashMap<>();
        List<ParagraphBatchBuilder> batches = new ArrayList<>();
        for (MathOccurrence occurrence : occurrences) {
            byParagraph.computeIfAbsent(occurrence.paragraph().getCTP().getDomNode(), ignored -> {
                        ParagraphBatchBuilder builder = new ParagraphBatchBuilder(occurrence.paragraph());
                        batches.add(builder);
                        return builder;
                    })
                    .occurrences()
                    .add(occurrence);
        }
        return batches.stream()
                .map(builder -> new ParagraphBatch(builder.paragraph(), List.copyOf(builder.occurrences())))
                .toList();
    }

    public record PatchSummary(
            int totalOccurrences,
            int patchedBlocks,
            int patchedInline,
            int nativeOmmlUntouched,
            int unresolved,
            int skippedUnsafeInlineObjects,
            int skippedMultiObjectParagraphs,
            int skippedUnknownOrAmbiguous,
            int multiObjectPatchedParagraphs,
            int multiObjectSkippedUnsafeParagraphs,
            int multiObjectSkippedAmbiguousParagraphs,
            List<SkipBreakdownEntry> skipBreakdown,
            OmmlStructureSnapshot structureBeforePatch,
            OmmlStructureSnapshot structureAfterPatch,
            ObjectInventory objectInventory,
            Map<String, Integer> conversionDiagnostics
    ) {
        public PatchSummary {
            conversionDiagnostics = java.util.Collections.unmodifiableMap(new java.util.TreeMap<>(conversionDiagnostics));
        }

        public PatchSummary(
                int totalOccurrences, int patchedBlocks, int patchedInline, int nativeOmmlUntouched, int unresolved,
                int skippedUnsafeInlineObjects, int skippedMultiObjectParagraphs, int skippedUnknownOrAmbiguous,
                int multiObjectPatchedParagraphs, int multiObjectSkippedUnsafeParagraphs,
                int multiObjectSkippedAmbiguousParagraphs, List<SkipBreakdownEntry> skipBreakdown,
                OmmlStructureSnapshot structureBeforePatch, OmmlStructureSnapshot structureAfterPatch,
                ObjectInventory objectInventory
        ) {
            this(totalOccurrences, patchedBlocks, patchedInline, nativeOmmlUntouched, unresolved,
                    skippedUnsafeInlineObjects, skippedMultiObjectParagraphs, skippedUnknownOrAmbiguous,
                    multiObjectPatchedParagraphs, multiObjectSkippedUnsafeParagraphs,
                    multiObjectSkippedAmbiguousParagraphs, skipBreakdown, structureBeforePatch,
                    structureAfterPatch, objectInventory, Map.of());
        }
        // Earlier shape, without the object inventory (reported as not measured).
        public PatchSummary(
                int totalOccurrences, int patchedBlocks, int patchedInline, int nativeOmmlUntouched, int unresolved,
                int skippedUnsafeInlineObjects, int skippedMultiObjectParagraphs, int skippedUnknownOrAmbiguous,
                int multiObjectPatchedParagraphs, int multiObjectSkippedUnsafeParagraphs,
                int multiObjectSkippedAmbiguousParagraphs, List<SkipBreakdownEntry> skipBreakdown,
                OmmlStructureSnapshot structureBeforePatch, OmmlStructureSnapshot structureAfterPatch
        ) {
            this(totalOccurrences, patchedBlocks, patchedInline, nativeOmmlUntouched, unresolved,
                    skippedUnsafeInlineObjects, skippedMultiObjectParagraphs, skippedUnknownOrAmbiguous,
                    multiObjectPatchedParagraphs, multiObjectSkippedUnsafeParagraphs,
                    multiObjectSkippedAmbiguousParagraphs, skipBreakdown, structureBeforePatch, structureAfterPatch, null);
        }

        public int skipBreakdownCount(PatchSkipReason reason) {
            return skipBreakdown.stream()
                    .filter(entry -> entry.reason() == reason)
                    .mapToInt(SkipBreakdownEntry::count)
                    .findFirst()
                    .orElse(0);
        }

        public String ommlDriftWarningToken() {
            if (structureBeforePatch == null || structureAfterPatch == null) {
                return "";
            }
            StringJoiner joiner = new StringJoiner("|");
            if (structureBeforePatch.equationCount() != structureAfterPatch.equationCount()) {
                joiner.add("eq");
            }
            if (structureBeforePatch.inlineEquationCount() != structureAfterPatch.inlineEquationCount()) {
                joiner.add("inline");
            }
            if (structureBeforePatch.blockEquationCount() != structureAfterPatch.blockEquationCount()) {
                joiner.add("block");
            }
            if (!structureBeforePatch.shapeSummary().equals(structureAfterPatch.shapeSummary())) {
                joiner.add("shape");
            }
            return joiner.toString();
        }

        public String ommlDriftClass() {
            if (ommlDriftWarningToken().isEmpty()) {
                return "";
            }
            if (patchedBlocks > 0 || patchedInline > 0 || multiObjectPatchedParagraphs > 0) {
                return "expected_patch_drift";
            }
            return "unexpected_native_drift";
        }

        public String ommlDriftPair() {
            if (ommlDriftWarningToken().isEmpty()) {
                return "";
            }
            return "before(" + formatSnapshot(structureBeforePatch) + ")->after(" + formatSnapshot(structureAfterPatch) + ")";
        }

        public String ommlDriftBundle() {
            String warning = ommlDriftWarningToken();
            if (warning.isEmpty()) {
                return "";
            }
            return "warn:" + warning
                    + ";class:" + ommlDriftClass()
                    + ";pair:" + ommlDriftPair();
        }

        public String ommlPreservationToken() {
            if (structureBeforePatch == null || structureAfterPatch == null) {
                return "";
            }
            String warning = ommlDriftWarningToken();
            if (warning.isEmpty()) {
                return "preserved";
            }
            String driftClass = ommlDriftClass();
            if ("expected_patch_drift".equals(driftClass)) {
                return "drift_expected:" + warning;
            }
            if ("unexpected_native_drift".equals(driftClass)) {
                return "drift_unexpected:" + warning;
            }
            return "drift:" + warning;
        }

        private static String formatSnapshot(OmmlStructureSnapshot snapshot) {
            if (snapshot == null) {
                return "";
            }
            return "eq:" + snapshot.equationCount()
                    + ",inline:" + snapshot.inlineEquationCount()
                    + ",block:" + snapshot.blockEquationCount()
                    + ",shape:" + snapshot.shapeSummary();
        }
    }

    public record OmmlStructureSnapshot(
            int equationCount,
            int inlineEquationCount,
            int blockEquationCount,
            String shapeSummary
    ) {
    }

    public record SkipBreakdownEntry(PatchSkipReason reason, int count) {
    }

    private record ParagraphBatch(XWPFParagraph paragraph, List<MathOccurrence> occurrences) {
    }

    private record ParagraphBatchBuilder(XWPFParagraph paragraph, List<MathOccurrence> occurrences) {
        private ParagraphBatchBuilder(XWPFParagraph paragraph) {
            this(paragraph, new ArrayList<>());
        }
    }

    private record SingleOccurrenceOutcome(
            int patchedBlocks,
            int patchedInline,
            int unresolved,
            int skippedUnsafeInlineObjects,
            int skippedUnknownOrAmbiguous,
            SkipClassification classification
    ) {
        private static SingleOccurrenceOutcome blockPatched() {
            return new SingleOccurrenceOutcome(1, 0, 0, 0, 0, null);
        }

        private static SingleOccurrenceOutcome inlinePatched() {
            return new SingleOccurrenceOutcome(0, 1, 0, 0, 0, null);
        }

        private static SingleOccurrenceOutcome unresolvedOutcome(SkipClassification classification) {
            return new SingleOccurrenceOutcome(0, 0, 1, 0, 0, classification);
        }

        private static SingleOccurrenceOutcome skippedUnsafeInline(SkipClassification classification) {
            return new SingleOccurrenceOutcome(0, 0, 0, 1, 0, classification);
        }

        private static SingleOccurrenceOutcome skippedNoPatchWork(SkipClassification classification) {
            return new SingleOccurrenceOutcome(0, 0, 0, 0, 0, classification);
        }

        private static SingleOccurrenceOutcome skippedUnknown(SkipClassification classification) {
            return new SingleOccurrenceOutcome(0, 0, 0, 0, 1, classification);
        }
    }

    private record MultiParagraphOutcome(
            boolean patchedParagraph,
            int patchedInlineObjects,
            boolean skippedParagraph,
            MultiObjectPatchPlan.SkipReason skipReason,
            SkipClassification classification,
            int unresolvedOccurrences
    ) {
        private static MultiParagraphOutcome patched(int patchedInlineObjects) {
            return new MultiParagraphOutcome(true, patchedInlineObjects, false, null, null, 0);
        }

        private static MultiParagraphOutcome skipped(
                MultiObjectPatchPlan.SkipReason skipReason,
                SkipClassification classification
        ) {
            return new MultiParagraphOutcome(false, 0, true, skipReason, classification, 0);
        }

        private static MultiParagraphOutcome skippedWithUnresolved(
                MultiObjectPatchPlan.SkipReason skipReason,
                SkipClassification classification,
                int unresolvedOccurrences
        ) {
            return new MultiParagraphOutcome(false, 0, true, skipReason, classification, unresolvedOccurrences);
        }
    }

    private record ResolutionResult(
            ResolvedMathOccurrence resolvedOccurrence,
            SkipClassification classification
    ) {
        private static ResolutionResult success(ResolvedMathOccurrence resolvedOccurrence) {
            return new ResolutionResult(resolvedOccurrence, null);
        }

        private static ResolutionResult failure(SkipClassification classification) {
            return new ResolutionResult(null, classification);
        }
    }

    private static EnumMap<PatchSkipReason, Integer> zeroedSkipBreakdown() {
        EnumMap<PatchSkipReason, Integer> breakdown = new EnumMap<>(PatchSkipReason.class);
        for (PatchSkipReason reason : PatchSkipReason.values()) {
            breakdown.put(reason, 0);
        }
        return breakdown;
    }

    private static void incrementSkipBreakdown(
            EnumMap<PatchSkipReason, Integer> breakdown,
            SkipClassification classification
    ) {
        if (breakdown == null || classification == null || classification.reason() == null) {
            return;
        }
        breakdown.merge(classification.reason(), 1, Integer::sum);
    }

    private static List<SkipBreakdownEntry> buildBreakdownEntries(EnumMap<PatchSkipReason, Integer> breakdown) {
        List<SkipBreakdownEntry> entries = new ArrayList<>();
        for (PatchSkipReason reason : PatchSkipReason.values()) {
            entries.add(new SkipBreakdownEntry(reason, breakdown.getOrDefault(reason, 0)));
        }
        return List.copyOf(entries);
    }

    private static OmmlStructureSnapshot inspectOmmlStructure(XWPFDocument document) {
        Node root = document.getDocument().getDomNode();
        int[] counts = inspectOmmlNode(root, false);
        int equationCount = counts[0];
        int blockEquationCount = counts[1];
        int inlineEquationCount = counts[2];
        return new OmmlStructureSnapshot(
                equationCount,
                inlineEquationCount,
                blockEquationCount,
                ommlShapeSummary(inlineEquationCount, blockEquationCount)
        );
    }

    private static int[] inspectOmmlNode(Node node, boolean inMathPara) {
        int[] counts = new int[]{0, 0, 0};
        if (node == null) {
            return counts;
        }
        boolean currentInMathPara = inMathPara || isOmmlNode(node, "oMathPara");
        if (isOmmlNode(node, "oMathPara")) {
            counts[1]++;
        }
        if (isOmmlNode(node, "oMath")) {
            counts[0]++;
            if (!currentInMathPara) {
                counts[2]++;
            }
        }
        NodeList children = node.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            int[] childCounts = inspectOmmlNode(children.item(i), currentInMathPara);
            counts[0] += childCounts[0];
            counts[1] += childCounts[1];
            counts[2] += childCounts[2];
        }
        return counts;
    }

    private static boolean isOmmlNode(Node node, String localName) {
        return node != null
                && OMML_NS.equals(node.getNamespaceURI())
                && localName.equals(node.getLocalName());
    }

    private static String ommlShapeSummary(int inlineEquationCount, int blockEquationCount) {
        if (inlineEquationCount > 0 && blockEquationCount > 0) {
            return "mixed_inline_block";
        }
        if (inlineEquationCount > 0) {
            return "inline_only";
        }
        if (blockEquationCount > 0) {
            return "block_only";
        }
        return "no_omml";
    }
}
