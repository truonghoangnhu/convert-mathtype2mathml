package com.example.docxmath.word;

import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFStyles;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Decides whether OLE objects may be replaced in a paragraph that already holds native OMML.
 * The replacement only swaps whole object runs for new paragraph-level equations, so it is
 * allowed when the structure itself shows that source math and objects are separate things:
 *
 * <ul>
 * <li>the paragraph holds nothing but its properties, runs, bookmark and proofing markers and
 *     inline {@code m:oMath} children (no hyperlink, revision, content control, field or
 *     display-math wrapper, so no math or object is nested out of sight);</li>
 * <li>every object is alone in a run of that paragraph (run properties aside), so replacing the
 *     run cannot move text, a drawing or a break;</li>
 * <li>no object run touches a native equation: going either way from the object, something
 *     that is shown in the line of text comes before any source math.</li>
 * </ul>
 *
 * Only what a reader sees in the line counts as standing between the two: shown text (spaces
 * included when the file preserves them), a tab, a break, a symbol, an inline picture or another
 * object. A run that holds none of these is stepped over, and so is a run that is not known to be
 * shown. In particular a floating picture ({@code wp:anchor}) is placed by its anchor and wrap,
 * not in the line; hidden text ({@code w:vanish}, on the run or from a style, see
 * {@link TextVisibility}) is in the file but not on the page; and text made only of zero-width
 * format characters such as U+200B has no extent. None of these separates an object from an
 * equation, though all are kept as they are when the paragraph is patched. Run content this class
 * does not know is not taken as a separator either.
 *
 * Anything else keeps the whole paragraph. Observed on one real paragraph (two nuclide objects,
 * one native equation, one anchored picture at the start, prose between them all); it is not a
 * general mixed-paragraph planner.
 */
final class NativeOmmlCoexistence {
    private static final String WORD_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String MATH_NS = "http://schemas.openxmlformats.org/officeDocument/2006/math";
    private static final String DRAWING_NS = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing";
    private static final String XML_NS = "http://www.w3.org/XML/1998/namespace";
    private static final Set<String> MARKERS = Set.of("bookmarkStart", "bookmarkEnd", "proofErr");
    // Run children that are always shown in the line. Text and drawings are decided by content.
    private static final Set<String> INLINE_RUN_CONTENT = Set.of("tab", "br", "cr", "sym", "noBreakHyphen", "object");

    private NativeOmmlCoexistence() { }

