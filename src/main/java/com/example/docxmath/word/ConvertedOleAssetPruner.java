package com.example.docxmath.word;

import org.apache.poi.ooxml.util.DocumentHelper;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.opc.PackageAccess;
import org.apache.poi.openxml4j.opc.PackagePart;
import org.apache.poi.openxml4j.opc.PackagePartName;
import org.apache.poi.openxml4j.opc.PackageRelationship;
import org.apache.poi.openxml4j.opc.PackagingURIHelper;
import org.apache.poi.openxml4j.opc.TargetMode;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Opt-in second pass for {@code --patch-docx --prune-converted-ole-assets}.
 *
 * <p>After a MathType object has been replaced by OMML, the patched package still carries the OLE payload and
 * the preview image of that object, and the relationships that pointed to them. This pass removes them, and
 * nothing else. It never runs unless requested.
 *
 * <p>Rules:
 * <ul>
 *   <li>A relationship is identified by its owner part and its id. The same id in another part is another
 *       relationship.</li>
 *   <li>Only the OLE and preview relationships of objects that the patcher converted in this run are
 *       considered. A relationship goes only when it is internal, has the expected type, and the owner XML has
 *       no use left for its id.</li>
 *   <li>A part goes only when no remaining relationship of any part of the package (document, header, footer,
 *       package level, ...) points to it and it has no relationships of its own. Removing a relationship and
 *       deleting its target are separate decisions.</li>
 *   <li>A part is identified the way the package identifies it: part names are equal without regard to letter
 *       case, so a target spelled {@code media/IMAGE1.WMF} is the part stored as {@code media/image1.wmf}.
 *       Counting, deciding and verifying all use that identity; reports and ZIP entries use the name the part
 *       has in the package. The spelling of a kept relationship is not touched.</li>
 *   <li>Anything that cannot be resolved is kept.</li>
 * </ul>
 */
public final class ConvertedOleAssetPruner {
    static final String RELATIONSHIPS_NS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    static final String OFFICE_NS = "urn:schemas-microsoft-com:office:office";
    static final String OLE_TYPE = RELATIONSHIPS_NS + "/oleObject";
    static final String IMAGE_TYPE = RELATIONSHIPS_NS + "/image";

    private ConvertedOleAssetPruner() {
    }

    /** A MathType object that the patcher replaced by OMML, named by its owner part and relationship ids. */
    public record ConvertedObject(String ownerPartName, String oleRelationshipId, String previewRelationshipId) {
    }

    /** The request cannot be carried out safely; no output has been published. */
    public static final class PruneRefusedException extends IOException {
        public PruneRefusedException(String message) {
            super(message);
        }
    }

    public record Report(
            int convertedObjects,
            List<String> removedRelationships,
            List<String> removedParts,
            Map<String, String> keptRelationships,
            Map<String, String> keptParts
    ) {
        public Report {
            removedRelationships = List.copyOf(removedRelationships);
            removedParts = List.copyOf(removedParts);
            keptRelationships = java.util.Collections.unmodifiableMap(new TreeMap<>(keptRelationships));
            keptParts = java.util.Collections.unmodifiableMap(new TreeMap<>(keptParts));
        }

        public static Report nothingConverted() {
            return new Report(0, List.of(), List.of(), Map.of(), Map.of());
        }

        public long relationshipsKept(String reasonPrefix) {
            return keptRelationships.values().stream().filter(reason -> reason.startsWith(reasonPrefix)).count();
        }

        /** One line for the patch log; only printed when pruning was requested. */
        public String summaryLine() {
            return "OLE asset pruning: converted_objects=" + convertedObjects
                    + " relationships_removed=" + removedRelationships.size()
                    + " parts_removed=" + removedParts.size()
                    + " relationships_kept_in_use=" + relationshipsKept("in use")
                    + " relationships_kept_undetermined=" + relationshipsKept("undetermined")
                    + " parts_kept_shared=" + keptParts.size();
        }
    }

    private enum Role { OLE, PREVIEW }

    /** A relationship chosen for removal: its owner, its id, and the part it reaches, by the name the package has for it. */
    private record Edge(String owner, String id, PackagePartName target) {
    }

