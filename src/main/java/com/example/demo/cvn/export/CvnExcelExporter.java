package com.example.demo.cvn.export;

import com.example.demo.cvn.model.CvnAnalyzedItem;
import com.example.demo.cvn.model.CvnProfile;
import com.example.demo.cvn.model.DuplicateCandidate;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Exports analyzed CVN items to an Excel (.xlsx) workbook with summary and detail sheets.
 */
@Component
public class CvnExcelExporter {

    public byte[] export(CvnProfile profile, List<CvnAnalyzedItem> items) throws IOException {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet summary = wb.createSheet("Resumen");
            Row r0 = summary.createRow(0);
            r0.createCell(0).setCellValue("Investigador");
            r0.createCell(1).setCellValue(profile != null && profile.fullName() != null ? profile.fullName() : "");

            Row r1 = summary.createRow(1);
            r1.createCell(0).setCellValue("ORCID");
            r1.createCell(1).setCellValue(profile != null && profile.orcid() != null ? profile.orcid() : "");

            Row r2 = summary.createRow(2);
            r2.createCell(0).setCellValue("Total elementos exportados");
            r2.createCell(1).setCellValue(items != null ? items.size() : 0);

            Sheet detail = wb.createSheet("Elementos CVN");
            Row header = detail.createRow(0);
            String[] cols = {"ID", "Sección CVN", "Tipo Pure", "Subtipo", "Cargable", "Título", "Año", "Identificadores", "Estado Egreta", "Candidatos Egreta"};
            for (int i = 0; i < cols.length; i++) {
                header.createCell(i).setCellValue(cols[i]);
            }

            if (items != null) {
                int rowIdx = 1;
                for (CvnAnalyzedItem entry : items) {
                    if (entry == null || entry.item() == null) {
                        continue;
                    }
                    Row row = detail.createRow(rowIdx++);
                    var item = entry.item();
                    row.createCell(0).setCellValue(item.itemId() != null ? item.itemId() : "");
                    row.createCell(1).setCellValue(item.cvnSectionName() != null ? item.cvnSectionName() : "");
                    row.createCell(2).setCellValue(entry.pureType() != null ? entry.pureType().name() : "");
                    row.createCell(3).setCellValue(entry.suggestedSubtype() != null ? entry.suggestedSubtype() : "");
                    row.createCell(4).setCellValue(entry.loadable() ? "Sí" : "No");
                    row.createCell(5).setCellValue(item.title() != null ? item.title() : "");
                    row.createCell(6).setCellValue(item.year() != null ? String.valueOf(item.year()) : "");
                    row.createCell(7).setCellValue(item.identifiers() != null ? item.identifiers().toString() : "");
                    row.createCell(8).setCellValue(entry.duplicateStatus() != null ? entry.duplicateStatus().name() : "");
                    String candSummary = entry.candidates() == null ? "" : entry.candidates().stream()
                            .filter(java.util.Objects::nonNull)
                            .map(DuplicateCandidate::uuid)
                            .collect(Collectors.joining(", "));
                    row.createCell(9).setCellValue(candSummary);
                }
            }

            wb.write(out);
            return out.toByteArray();
        }
    }
}