    static boolean nativeMathStandsApartFromObjects(XWPFParagraph source) {
        Node paragraph = source.getCTP().getDomNode();
        if (!isWord(paragraph, "p")) return false;
        List<Element> objects = PoiMathSourceDetector.findDescendants(paragraph, "object");
        if (objects.isEmpty()) return false;
        int nativeChildren = 0;
        for (Node child = paragraph.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child.getNodeType() != Node.ELEMENT_NODE) continue;
            if (isMath(child, "oMath")) {
                nativeChildren++;
            } else if (!isWord(child, "pPr") && !isWord(child, "r") && !isMarker(child)) {
                return false;
            }
        }
        // Every equation in the paragraph is one of those children: none sits inside a run.
        if (nativeChildren == 0
                || nativeChildren != PoiMathSourceDetector.findDescendants(paragraph, "oMath").size()
                || !PoiMathSourceDetector.findDescendants(paragraph, "oMathPara").isEmpty()) {
            return false;
        }
        TextVisibility visibility = new TextVisibility(source);
        for (Element object : objects) {
            Node run = object.getParentNode();
            if (!isWord(object, "object") || !isWord(run, "r") || run.getParentNode() != paragraph
                    || !holdsOnly(run, object)) {
                return false;
            }
            if (isMath(nearestContent(run, false, visibility), "oMath")
                    || isMath(nearestContent(run, true, visibility), "oMath")) {
                return false;
            }
        }
        return true;
    }

    private static boolean holdsOnly(Node run, Node object) {
        for (Node child = run.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child.getNodeType() == Node.ELEMENT_NODE && child != object && !isWord(child, "rPr")) return false;
        }
        return true;
    }

    // The closest sibling on one side that is neither a marker nor a run showing nothing in the line.
    private static Node nearestContent(Node run, boolean forward, TextVisibility visibility) {
        for (Node node = step(run, forward); node != null; node = step(node, forward)) {
            if (node.getNodeType() != Node.ELEMENT_NODE || isMarker(node)) continue;
            if (isWord(node, "r") && !showsInlineContent(node, visibility)) continue;
            return node;
        }
        return null;
    }

    private static Node step(Node node, boolean forward) {
        return forward ? node.getNextSibling() : node.getPreviousSibling();
    }

    private static boolean showsInlineContent(Node run, TextVisibility visibility) {
        if (!visibility.shows(run)) return false;
        for (Node child = run.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child.getNodeType() != Node.ELEMENT_NODE) continue;
            if (isWord(child, "t") ? showsText((Element) child)
                    : isWord(child, "drawing") ? directChild(child, DRAWING_NS, "inline") != null
                    : WORD_NS.equals(child.getNamespaceURI()) && INLINE_RUN_CONTENT.contains(child.getLocalName())) {
                return true;
            }
        }
        return false;
    }

    // Text shows something when it holds a character with an extent of its own. Unicode format
    // characters (U+200B zero-width space, joiners, word joiner, U+FEFF, soft hyphen) have none,
    // preserved or not. XML white space is a real boundary, but only when the file says to keep
    // it (xml:space="preserve"); otherwise it is dropped.
    private static boolean showsText(Element text) {
        StringBuilder value = new StringBuilder();
        // XMLBeans' live DOM has no getTextContent.
        for (Node part = text.getFirstChild(); part != null; part = part.getNextSibling()) {
            if (part.getNodeValue() != null) value.append(part.getNodeValue());
        }
        boolean preserved = "preserve".equals(text.getAttributeNS(XML_NS, "space"));
        return value.codePoints().anyMatch(c -> Character.getType(c) != Character.FORMAT
                && (preserved || !(c == ' ' || c == '\t' || c == '\n' || c == '\r')));
    }

    /**
     * Whether the runs of one paragraph are known to be shown, as far as {@code w:vanish} goes.
     *
     * <p>{@code w:vanish} on the run itself is absolute: on hides the run, off shows it whatever
     * its styles say. Without it the hidden state comes from the styles, and there it is not a
     * plain inherited value: a style can switch off what the style it is based on switched on,
     * and the state flips between style levels, so text under a hiding paragraph style and a
     * hiding character style is shown again (seen in Word 16.115). That arithmetic is not worked
     * out here. A run is taken as shown only when nothing that applies to it switches
     * {@code w:vanish} on at all: the run defaults, the paragraph style (the one named, or the
     * default one), the default character style, the style of every table around the paragraph
     * with its conditional parts, the run's own character style, and every style those are based
     * on. A style reference that cannot be followed to the end (no such style, or a basedOn loop)
     * is not taken as shown either. So a run Word shows only after such a switch or flip is not
     * used as a separator: the cost is a retained object, never a patch across hidden text.
     * Styles that never switch {@code w:vanish} on do not hide anything.
     *
     * <p>Not read: {@code w:specVanish}, {@code w:webHidden}, tracked property changes and
     * numbering-level run properties (they format the list label, not the run).
     */
    private static final class TextVisibility {
        private final Map<String, Element> styles = new HashMap<>();
        private final boolean paragraphMayHide;

        TextVisibility(XWPFParagraph paragraph) {
            XWPFStyles part = paragraph.getDocument() == null ? null : paragraph.getDocument().getStyles();
            Node root = part == null || part.getCtStyles() == null ? null : part.getCtStyles().getDomNode();
            Map<String, List<String>> defaults = new HashMap<>();
            for (Node child = root == null ? null : root.getFirstChild(); child != null; child = child.getNextSibling()) {
                if (!isWord(child, "style")) continue;
                Element style = (Element) child;
                styles.putIfAbsent(style.getAttributeNS(WORD_NS, "styleId"), style);
                if (style.hasAttributeNS(WORD_NS, "default")
                        && DisplayEquationPlacement.isOnValue(style.getAttributeNS(WORD_NS, "default"))) {
                    defaults.computeIfAbsent(style.getAttributeNS(WORD_NS, "type"), type -> new ArrayList<>())
                            .add(style.getAttributeNS(WORD_NS, "styleId"));
                }
            }
            Node paragraphNode = paragraph.getCTP().getDomNode();
            boolean mayHide = switchesHiddenOn(directChild(directChild(directChild(root, WORD_NS, "docDefaults"),
                    WORD_NS, "rPrDefault"), WORD_NS, "rPr"));
            mayHide |= anyMayHide(named(directChild(paragraphNode, WORD_NS, "pPr"), "pStyle", defaults.get("paragraph")));
            mayHide |= anyMayHide(defaults.get("character"));
            for (Node node = paragraphNode.getParentNode(); node != null; node = node.getParentNode()) {
                if (isWord(node, "tbl")) {
                    mayHide |= anyMayHide(named(directChild(node, WORD_NS, "tblPr"), "tblStyle", defaults.get("table")));
                }
            }
            paragraphMayHide = mayHide;
        }

        boolean shows(Node run) {
            Node properties = directChild(run, WORD_NS, "rPr");
            Node direct = directChild(properties, WORD_NS, "vanish");
            if (direct != null) return !DisplayEquationPlacement.isOn((Element) direct);
            if (paragraphMayHide) return false;
            Node style = directChild(properties, WORD_NS, "rStyle");
            return style == null || !mayHide(((Element) style).getAttributeNS(WORD_NS, "val"));
        }

        // The style a properties element names, or else the default styles of that kind.
        private static List<String> named(Node properties, String reference, List<String> defaults) {
            Node named = directChild(properties, WORD_NS, reference);
            return named == null ? defaults : List.of(((Element) named).getAttributeNS(WORD_NS, "val"));
        }

        private boolean anyMayHide(List<String> styleIds) {
            return styleIds != null && styleIds.stream().anyMatch(this::mayHide);
        }

        // The style, or one it is based on, switches hidden text on; or the chain has no known end.
        private boolean mayHide(String styleId) {
            Set<String> seen = new HashSet<>();
            while (true) {
                Element style = styles.get(styleId);
                if (style == null || !seen.add(styleId)) return true;
                if (switchesHiddenOn(directChild(style, WORD_NS, "rPr"))) return true;
                for (Node part = style.getFirstChild(); part != null; part = part.getNextSibling()) {
                    if (isWord(part, "tblStylePr") && switchesHiddenOn(directChild(part, WORD_NS, "rPr"))) return true;
                }
                Node parent = directChild(style, WORD_NS, "basedOn");
                if (parent == null) return false;
                styleId = ((Element) parent).getAttributeNS(WORD_NS, "val");
            }
        }

        private static boolean switchesHiddenOn(Node runProperties) {
            Node vanish = directChild(runProperties, WORD_NS, "vanish");
            return vanish != null && DisplayEquationPlacement.isOn((Element) vanish);
        }
    }

    private static Node directChild(Node parent, String namespace, String name) {
        for (Node child = parent == null ? null : parent.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (namespace.equals(child.getNamespaceURI()) && name.equals(child.getLocalName())) return child;
        }
        return null;
    }

    private static boolean isMarker(Node node) {
        return WORD_NS.equals(node.getNamespaceURI()) && MARKERS.contains(node.getLocalName());
    }

    private static boolean isWord(Node node, String name) {
        return node != null && WORD_NS.equals(node.getNamespaceURI()) && name.equals(node.getLocalName());
    }

    private static boolean isMath(Node node, String name) {
        return node != null && MATH_NS.equals(node.getNamespaceURI()) && name.equals(node.getLocalName());
    }
}
