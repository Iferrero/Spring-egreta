package com.example.demo.cvn.parser;

import com.example.demo.cvn.model.CvnItem;
import com.example.demo.cvn.model.CvnProfile;
import com.example.demo.cvn.model.ParsedCvn;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * XXE-safe parser for FECYT CVN-XML documents.
 */
@Component
public class CvnXmlParser {

    private static final Pattern YEAR_PATTERN = Pattern.compile("(19|20)\\d{2}");
    private static final Pattern DOI_PATTERN = Pattern.compile("10\\.\\d{4,9}/[-._;()/:A-Za-z0-9]+");

    private static final Map<String, String> SECTION_NAMES = Map.ofEntries(
            Map.entry("010.", "Situación profesional"),
            Map.entry("020.", "Formación académica"),
            Map.entry("030.", "Actividad docente"),
            Map.entry("050.010.", "Grupos de investigación"),
            Map.entry("050.020.", "Proyectos I+D+i"),
            Map.entry("050.030.", "Contratos y convenios"),
            Map.entry("060.010.010", "Publicaciones científicas"),
            Map.entry("060.010.020", "Trabajos en congresos"),
            Map.entry("060.010.030", "Trabajos en jornadas y seminarios"),
            Map.entry("060.020.", "Gestión de I+D+i y comités"),
            Map.entry("060.030.010", "Premios y distinciones"),
            Map.entry("060.030.020", "Sociedades científicas"),
            Map.entry("060.030.030", "Ayudas y becas obtenidas"),
            Map.entry("060.030.040", "Estancias en centros")
    );

    public ParsedCvn parse(String xmlContent) {
        if (xmlContent == null || xmlContent.isBlank()) {
            throw new CvnParseException("CVN-XML content is empty");
        }
        try {
            Document doc = buildSecureDocument(xmlContent);
            Element root = doc.getDocumentElement();
            CvnProfile profile = parseProfile(root);
            List<CvnItem> items = parseItems(root);
            return new ParsedCvn(profile, items);
        } catch (CvnParseException e) {
            throw e;
        } catch (Exception e) {
            throw new CvnParseException("Failed to parse CVN-XML: " + e.getMessage(), e);
        }
    }

