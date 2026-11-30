package com.example.docxmath.word;

import com.example.docxmath.MathmlContent;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;

import org.xml.sax.InputSource;

public final class BasicMathmlNormalizer implements MathmlNormalizer {
    private static final String MATHML_NS = "http://www.w3.org/1998/Math/MathML";
    private static final char KNOWN_PRIVATE_USE_GLYPH_ARTIFACT = '\uEF0A';

    @Override
    public String normalize(String rawMathml) {
        if (rawMathml == null) {
            return null;
        }
        String trimmed = rawMathml.trim();
        if (!MathmlContent.hasFormula(trimmed)) {
            return null;
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            Document document = factory.newDocumentBuilder().parse(new InputSource(new StringReader(trimmed)));
            normalizeElementNamespaces(document, document.getDocumentElement());
            sanitizeKnownGlyphArtifacts(document);
            attachLeadingScriptPairToOnlyTextToken(document);
            TransformerFactory transformerFactory = TransformerFactory.newInstance();
            transformerFactory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            Transformer transformer = transformerFactory.newTransformer();
            transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");
            transformer.setOutputProperty(OutputKeys.INDENT, "no");
            StringWriter out = new StringWriter();
            transformer.transform(new DOMSource(document), new StreamResult(out));
            return out.toString().trim();
        } catch (Exception ex) {
            return null;
        }
    }

    private static void normalizeElementNamespaces(Document document, Element element) {
        if (element.getNamespaceURI() == null) {
            element = (Element) document.renameNode(element, MATHML_NS, element.getNodeName());
        }
        if ("annotation".equals(element.getLocalName()) || "annotation-xml".equals(element.getLocalName())) {
            return;
        }
        for (Node child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element e) normalizeElementNamespaces(document, e);
        }
    }

    // MathType's sub/superscript template has no base slot of its own: it scripts the item in
    // front of it. When the template opens the equation the decoder finds nothing there and emits
    // <msubsup><mrow/>sub sup</msubsup>, which draws as scripts in front of what follows (the
    // usual way to key a nuclide, TeX "_{94}^{238}\mathrm{Pu}"). A base is supplied only when it
    // cannot be anything else: the equation is exactly that script pair and one text token of
    // letters. The result is the decoder's own form for MathType's explicit prescript template,
    // <mmultiscripts>base<mprescripts/>sub sup</mmultiscripts>.
    //
    // Everything else keeps its empty base, which the OMML script-base check refuses: a token in
    // front, more than one token after, fused punctuation ("Ra,"), split or non-text tokens, one
    // script only, non-numeric scripts, a base that is not the bare empty row, and attributes on
    // any of the three elements. No base is picked out of a longer formula.
    private static void attachLeadingScriptPairToOnlyTextToken(Document document) {
        Element math = document.getDocumentElement();
        if (!isMathml(math, "math")) return;
        List<Element> parts = elementChildrenWithoutText(math);
        if (parts == null || parts.size() != 2) return;
        Element scripts = parts.get(0);
        Element token = parts.get(1);
        if (!isMathml(scripts, "msubsup") || hasAttributes(scripts)) return;
        List<Element> arguments = elementChildrenWithoutText(scripts);
        if (arguments == null || arguments.size() != 3) return;
        Element base = arguments.get(0);
        if (!isMathml(base, "mrow") || hasAttributes(base) || base.getFirstChild() != null) return;
        for (Element script : arguments.subList(1, 3)) {
            if (!isMathml(script, "mn") || hasAttributes(script) || !tokenText(script).matches("[0-9]+")) return;
        }
        if (!isMathml(token, "mtext") || hasAttributes(token)) return;
        String text = tokenText(token);
        if (text.isEmpty() || !text.codePoints().allMatch(Character::isLetter)) return;

        Element prescript = document.createElementNS(MATHML_NS, "mmultiscripts");
        math.replaceChild(prescript, scripts);
        prescript.appendChild(token);
        prescript.appendChild(document.createElementNS(MATHML_NS, "mprescripts"));
        prescript.appendChild(arguments.get(1));
        prescript.appendChild(arguments.get(2));
    }

    private static boolean isMathml(Element element, String localName) {
        return MATHML_NS.equals(element.getNamespaceURI()) && localName.equals(element.getLocalName());
    }

    // Namespace declarations are not attributes of the formula.
    private static boolean hasAttributes(Element element) {
        var attributes = element.getAttributes();
        for (int i = 0; i < attributes.getLength(); i++) {
            if (!XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(attributes.item(i).getNamespaceURI())) return true;
        }
        return false;
    }

    // Element children, or null when the element also holds text or other content of its own.
    private static List<Element> elementChildrenWithoutText(Element element) {
        List<Element> children = new ArrayList<>();
        for (Node child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element e) children.add(e);
            else if (child.getNodeType() != Node.TEXT_NODE || !child.getNodeValue().isBlank()) return null;
        }
        return children;
    }

    // The text of a token element, or "" when it holds anything besides text.
    private static String tokenText(Element token) {
        StringBuilder text = new StringBuilder();
        for (Node child = token.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child.getNodeType() != Node.TEXT_NODE) return "";
            text.append(child.getNodeValue());
        }
        return text.toString();
    }

    private static void sanitizeKnownGlyphArtifacts(Document document) {
        if (document == null) {
            return;
        }
        sanitizeNodeText(document.getDocumentElement());
    }

    private static void sanitizeNodeText(Node node) {
        if (node == null) {
            return;
        }
        if (node.getNodeType() == Node.TEXT_NODE) {
            String value = node.getNodeValue();
            String sanitized = stripKnownGlyphArtifacts(value);
            if (!sanitized.equals(value)) {
                node.setNodeValue(sanitized);
            }
            return;
        }
        NodeList children = node.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            sanitizeNodeText(children.item(i));
        }
    }

    private static String stripKnownGlyphArtifacts(String text) {
        if (text == null || text.indexOf(KNOWN_PRIVATE_USE_GLYPH_ARTIFACT) < 0) {
            return text;
        }
        return text.replace(String.valueOf(KNOWN_PRIVATE_USE_GLYPH_ARTIFACT), "");
    }
}
