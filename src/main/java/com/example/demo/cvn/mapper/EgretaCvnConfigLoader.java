package com.example.demo.cvn.mapper;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Loads Pure/Egreta's official CvnMappingConfiguration XML to provide reverse CVN-to-Pure classification lookups.
 */
public final class EgretaCvnConfigLoader {

    private static final String DEFAULT_RESOURCE = "/cvn/egreta-cvn-mapping-configuration.xml";
    private static volatile EgretaCvnConfigLoader cachedInstance;

    private final List<String> prioritizedSections;
    private final Map<String, Map<String, List<String>>> tableCodeToUris;

    private EgretaCvnConfigLoader(List<String> prioritizedSections, Map<String, Map<String, List<String>>> tableCodeToUris) {
        this.prioritizedSections = Collections.unmodifiableList(prioritizedSections);
        this.tableCodeToUris = Collections.unmodifiableMap(tableCodeToUris);
    }

    public static EgretaCvnConfigLoader loadDefault() {
        EgretaCvnConfigLoader inst = cachedInstance;
        if (inst != null) {
            return inst;
        }
        try (InputStream is = EgretaCvnConfigLoader.class.getResourceAsStream(DEFAULT_RESOURCE)) {
            if (is == null) {
                return new EgretaCvnConfigLoader(List.of(), Map.of());
            }
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            Document doc = factory.newDocumentBuilder().parse(is);

            List<String> sections = new ArrayList<>();
            NodeList secNodes = doc.getElementsByTagName("section");
            for (int i = 0; i < secNodes.getLength(); i++) {
                String txt = secNodes.item(i).getTextContent();
                if (txt != null && !txt.isBlank()) {
                    sections.add(txt.trim());
                }
            }

            Map<String, Map<String, List<String>>> tables = new LinkedHashMap<>();
            NodeList tableNodes = doc.getElementsByTagName("table");
            for (int i = 0; i < tableNodes.getLength(); i++) {
                Element tableEl = (Element) tableNodes.item(i);
                String tableName = tableEl.getAttribute("name");
                Map<String, List<String>> codeMap = new LinkedHashMap<>();
                NodeList mappingNodes = tableEl.getElementsByTagName("mapping");
                for (int j = 0; j < mappingNodes.getLength(); j++) {
                    Element mEl = (Element) mappingNodes.item(j);
                    String code = textOfFirstChild(mEl, "code");
                    if (code.isBlank()) {
                        continue;
                    }
                    NodeList uriNodes = mEl.getElementsByTagName("uri");
                    for (int k = 0; k < uriNodes.getLength(); k++) {
                        String uri = uriNodes.item(k).getTextContent();
                        if (uri != null && !uri.isBlank()) {
                            codeMap.computeIfAbsent(code, c -> new ArrayList<>()).add(uri.trim());
                        }
                    }
                }
                if (!tableName.isBlank()) {
                    tables.put(tableName, codeMap);
                }
            }
            cachedInstance = new EgretaCvnConfigLoader(sections, tables);
            return cachedInstance;
        } catch (Exception e) {
            return new EgretaCvnConfigLoader(List.of(), Map.of());
        }
    }

    public List<String> reverseLookup(String tableName, String code) {
        if (tableName == null || code == null) {
            return List.of();
        }
        Map<String, List<String>> table = tableCodeToUris.get(tableName);
        if (table == null) {
            return List.of();
        }
        return table.getOrDefault(code.trim(), List.of());
    }

    public List<String> getPrioritizedSections() {
        return prioritizedSections;
    }

    private static String textOfFirstChild(Element parent, String tag) {
        NodeList nl = parent.getElementsByTagName(tag);
        if (nl.getLength() == 0) {
            return "";
        }
        String t = nl.item(0).getTextContent();
        return t == null ? "" : t.trim();
    }
}