    /**
     * Writes {@code prunedDocx} from {@code patchedDocx}. {@code prunedDocx} must not exist; it is removed again
     * if anything fails, so a caller never sees a half-written package.
     */
    public static Report prune(Path patchedDocx, Path prunedDocx, List<ConvertedObject> converted) throws IOException {
        if (Files.exists(prunedDocx)) {
            throw new PruneRefusedException("refusing to overwrite " + prunedDocx);
        }
        Files.copy(patchedDocx, prunedDocx);
        try {
            Report report;
            OPCPackage pkg;
            try {
                pkg = OPCPackage.open(prunedDocx.toFile(), PackageAccess.READ_WRITE);
            } catch (InvalidFormatException ex) {
                throw new IOException("patched package cannot be opened for pruning", ex);
            }
            try {
                report = applyTo(pkg, converted);
            } catch (IOException | RuntimeException | InvalidFormatException ex) {
                pkg.revert();
                throw ex instanceof IOException io ? io : new IOException("pruning failed; nothing was published", ex);
            }
            pkg.close();
            verify(patchedDocx, prunedDocx, report);
            return report;
        } catch (IOException | RuntimeException ex) {
            Files.deleteIfExists(prunedDocx);
            throw ex;
        }
    }

    private static Report applyTo(OPCPackage pkg, List<ConvertedObject> converted)
            throws IOException, InvalidFormatException {
        // owner part -> relationship id -> roles the converted objects give it
        Map<String, Map<String, Set<Role>>> candidates = new LinkedHashMap<>();
        for (ConvertedObject object : converted) {
            if (object == null || isBlank(object.ownerPartName())) {
                continue;
            }
            Map<String, Set<Role>> byId = candidates.computeIfAbsent(object.ownerPartName(), ignored -> new LinkedHashMap<>());
            if (!isBlank(object.oleRelationshipId())) {
                byId.computeIfAbsent(object.oleRelationshipId(), ignored -> new LinkedHashSet<>()).add(Role.OLE);
            }
            if (!isBlank(object.previewRelationshipId())) {
                byId.computeIfAbsent(object.previewRelationshipId(), ignored -> new LinkedHashSet<>()).add(Role.PREVIEW);
            }
        }

        Map<String, String> keptRelationships = new TreeMap<>();
        List<Edge> toRemove = new ArrayList<>();
        for (Map.Entry<String, Map<String, Set<Role>>> owner : candidates.entrySet()) {
            String ownerName = owner.getKey();
            PackagePart ownerPart = partOrNull(pkg, ownerName);
            if (ownerPart == null) {
                owner.getValue().keySet().forEach(id -> keptRelationships.put(ownerName + "#" + id, "undetermined: owner part not found"));
                continue;
            }
            UseSites uses = UseSites.of(ownerPart, owner.getValue().keySet());
            for (Map.Entry<String, Set<Role>> entry : owner.getValue().entrySet()) {
                String id = entry.getKey();
                String key = ownerName + "#" + id;
                PackageRelationship relationship = ownerPart.getRelationship(id);
                if (relationship == null) {
                    keptRelationships.put(key, "undetermined: relationship not found in its owner");
                } else if (relationship.getTargetMode() != TargetMode.INTERNAL) {
                    keptRelationships.put(key, "undetermined: external target");
                } else if (entry.getValue().size() != 1) {
                    keptRelationships.put(key, "undetermined: used both as OLE and as preview relationship");
                } else if (!expectedType(entry.getValue().iterator().next()).equals(relationship.getRelationshipType())) {
                    keptRelationships.put(key, "undetermined: unexpected relationship type " + relationship.getRelationshipType());
                } else if (uses.parseFailure != null) {
                    keptRelationships.put(key, "undetermined: owner XML could not be read (" + uses.parseFailure + ")");
                } else if (uses.count(id) > 0) {
                    keptRelationships.put(key, "in use: " + uses.count(id) + " use site(s) left in " + ownerName);
                } else if (uses.unexplained(id) > 0) {
                    keptRelationships.put(key, "undetermined: the id still appears in " + ownerName + " outside a relationship attribute");
                } else {
                    PackagePart target = targetPart(pkg, relationship);
                    if (target == null) {
                        keptRelationships.put(key, "undetermined: target part cannot be resolved");
                    } else {
                        toRemove.add(new Edge(ownerName, id, target.getPartName()));
                    }
                }
            }
        }

        // Incoming relationships of every part, from every relationship set of the package. PackagePartName
        // compares as the package does, so every spelling of a target counts towards the same part.
        Map<PackagePartName, Integer> incoming = new HashMap<>();
        boolean everyTargetResolved = true;
        List<PackageRelationship> all = new ArrayList<>();
        pkg.getRelationships().forEach(all::add);
        for (PackagePart part : pkg.getParts()) {
            if (!part.isRelationshipPart()) {
                part.getRelationships().forEach(all::add);
            }
        }
        for (PackageRelationship relationship : all) {
            if (relationship.getTargetMode() != TargetMode.INTERNAL) {
                continue;
            }
            PackagePartName target = targetName(relationship);
            if (target == null) {
                everyTargetResolved = false;
            } else {
                incoming.merge(target, 1, Integer::sum);
            }
        }

        Map<PackagePartName, Integer> removedPerTarget = new HashMap<>();
        Map<String, PackagePartName> candidateParts = new TreeMap<>(); // by the name the part has in the package
        for (Edge edge : toRemove) {
            removedPerTarget.merge(edge.target(), 1, Integer::sum);
            candidateParts.put(edge.target().getName(), edge.target());
        }
        List<String> removedParts = new ArrayList<>();
        List<PackagePartName> partsToRemove = new ArrayList<>();
        Map<String, String> keptParts = new TreeMap<>();
        for (Map.Entry<String, PackagePartName> candidate : candidateParts.entrySet()) {
            String name = candidate.getKey();
            int left = incoming.getOrDefault(candidate.getValue(), 0) - removedPerTarget.get(candidate.getValue());
            PackagePart part = partOrNull(pkg, candidate.getValue());
            if (!everyTargetResolved) {
                keptParts.put(name, "a relationship of the package has a target that cannot be resolved");
            } else if (left > 0) {
                keptParts.put(name, left + " other relationship(s) still point to it");
            } else if (part == null || part.isRelationshipPart() || part.hasRelationships()) {
                keptParts.put(name, "it has relationships of its own");
            } else {
                removedParts.add(name);
                partsToRemove.add(candidate.getValue());
            }
        }

        List<String> removedRelationships = new ArrayList<>();
        for (Edge edge : toRemove) {
            partOrNull(pkg, edge.owner()).removeRelationship(edge.id());
            removedRelationships.add(edge.owner() + "#" + edge.id());
        }
        for (PackagePartName name : partsToRemove) {
            pkg.removePart(name);
        }
        return new Report(converted.size(), removedRelationships, removedParts, keptRelationships, keptParts);
    }

