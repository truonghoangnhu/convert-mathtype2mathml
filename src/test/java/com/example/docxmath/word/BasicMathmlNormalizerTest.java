package com.example.docxmath.word;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class BasicMathmlNormalizerTest {
    private static final String MML = "http://www.w3.org/1998/Math/MathML";

    private static Element normalize(String mathml) throws Exception {
        String normalized = new BasicMathmlNormalizer().normalize(mathml);
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(new InputSource(new StringReader(normalized))).getDocumentElement();
    }

    // Element tree as name(children) with token text, e.g. msup(mn'2',mn'3').
    private static String shape(Node node) {
        var children = new ArrayList<String>();
        var text = new StringBuilder();
        for (Node c = node.getFirstChild(); c != null; c = c.getNextSibling()) {
            if (c instanceof Element e) children.add(shape(e));
            else if (c.getNodeType() == Node.TEXT_NODE) text.append(c.getNodeValue().strip());
        }
        String name = MML.equals(node.getNamespaceURI()) ? node.getLocalName() : "{" + node.getNamespaceURI() + "}" + node.getLocalName();
        if (!children.isEmpty()) return name + "(" + String.join(",", children) + ")";
        return text.isEmpty() ? name : name + "'" + text + "'";
    }

    // Decoded source: a MathType sub/superscript template that opens the equation, with nothing
    // in front of it, followed by one upright text token (TeX input "_{94}^{238}\mathrm{Pu}").
    @Test
    void leadingScriptPairBeforeTheOnlyTextTokenBecomesItsPrescripts() throws Exception {
        for (String math : List.of("<math>", "<math xmlns=\"" + MML + "\">")) {
            Element root = normalize(math + "<msubsup xmlns:tr=\"http://transpect.io\"><mrow/><mn>94</mn><mn>238</mn></msubsup>"
                    + "<mtext xmlns:tr=\"http://transpect.io\">Pu</mtext></math>");
            assertEquals("math(mmultiscripts(mtext'Pu',mprescripts,mn'94',mn'238'))", shape(root), math);
        }
    }

    @Test
    void leavesEveryOtherEmptyBaseShapeForTheScriptBaseGuard() throws Exception {
        String script = "<msubsup><mrow/><mn>94</mn><mn>238</mn></msubsup>";
        for (String body : List.of(
                // Another token type, a token carrying punctuation, or more than one token after it.
                script + "<mi>Pu</mi>",
                script + "<mtext>Ra,</mtext>",
                script + "<mtext>Pu</mtext><mo>+</mo>",
                script + "<mi>P</mi><mi>u</mi>",
                script + "<mtext>H</mtext><msubsup><mo>+</mo><mn>1</mn><mn>3</mn></msubsup><mtext>H</mtext>",
                script,
                // A token in front could own the script instead.
                "<mn>2</mn>" + script + "<mtext>Pu</mtext>",
                // Not at the top level of the equation.
                "<mrow>" + script + "<mtext>Pu</mtext></mrow>",
                "<mfrac><mrow>" + script + "<mtext>Pu</mtext></mrow><mn>2</mn></mfrac>",
                // One script only, a different arity, or scripts that are not plain numbers.
                "<msup><mrow/><mn>131</mn></msup><mtext>I</mtext>",
                "<msub><mrow/><mn>53</mn></msub><mtext>I</mtext>",
                "<msubsup><mrow/><mn>94</mn></msubsup><mtext>Pu</mtext>",
                "<msubsup><mrow/><mn>43</mn><mrow><mn>99</mn><mi>m</mi></mrow></msubsup><mtext>Tc</mtext>",
                "<msubsup><mrow/><mi>Z</mi><mi>A</mi></msubsup><mtext>X</mtext>",
                "<msubsup><mrow/><mn>94</mn><mn>2,5</mn></msubsup><mtext>Pu</mtext>",
                // The base is not the decoder's bare empty row.
                "<msubsup><mrow><mi/></mrow><mn>94</mn><mn>238</mn></msubsup><mtext>Pu</mtext>",
                "<msubsup><mspace width=\"0.08em\"/><mn>94</mn><mn>238</mn></msubsup><mtext>Pu</mtext>",
                "<msubsup><mtext> </mtext><mn>94</mn><mn>238</mn></msubsup><mtext>Pu</mtext>",
                "<msubsup><mrow mathcolor=\"red\"/><mn>94</mn><mn>238</mn></msubsup><mtext>Pu</mtext>",
                // Attributes whose effect on a prescript is not established.
                "<msubsup subscriptshift=\"2pt\"><mrow/><mn>94</mn><mn>238</mn></msubsup><mtext>Pu</mtext>",
                "<msubsup><mrow/><mn mathvariant=\"bold\">94</mn><mn>238</mn></msubsup><mtext>Pu</mtext>",
                script + "<mtext mathvariant=\"italic\">Pu</mtext>",
                // Text directly in the equation, or a token that is not text only.
                script + "x<mtext>Pu</mtext>",
                script + "<mtext>P<mglyph alt=\"u\"/></mtext>",
                script + "<mtext> </mtext>")) {
            String source = "<math xmlns=\"" + MML + "\">" + body + "</math>";
            assertEquals(shape(parse(source)), shape(normalize(source)), body);
        }
    }

    @Test
    void foreignNamespaceMarkupIsNotReadAsMathml() throws Exception {
        String source = "<math xmlns=\"" + MML + "\" xmlns:x=\"urn:other\"><x:msubsup><mrow/><mn>94</mn><mn>238</mn></x:msubsup>"
                + "<mtext>Pu</mtext></math>";
        assertEquals(shape(parse(source)), shape(normalize(source)));
        String foreignBase = "<math xmlns=\"" + MML + "\" xmlns:x=\"urn:other\"><msubsup><mrow/><mn>94</mn><mn>238</mn></msubsup>"
                + "<x:mtext>Pu</x:mtext></math>";
        assertEquals(shape(parse(foreignBase)), shape(normalize(foreignBase)));
    }

    // Ordinary scripts that already have a base are never rewritten, whatever follows them.
    @Test
    void scriptsWithTheirOwnBaseAreUnchanged() throws Exception {
        for (String body : List.of(
                "<msup><mn>94</mn><mn>238</mn></msup><mtext>Pu</mtext>",
                "<msubsup><mi>x</mi><mn>1</mn><mn>2</mn></msubsup><mtext>cm</mtext>",
                "<msup><mi>a</mi><mn>2</mn></msup><mtext>m</mtext>",
                "<mmultiscripts><mtext>Co</mtext><mprescripts/><mn>27</mn><mn>60</mn></mmultiscripts>")) {
            String source = "<math xmlns=\"" + MML + "\">" + body + "</math>";
            assertEquals(shape(parse(source)), shape(normalize(source)), body);
        }
    }

    private static Element parse(String xml) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml))).getDocumentElement();
    }
}
