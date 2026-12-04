package com.example.demo.cvn.extractor;

import com.example.demo.cvn.model.CvnExtractionResult;
import com.example.demo.cvn.model.ExtractionSource;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSObject;
import org.apache.pdfbox.cos.COSObjectKey;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Extracts embedded CVN-XML from FECYT PDF files (attachments, Associated Files, COS streams, Info, or XMP) or accepts direct XML.
 */
@Component
public class CvnXmlExtractor {

    public CvnExtractionResult extract(byte[] content, String filename) {
        if (content == null || content.length == 0) {
            return new CvnExtractionResult(ExtractionSource.NOT_FOUND, null, List.of("Empty file"));
        }
        String trimmedStart = new String(content, 0, Math.min(content.length, 512), StandardCharsets.UTF_8)
                .replace("\uFEFF", "")
                .stripLeading();
        if (looksLikeXml(trimmedStart) || (filename != null && filename.toLowerCase(Locale.ROOT).endsWith(".xml"))) {
            return new CvnExtractionResult(ExtractionSource.DIRECT_XML, new String(content, StandardCharsets.UTF_8), List.of("Direct XML"));
        }

        List<String> diagnostics = new ArrayList<>();
        try (PDDocument document = Loader.loadPDF(content)) {
            String fromEmbedded = extractFromEmbeddedFiles(document, diagnostics);
            if (fromEmbedded != null) {
                return new CvnExtractionResult(ExtractionSource.EMBEDDED_FILE, fromEmbedded, diagnostics);
            }

            String fromAf = extractFromAssociatedFiles(document, diagnostics);
            if (fromAf != null) {
                return new CvnExtractionResult(ExtractionSource.EMBEDDED_FILE, fromAf, diagnostics);
            }

            String fromAnnotations = extractFromPageAnnotations(document, diagnostics);
            if (fromAnnotations != null) {
                return new CvnExtractionResult(ExtractionSource.EMBEDDED_FILE, fromAnnotations, diagnostics);
            }

            String fromXmp = extractFromXmp(document, diagnostics);
            if (fromXmp != null) {
                return new CvnExtractionResult(ExtractionSource.XMP_METADATA, fromXmp, diagnostics);
            }

            String fromDocInfo = extractFromDocumentInfo(document, diagnostics);
            if (fromDocInfo != null) {
                return new CvnExtractionResult(ExtractionSource.XMP_METADATA, fromDocInfo, diagnostics);
            }

            String fromCosStreams = extractFromCosStreams(document, diagnostics);
            if (fromCosStreams != null) {
                return new CvnExtractionResult(ExtractionSource.EMBEDDED_FILE, fromCosStreams, diagnostics);
            }

            addStructureDiagnostics(document, diagnostics);
            return new CvnExtractionResult(ExtractionSource.NOT_FOUND, null, diagnostics);
        } catch (Exception e) {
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

    private String extractFromAssociatedFiles(PDDocument document, List<String> diagnostics) throws IOException {
        COSBase afBase = document.getDocumentCatalog().getCOSObject().getDictionaryObject(COSName.getPDFName("AF"));
        if (afBase instanceof COSArray afArray) {
            diagnostics.add("Catalog /AF entries: " + afArray.size());
            for (int i = 0; i < afArray.size(); i++) {
                COSBase item = afArray.getObject(i);
                if (item instanceof COSDictionary dict) {
                    PDComplexFileSpecification spec = new PDComplexFileSpecification(dict);
                    String xml = readEmbeddedSpec(spec, spec.getFilename());
                    if (xml != null) {
                        return xml;
                    }
                }
            }
        }
        return null;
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

    private String extractFromDocumentInfo(PDDocument document, List<String> diagnostics) {
        PDDocumentInformation info = document.getDocumentInformation();
        if (info == null) {
            return null;
        }
        for (String key : info.getMetadataKeys()) {
            String val = info.getCustomMetadataValue(key);
            if (val == null) {
                COSBase rawBase = info.getCOSObject().getDictionaryObject(COSName.getPDFName(key));
                if (rawBase instanceof COSStream stream) {
                    try (InputStream is = stream.createInputStream()) {
                        val = new String(is.readAllBytes(), StandardCharsets.UTF_8);
                    } catch (Exception ignored) {
                    }
                }
            }
            if (val == null || val.isBlank()) {
                continue;
            }
            String decoded = tryDecodeCvnXml(val, "CVN-XML".equalsIgnoreCase(key));
            if (decoded != null) {
                diagnostics.add("DocumentInfo key matched: " + key);
                return decoded;
            }
            if ("CVN-XML".equalsIgnoreCase(key)) {
                String preview = val.substring(0, Math.min(val.length(), 80)).replaceAll("[\\r\\n]+", " ");
                diagnostics.add("DocumentInfo CVN-XML raw len=" + val.length() + ", preview=" + preview);
            }
        }
        return null;
    }

    private String tryDecodeCvnXml(String raw, boolean isExplicitCvnKey) {
        String trimmed = raw.replace("\uFEFF", "").stripLeading();
        if (isExplicitCvnKey && trimmed.startsWith("<")) {
            return trimmed;
        }
        if (looksLikeCvnXml(trimmed)) {
            return trimmed;
        }
        if (trimmed.contains("%3C") || trimmed.contains("%3c")) {
            try {
                String urlDecoded = URLDecoder.decode(trimmed, StandardCharsets.UTF_8).stripLeading();
                if ((isExplicitCvnKey && urlDecoded.startsWith("<")) || looksLikeCvnXml(urlDecoded)) {
                    return urlDecoded;
                }
            } catch (Exception ignored) {
            }
        }
        try {
            byte[] b64 = Base64.getMimeDecoder().decode(trimmed);
            String maybeXml = decompressIfNeeded(b64);
            if (maybeXml != null) {
                String s = maybeXml.replace("\uFEFF", "").stripLeading();
                if ((isExplicitCvnKey && s.startsWith("<")) || looksLikeCvnXml(s)) {
                    return s;
                }
            }
        } catch (IllegalArgumentException ignored) {
        }
        return null;
    }

    private String decompressIfNeeded(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0x50 && (bytes[1] & 0xFF) == 0x4B) {
            try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(bytes))) {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    if (!entry.isDirectory() && (entry.getName().toLowerCase(Locale.ROOT).endsWith(".xml") || bytes.length > 0)) {
                        String content = new String(zis.readAllBytes(), StandardCharsets.UTF_8);
                        if (entry.getName().toLowerCase(Locale.ROOT).endsWith(".xml") || content.stripLeading().startsWith("<")) {
                            return content;
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0x1F && (bytes[1] & 0xFF) == 0x8B) {
            try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
                return new String(gz.readAllBytes(), StandardCharsets.UTF_8);
            } catch (Exception ignored) {
            }
        }
        if ((bytes[0] & 0xFF) == 0x78) {
            try (InflaterInputStream inf = new InflaterInputStream(new ByteArrayInputStream(bytes))) {
                return new String(inf.readAllBytes(), StandardCharsets.UTF_8);
            } catch (Exception ignored) {
            }
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private String extractFromCosStreams(PDDocument document, List<String> diagnostics) {
        int streamCount = 0;
        for (COSObjectKey key : document.getDocument().getXrefTable().keySet()) {
            COSObject obj = document.getDocument().getObjectFromPool(key);
            COSBase base = obj != null ? obj.getObject() : null;
            if (base instanceof COSStream stream) {
                streamCount++;
                String found = readXmlFromStream(stream, diagnostics);
                if (found != null) {
                    return found;
                }
            }
        }
        String directFromCatalog = scanDictionaryForStreams(document.getDocumentCatalog().getCOSObject(), new java.util.HashSet<>(), diagnostics);
        if (directFromCatalog != null) {
            return directFromCatalog;
        }
        diagnostics.add("Scanned COSStreams: " + streamCount);
        return null;
    }

    private String scanDictionaryForStreams(COSBase base, java.util.Set<COSBase> visited, List<String> diagnostics) {
        if (base == null || !visited.add(base)) {
            return null;
        }
        if (base instanceof COSObject obj) {
            return scanDictionaryForStreams(obj.getObject(), visited, diagnostics);
        }
        if (base instanceof COSStream stream) {
            return readXmlFromStream(stream, diagnostics);
        }
        if (base instanceof COSDictionary dict) {
            for (COSBase val : dict.getValues()) {
                String found = scanDictionaryForStreams(val, visited, diagnostics);
                if (found != null) {
                    return found;
                }
            }
        }
        if (base instanceof COSArray arr) {
            for (int i = 0; i < arr.size(); i++) {
                String found = scanDictionaryForStreams(arr.get(i), visited, diagnostics);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private String readXmlFromStream(COSStream stream, List<String> diagnostics) {
        COSName subtype = stream.getCOSName(COSName.SUBTYPE);
        if (COSName.IMAGE.equals(subtype)) {
            return null;
        }
        try (InputStream is = stream.createInputStream()) {
            byte[] bytes = is.readAllBytes();
            if (bytes.length < 30) {
                return null;
            }
            String text = new String(bytes, StandardCharsets.UTF_8).replace("\uFEFF", "").stripLeading();
            if (looksLikeCvnXml(text)) {
                diagnostics.add("COSStream matched (len=" + bytes.length + ")");
                return text;
            }
        } catch (Exception ignored) {
            // Skip unreadable/corrupt stream
        }
        return null;
    }

    private void addStructureDiagnostics(PDDocument document, List<String> diagnostics) {
        String catalogKeys = document.getDocumentCatalog().getCOSObject().keySet().stream()
                .map(COSName::getName)
                .collect(Collectors.joining(", "));
        diagnostics.add("Catalog keys: " + catalogKeys);
        if (document.getDocumentInformation() != null) {
            diagnostics.add("DocumentInfo keys: " + String.join(", ", document.getDocumentInformation().getMetadataKeys()));
        }
    }

    private static boolean looksLikeXml(String s) {
        return s.startsWith("<?xml") || s.startsWith("<cvn:") || s.startsWith("<CVN") || s.startsWith("<Cvn");
    }

    private static boolean looksLikeCvnXml(String s) {
        String trimmed = s.stripLeading();
        return trimmed.contains("<CVN") || trimmed.contains("<cvn:") || trimmed.contains("<CvnRootBean") || trimmed.contains("<cvn:CvnRootBean");
    }
}
