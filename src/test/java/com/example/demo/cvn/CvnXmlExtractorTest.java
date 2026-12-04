package com.example.demo.cvn;

import com.example.demo.cvn.extractor.CvnXmlExtractor;
import com.example.demo.cvn.model.CvnExtractionResult;
import com.example.demo.cvn.model.ExtractionSource;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentNameDictionary;
import org.apache.pdfbox.pdmodel.PDEmbeddedFilesNameTreeNode;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDMetadata;
import org.apache.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification;
import org.apache.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CvnXmlExtractorTest {

    private final CvnXmlExtractor extractor = new CvnXmlExtractor();

    @Test
    void extractsDirectXml() {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><cvn:CVN xmlns:cvn=\"http://codes.fecyt.es/cvn\"/>";
        CvnExtractionResult res = extractor.extract(xml.getBytes(StandardCharsets.UTF_8), "cvn.xml");
        assertThat(res.source()).isEqualTo(ExtractionSource.DIRECT_XML);
        assertThat(res.xmlContent()).contains("<cvn:CVN");
    }

    @Test
    void extractsFromPdfEmbeddedFiles() throws Exception {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><CVN><Item/></CVN>";
        byte[] pdfBytes = createPdfWithEmbeddedXml("cvn.xml", xml);
        CvnExtractionResult res = extractor.extract(pdfBytes, "cvn.pdf");
        assertThat(res.source()).isEqualTo(ExtractionSource.EMBEDDED_FILE);
        assertThat(res.xmlContent()).contains("<CVN><Item/></CVN>");
    }

    @Test
    void extractsFromPdfXmpMetadata() throws Exception {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><CVN><Meta/></CVN>";
        byte[] pdfBytes = createPdfWithXmp(xml);
        CvnExtractionResult res = extractor.extract(pdfBytes, "cvn.pdf");
        assertThat(res.source()).isEqualTo(ExtractionSource.XMP_METADATA);
        assertThat(res.xmlContent()).contains("<Meta/>");
    }

    @Test
    void returnsNotFoundWithDiagnosticsForPlainPdf() throws Exception {
        byte[] pdfBytes;
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            doc.addPage(new PDPage());
            doc.save(out);
            pdfBytes = out.toByteArray();
        }
        CvnExtractionResult res = extractor.extract(pdfBytes, "plain.pdf");
        assertThat(res.source()).isEqualTo(ExtractionSource.NOT_FOUND);
        assertThat(res.xmlContent()).isNull();
        assertThat(res.diagnostics()).isNotEmpty();
    }

    @Test
    void extractsFromDocumentInformationCustomKey() throws Exception {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><cvn:CVN xmlns:cvn=\"http://codes.fecyt.es/cvn\"><cvn:CvnRootBean/></cvn:CVN>";
        byte[] pdfBytes;
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            doc.addPage(new PDPage());
            doc.getDocumentInformation().setCustomMetadataValue("CVN", xml);
            doc.save(out);
            pdfBytes = out.toByteArray();
        }
        CvnExtractionResult res = extractor.extract(pdfBytes, "info.pdf");
        assertThat(res.source()).isEqualTo(ExtractionSource.XMP_METADATA);
        assertThat(res.xmlContent()).contains("<cvn:CvnRootBean/>");
    }

    @Test
    void extractsFromCustomCatalogCosStream() throws Exception {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><cvn:CVN xmlns:cvn=\"http://codes.fecyt.es/cvn\"><cvn:CvnRootBean/></cvn:CVN>";
        byte[] pdfBytes;
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            doc.addPage(new PDPage());
            org.apache.pdfbox.cos.COSStream stream = new org.apache.pdfbox.cos.COSStream();
            try (var os = stream.createOutputStream()) {
                os.write(xml.getBytes(StandardCharsets.UTF_8));
            }
            doc.getDocumentCatalog().getCOSObject().setItem("CVN", stream);
            doc.save(out);
            pdfBytes = out.toByteArray();
        }
        CvnExtractionResult res = extractor.extract(pdfBytes, "stream.pdf");
        assertThat(res.source()).isEqualTo(ExtractionSource.EMBEDDED_FILE);
        assertThat(res.xmlContent()).contains("<cvn:CvnRootBean/>");
    }

    @Test
    void extractsBase64AndGzippedCvnXmlFromDocumentInfo() throws Exception {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><ns2:CvnRoot xmlns:ns2=\"http://codes.fecyt.es/cvn\"><item/></ns2:CvnRoot>";
        String b64Plain = java.util.Base64.getEncoder().encodeToString(xml.getBytes(StandardCharsets.UTF_8));
        byte[] pdfPlain = createPdfWithInfoKey("CVN-XML", b64Plain);
        CvnExtractionResult resPlain = extractor.extract(pdfPlain, "b64.pdf");
        assertThat(resPlain.source()).isEqualTo(ExtractionSource.XMP_METADATA);
        assertThat(resPlain.xmlContent()).contains("<ns2:CvnRoot");

        ByteArrayOutputStream gzOut = new ByteArrayOutputStream();
        try (var gz = new java.util.zip.GZIPOutputStream(gzOut)) {
            gz.write(xml.getBytes(StandardCharsets.UTF_8));
        }
        String b64Gz = java.util.Base64.getEncoder().encodeToString(gzOut.toByteArray());
        byte[] pdfGz = createPdfWithInfoKey("CVN-XML", b64Gz);
        CvnExtractionResult resGz = extractor.extract(pdfGz, "gz.pdf");
        assertThat(resGz.source()).isEqualTo(ExtractionSource.XMP_METADATA);
        assertThat(resGz.xmlContent()).contains("<ns2:CvnRoot");

        ByteArrayOutputStream zipOut = new ByteArrayOutputStream();
        try (var zos = new java.util.zip.ZipOutputStream(zipOut)) {
            zos.putNextEntry(new java.util.zip.ZipEntry("cv.xml"));
            zos.write(xml.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        String b64Zip = java.util.Base64.getEncoder().encodeToString(zipOut.toByteArray());
        byte[] pdfZip = createPdfWithInfoKey("CVN-XML", b64Zip);
        CvnExtractionResult resZip = extractor.extract(pdfZip, "zip.pdf");
        assertThat(resZip.source()).isEqualTo(ExtractionSource.XMP_METADATA);
        assertThat(resZip.xmlContent()).contains("<ns2:CvnRoot");
    }

    private byte[] createPdfWithInfoKey(String key, String value) throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            doc.addPage(new PDPage());
            doc.getDocumentInformation().setCustomMetadataValue(key, value);
            doc.save(out);
            return out.toByteArray();
        }
    }

    private byte[] createPdfWithEmbeddedXml(String name, String xml) throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            doc.addPage(new PDPage());
            PDEmbeddedFile ef = new PDEmbeddedFile(doc, new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
            ef.setSubtype("application/xml");
            PDComplexFileSpecification fs = new PDComplexFileSpecification();
            fs.setFile(name);
            fs.setEmbeddedFile(ef);

            PDEmbeddedFilesNameTreeNode efTree = new PDEmbeddedFilesNameTreeNode();
            efTree.setNames(Map.of(name, fs));
            PDDocumentNameDictionary names = new PDDocumentNameDictionary(doc.getDocumentCatalog());
            names.setEmbeddedFiles(efTree);
            doc.getDocumentCatalog().setNames(names);
            doc.save(out);
            return out.toByteArray();
        }
    }

    private byte[] createPdfWithXmp(String xml) throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            doc.addPage(new PDPage());
            PDMetadata meta = new PDMetadata(doc, new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
            doc.getDocumentCatalog().setMetadata(meta);
            doc.save(out);
            return out.toByteArray();
        }
    }
}