    /** Reopens both packages and checks that the pruned one differs from the patched one only as reported. */
    private static void verify(Path patchedDocx, Path prunedDocx, Report report) throws IOException {
        try (OPCPackage before = OPCPackage.open(patchedDocx.toFile(), PackageAccess.READ);
             OPCPackage after = OPCPackage.open(prunedDocx.toFile(), PackageAccess.READ)) {
            Map<String, PackagePart> afterParts = new LinkedHashMap<>();
            for (PackagePart part : after.getParts()) {
                afterParts.put(part.getPartName().getName(), part);
            }
            Set<String> removed = Set.copyOf(report.removedParts());
            Set<String> removedRelationships = Set.copyOf(report.removedRelationships());
            for (PackagePart part : before.getParts()) {
                String name = part.getPartName().getName();
                if (part.isRelationshipPart()) {
                    continue;
                }
                PackagePart kept = afterParts.get(name);
                if (removed.contains(name)) {
                    require(kept == null, "part was not removed: " + name);
                    continue;
                }
                require(kept != null, "part is missing after pruning: " + name);
                Map<String, String> expected = new TreeMap<>();
                for (PackageRelationship relationship : part.getRelationships()) {
                    if (!removedRelationships.contains(name + "#" + relationship.getId())) {
                        expected.put(relationship.getId(), describe(relationship));
                    }
                }
                Map<String, String> actual = new TreeMap<>();
                for (PackageRelationship relationship : kept.getRelationships()) {
                    actual.put(relationship.getId(), describe(relationship));
                    if (relationship.getTargetMode() == TargetMode.INTERNAL) {
                        // Looked up as the package resolves it, not by the spelling of the target.
                        PackagePartName target = targetName(relationship);
                        require(target == null || partOrNull(after, target) != null,
                                "relationship " + name + "#" + relationship.getId() + " points to a removed part");
                    }
                }
                require(expected.equals(actual), "relationships of " + name + " differ from the plan");
            }
            for (String name : afterParts.keySet()) {
                require(afterParts.get(name).isRelationshipPart() || partOrNull(before, name) != null, "unexpected new part: " + name);
            }
        } catch (InvalidFormatException ex) {
            throw new IOException("pruned package cannot be verified", ex);
        }
        // Stored bytes of every entry that is neither removed nor package bookkeeping must be unchanged.
        Set<String> removedEntries = new LinkedHashSet<>();
        report.removedParts().forEach(name -> removedEntries.add(name.substring(1)));
        try (ZipFile before = new ZipFile(patchedDocx.toFile()); ZipFile after = new ZipFile(prunedDocx.toFile())) {
            for (ZipEntry entry : java.util.Collections.list(before.entries())) {
                String name = entry.getName();
                if (entry.isDirectory() || name.endsWith(".rels") || name.equals("[Content_Types].xml")) {
                    continue;
                }
                ZipEntry kept = after.getEntry(name);
                if (removedEntries.contains(name)) {
                    require(kept == null, "entry was not removed: " + name);
                    continue;
                }
                require(kept != null, "entry is missing after pruning: " + name);
                try (InputStream a = before.getInputStream(entry); InputStream b = after.getInputStream(kept)) {
                    require(Arrays.equals(a.readAllBytes(), b.readAllBytes()), "entry changed during pruning: " + name);
                }
            }
        }
    }