    private Document buildSecureDocument(String xmlContent) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        return factory.newDocumentBuilder().parse(new InputSource(new StringReader(xmlContent)));
    }

    private CvnProfile parseProfile(Element root) {
        StringBuilder lastName = new StringBuilder();
        String firstName = "";
        String orcid = "";
        String affiliation = "";
        String role = "";

        NodeList allNodes = root.getElementsByTagName("*");
        for (int i = 0; i < allNodes.getLength(); i++) {
            Element el = (Element) allNodes.item(i);
            String code = extractFieldCode(el);
            String value = extractFieldValue(el);
            if (code.isBlank() || value.isBlank()) {
                continue;
            }
            switch (code) {
                case "000.010.000.010" -> {
                    if (!lastName.isEmpty()) lastName.append(" ");
                    lastName.append(value);
                }
                case "000.010.000.020" -> firstName = value;
                case "000.010.000.130", "000.010.000.260" -> {
                    if (orcid.isBlank() && value.matches("\\d{4}-\\d{4}-\\d{4}-\\d{3}[\\dX]")) {
                        orcid = value;
                    }
                }
                case "010.010.000.020" -> { if (affiliation.isBlank()) affiliation = value; }
                case "010.010.000.050" -> { if (role.isBlank()) role = value; }
                default -> { }
            }
        }

        String fullName = (firstName + " " + lastName).trim();
        String ln = lastName.toString().trim();
        return new CvnProfile(
                fullName.isBlank() ? null : fullName,
                firstName.isBlank() ? null : firstName,
                ln.isBlank() ? null : ln,
                orcid.isBlank() ? null : orcid,
                affiliation.isBlank() ? null : affiliation,
                role.isBlank() ? null : role,
                null
        );
    }

    private List<CvnItem> parseItems(Element root) {
        List<CvnItem> items = new ArrayList<>();
        NodeList nodes = root.getElementsByTagName("*");
        int seq = 1;
        for (int i = 0; i < nodes.getLength(); i++) {
            Element el = (Element) nodes.item(i);
            String local = localName(el);
            if (("CvnItemBean".equals(local) || "CvnItem".equals(local)) && !hasItemAncestor(el)) {
                CvnItem item = toCvnItem(el, seq++);
                if (item != null) {
                    items.add(item);
                }
            }
        }
        return items;
    }

    private boolean hasItemAncestor(Element el) {
        Node parent = el.getParentNode();
        while (parent instanceof Element pe) {
            String local = localName(pe);
            if ("CvnItemBean".equals(local) || "CvnItem".equals(local)) {
                return true;
            }
            parent = pe.getParentNode();
        }
        return false;
    }

    private CvnItem toCvnItem(Element itemEl, int seq) {
        String sectionCode = directChildText(itemEl, "Code");
        if (sectionCode.isBlank()) {
            sectionCode = extractNestedCvnPk(itemEl);
        }
        Map<String, String> rawFields = new LinkedHashMap<>();
        List<String> authors = new ArrayList<>();
        Map<String, String> identifiers = new LinkedHashMap<>();

        String title = null;
        boolean titleFromNameTag = false;
        String date = null;
        String organization = null;
        String funder = null;
        String role = null;
        String amount = null;
        boolean isPublicationSection = sectionCode.startsWith("060.010.010")
                || sectionCode.startsWith("060.010.020")
                || sectionCode.startsWith("030.070");

        NodeList descendants = itemEl.getElementsByTagName("*");
        for (int i = 0; i < descendants.getLength(); i++) {
            Element child = (Element) descendants.item(i);
            if (isInsideNestedItem(child, itemEl)) {
                continue;
            }
            String local = localName(child);
            if ("CvnAuthorBean".equals(local) || "Author".equals(local)) {
                String authorName = extractAuthorName(child);
                if (!authorName.isBlank()) {
                    authors.add(authorName);
                }
                continue;
            }

            String code = extractFieldCode(child);
            String value = extractFieldValue(child);
            if (code.isBlank() && value.isBlank()) {
                continue;
            }
            if (!code.isBlank() && !value.isBlank()) {
                rawFields.put(code, value);
            }
            if (value.isBlank()) {
                continue;
            }

            String lowerCode = code.toLowerCase(Locale.ROOT);
            boolean isClassificationTag = "Type".equals(local) || "Subtype".equals(local)
                    || "Category".equals(local) || "Others".equals(local);
            if ("Name".equals(local) && !titleFromNameTag && !value.matches("\\d{1,4}")) {
                title = value;
                titleFromNameTag = true;
            } else if (title == null && !isClassificationTag && !value.matches("\\d{1,4}")
                    && (lowerCode.endsWith(".010") || (lowerCode.endsWith(".020") && !lowerCode.startsWith("010.")))) {
                title = value;
            }
            if (date == null && (local.contains("Date") || local.contains("Year"))) {
                date = value;
            }
            Matcher doiMatcher = DOI_PATTERN.matcher(value);
            if (doiMatcher.find()) {
                identifiers.putIfAbsent("doi", doiMatcher.group());
            } else if (value.contains("hdl.handle.net/")) {
                identifiers.putIfAbsent("handle", value);
            } else if (value.startsWith("http://") || value.startsWith("https://")) {
                identifiers.putIfAbsent("url", value);
            } else if (lowerCode.endsWith(".090") && sectionCode.startsWith("050.")) {
                identifiers.putIfAbsent("projectCode", value);
            } else if (isPublicationSection && lowerCode.endsWith(".200") && !value.matches("\\d{3}")) {
                identifiers.putIfAbsent("isbn", value);
            } else if (isPublicationSection && lowerCode.endsWith(".190") && !value.matches("\\d{3}")) {
                identifiers.putIfAbsent("issn", value);
            }
            if (organization == null && (lowerCode.endsWith(".040") || lowerCode.endsWith(".050") || lowerCode.endsWith(".100"))) {
                organization = value;
            }
            if (funder == null && lowerCode.endsWith(".070")) {
                funder = value;
            }
            if (role == null && lowerCode.endsWith(".080")) {
                role = value;
            }
            if (amount == null && local.contains("Double")) {
                amount = value;
            }
        }

        if (title == null) {
            title = rawFields.values().stream()
                    .filter(v -> !v.matches("\\d{1,4}"))
                    .findFirst()
                    .orElse(rawFields.values().stream().findFirst().orElse(null));
        }
        if (title == null && rawFields.isEmpty()) {
            return null;
        }

        Integer year = extractYear(date);
        String sectionName = resolveSectionName(sectionCode);

        return new CvnItem(
                "cvn-" + seq,
                sectionCode,
                sectionName,
                title,
                List.copyOf(authors),
                date,
                year,
                Map.copyOf(identifiers),
                organization,
                funder,
                role,
                amount,
                Map.copyOf(rawFields)
        );
    }

    private String extractFieldCode(Element el) {
        String codeAttr = el.getAttribute("code");
        if (codeAttr != null && !codeAttr.isBlank()) {
            return codeAttr.trim();
        }
        return directChildText(el, "Code");
    }

    private String extractFieldValue(Element el) {
        String itemVal = directChildText(el, "Item");
        if (!itemVal.isBlank()) {
            return itemVal;
        }
        return directChildText(el, "Value");
    }

    private String extractNestedCvnPk(Element itemEl) {
        NodeList nodes = itemEl.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            if (nodes.item(i) instanceof Element el && "CVNPK".equals(localName(el))) {
                String val = directChildText(el, "Item");
                if (!val.isBlank()) {
                    return val;
                }
            }
        }
        return "";
    }

    private boolean isInsideNestedItem(Element child, Element rootItem) {
        Node parent = child.getParentNode();
        while (parent instanceof Element pe && pe != rootItem) {
            String local = localName(pe);
            if ("CvnItemBean".equals(local) || "CvnItem".equals(local)) {
                return true;
            }
            parent = pe.getParentNode();
        }
        return false;
    }

    private String extractAuthorName(Element authorEl) {
        String given = "";
        String firstSurname = "";
        String secondSurname = "";
        NodeList kids = authorEl.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            if (kids.item(i) instanceof Element e) {
                String name = localName(e);
                String text = e.getTextContent().trim();
                if ("GivenName".equals(name)) given = text;
                else if ("FirstFamilyName".equals(name)) firstSurname = text;
                else if ("SecondFamilyName".equals(name)) secondSurname = text;
            }
        }
        return (given + " " + firstSurname + " " + secondSurname).trim().replaceAll("\\s+", " ");
    }

    private String directChildText(Element parent, String targetLocalName) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node n = children.item(i);
            if (n instanceof Element el && targetLocalName.equals(localName(el))) {
                return el.getTextContent() == null ? "" : el.getTextContent().trim();
            }
        }
        return "";
    }

    private String localName(Element el) {
        return el.getLocalName() != null ? el.getLocalName() : el.getTagName();
    }

    private Integer extractYear(String date) {
        if (date == null || date.isBlank()) {
            return null;
        }
        Matcher m = YEAR_PATTERN.matcher(date);
        return m.find() ? Integer.parseInt(m.group()) : null;
    }

    private String resolveSectionName(String code) {
        return CvnCodeDictionary.sectionName(code);
    }
}
