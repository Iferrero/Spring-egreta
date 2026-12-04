package com.example.demo.cvn.extractor;

import com.example.demo.cvn.model.CvnExtractionResult;
import com.example.demo.cvn.model.ExtractionSource;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentNameDictionary;
import org.apache.pdfbox.pdmodel.PDEmbeddedFilesNameTreeNode;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDMetadata;
import org.apache.pdfbox.pdmodel.common.PDNameTreeNode;
import org.apache.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification;
import org.apache.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile;
import org.apache.pdfbox.pdmodel.common.filespecification.PDFileSpecification;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationFileAttachment;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Extracts embedded CVN-XML from FECYT PDF files (attachments or XMP metadata) or accepts direct XML.
 */
@Component
public class CvnXmlExtractor {

    public CvnExtractionResult extract(byte[] content, String filename) {
        if (content == null || content.length == 0) {
            return new CvnExtractionResult(ExtractionSource.NOT_FOUND, null, List.of("Empty file"));
        }
        String trimmedStart = new String(content, 0, Math.min(content.length, 512), StandardCharsets.UTF_8).stripLeading();
        if (looksLikeXml(trimmedStart) || (filename != null && filename.toLowerCase(Locale.ROOT).endsWith(".xml"))) {
            return new CvnExtractionResult(ExtractionSource.DIRECT_XML, new String(content, StandardCharsets.UTF_8), List.of("Direct XML"));
        }

        List<String> diagnostics = new ArrayList<>();
        try (PDDocument document = Loader.loadPDF(content)) {
            String fromEmbedded = extractFromEmbeddedFiles(document, diagnostics);
            if (fromEmbedded != null) {
                return new CvnExtractionResult(ExtractionSource.EMBEDDED_FILE, fromEmbedded, diagnostics);
            }

            String fromAnnotations = extractFromPageAnnotations(document, diagnostics);
            if (fromAnnotations != null) {
                return new CvnExtractionResult(ExtractionSource.EMBEDDED_FILE, fromAnnotations, diagnostics);
            }

            String fromXmp = extractFromXmp(document, diagnostics);
            if (fromXmp != null) {
                return new CvnExtractionResult(ExtractionSource.XMP_METADATA, fromXmp, diagnostics);
            }

            if (diagnostics.isEmpty()) {
                diagnostics.add("No embedded files, file attachment annotations, or XMP metadata found in PDF");
            }
            return new CvnExtractionResult(ExtractionSource.NOT_FOUND, null, diagnostics);
        } catch (IOException e) {
            diagnostics.add("Failed to read PDF: " + e.getMessage());
            return new CvnExtractionResult(ExtractionSource.NOT_FOUND, null, diagnostics);
        }
    }

    private String extractFromEmbeddedFiles(PDDocument document, List<String> diagnostics) throws IOException {
        PDDocumentNameDictionary names = new PDDocumentNameDictionary(document.getDocumentCatalog());
        PDEmbeddedFilesNameTreeNode efTree = names.getEmbeddedFiles();
        if (efTree == null) {
            diagnostics.add("EmbeddedFiles name tree: absent");
            return null;
        }
        return searchNameTree(efTree, diagnostics);
    }

    private String searchNameTree(PDNameTreeNode<PDComplexFileSpecification> node, List<String> diagnostics) throws IOException {
        Map<String, PDComplexFileSpecification> map = node.getNames();
        if (map != null) {
            for (Map.Entry<String, PDComplexFileSpecification> entry : map.entrySet()) {
                String key = entry.getKey();
                diagnostics.add("EmbeddedFile: " + key);
                String xml = readEmbeddedSpec(entry.getValue(), key);
                if (xml != null) {
                    return xml;
                }
            }
        }
        List<PDNameTreeNode<PDComplexFileSpecification>> kids = node.getKids();
        if (kids != null) {
            for (PDNameTreeNode<PDComplexFileSpecification> kid : kids) {
                String xml = searchNameTree(kid, diagnostics);
                if (xml != null) {
                    return xml;
                }
            }
        }
        return null;
    }

    private String extractFromPageAnnotations(PDDocument document, List<String> diagnostics) throws IOException {
        for (PDPage page : document.getPages()) {
            for (PDAnnotation annotation : page.getAnnotations()) {
                if (annotation instanceof PDAnnotationFileAttachment attachment) {
                    PDFileSpecification spec = attachment.getFile();
                    if (spec instanceof PDComplexFileSpecification complexSpec) {
                        String name = complexSpec.getFilename();
                        diagnostics.add("FileAttachment annotation: " + name);
                        String xml = readEmbeddedSpec(complexSpec, name);
                        if (xml != null) {
                            return xml;
                        }
                    }
                }
            }
        }
        return null;
    }

    private String readEmbeddedSpec(PDComplexFileSpecification spec, String name) throws IOException {
        if (spec == null) {
            return null;
        }
        PDEmbeddedFile ef = spec.getEmbeddedFile();
        if (ef == null) {
            ef = spec.getEmbeddedFileUnicode();
        }
        if (ef == null) {
            return null;
        }
        try (InputStream is = ef.createInputStream()) {
            String text = new String(is.readAllBytes(), StandardCharsets.UTF_8);
            boolean xmlName = name != null && name.toLowerCase(Locale.ROOT).endsWith(".xml");
            if (xmlName || looksLikeXml(text.stripLeading())) {
                return text;
            }
        }
        return null;
    }

    private String extractFromXmp(PDDocument document, List<String> diagnostics) throws IOException {
        PDMetadata metadata = document.getDocumentCatalog().getMetadata();
        if (metadata == null) {
            diagnostics.add("Catalog XMP metadata: absent");
            return null;
        }
        try (InputStream is = metadata.exportXMPMetadata()) {
            String xmp = new String(is.readAllBytes(), StandardCharsets.UTF_8);
            diagnostics.add("Catalog XMP metadata length: " + xmp.length());
            if (looksLikeCvnXml(xmp)) {
                return xmp;
            }
        }
        return null;
    }

    private static boolean looksLikeXml(String s) {
        return s.startsWith("<?xml") || s.startsWith("<cvn:") || s.startsWith("<CVN") || s.startsWith("<Cvn");
    }

    private static boolean looksLikeCvnXml(String s) {
        String trimmed = s.stripLeading();
        return trimmed.contains("<CVN") || trimmed.contains("<cvn:") || trimmed.contains("codes.fecyt.es/cvn");
    }
}