    private static void require(boolean condition, String message) throws IOException {
        if (!condition) {
            throw new IOException("pruned package failed verification: " + message);
        }
    }

    private static String describe(PackageRelationship relationship) {
        return relationship.getRelationshipType() + " " + relationship.getTargetMode() + " " + relationship.getTargetURI();
    }

    private static String expectedType(Role role) {
        return role == Role.OLE ? OLE_TYPE : IMAGE_TYPE;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static PackagePart partOrNull(OPCPackage pkg, String partName) {
        try {
            return pkg.getPart(PackagingURIHelper.createPartName(partName));
        } catch (InvalidFormatException | RuntimeException ex) {
            return null;
        }
    }

    /** The part of that name, looked up with the package's own name equality (letter case is not significant). */
    private static PackagePart partOrNull(OPCPackage pkg, PackagePartName partName) {
        try {
            return pkg.getPart(partName);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /**
     * Target of an internal relationship resolved against its owner, as the package model does; null when it is
     * not a part name. Two results are equal when the package takes them for the same part, whatever the
     * spelling; the name a part really has comes from {@link PackagePart#getPartName()}.
     */
    private static PackagePartName targetName(PackageRelationship relationship) {
        try {
            return PackagingURIHelper.createPartName(relationship.getTargetURI());
        } catch (InvalidFormatException | RuntimeException ex) {
            return null;
        }
    }

    /** The part an internal relationship reaches in this package, or null when there is none. */
    private static PackagePart targetPart(OPCPackage pkg, PackageRelationship relationship) {
        PackagePartName name = targetName(relationship);
        return name == null ? null : partOrNull(pkg, name);
    }

    /** Where the owner XML still uses relationship ids: {@code r:*} attributes and the legacy {@code o:relid}. */
    private static final class UseSites {
        private final Map<String, Integer> uses = new HashMap<>();
        private final Map<String, Integer> elsewhere = new HashMap<>();
        private String parseFailure;

        static UseSites of(PackagePart owner, Set<String> ids) {
            UseSites result = new UseSites();
            try (InputStream in = owner.getInputStream()) {
                Document document = DocumentHelper.readDocument(in);
                result.walk(document.getDocumentElement(), ids);
            } catch (Exception ex) {
                result.parseFailure = ex.getClass().getSimpleName();
            }
            return result;
        }

        private void walk(Element element, Set<String> ids) {
            NamedNodeMap attributes = element.getAttributes();
            for (int i = 0; i < attributes.getLength(); i++) {
                Node attribute = attributes.item(i);
                String value = attribute.getNodeValue();
                if (!ids.contains(value)) {
                    continue;
                }
                String namespace = attribute.getNamespaceURI();
                boolean relationshipAttribute = RELATIONSHIPS_NS.equals(namespace)
                        || (OFFICE_NS.equals(namespace) && "relid".equals(attribute.getLocalName()));
                (relationshipAttribute ? uses : elsewhere).merge(value, 1, Integer::sum);
            }
            for (Node child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
                if (child instanceof Element childElement) {
                    walk(childElement, ids);
                }
            }
        }

        int count(String id) {
            return uses.getOrDefault(id, 0);
        }

        int unexplained(String id) {
            return elsewhere.getOrDefault(id, 0);
        }
    }
}
