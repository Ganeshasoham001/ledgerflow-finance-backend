package com.fintrack.backend.service;

import org.springframework.stereotype.Service;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

@Service
public class ExcelParserService {

    public record ParsedTransactionRow(LocalDate date, String description, String category, BigDecimal amount, String type, String paymentMethod, String notes) {}
    public record ParsedBudgetRow(String category, BigDecimal budget) {}
    public record ParsedWorkbook(List<ParsedTransactionRow> transactions, List<ParsedBudgetRow> budgets) {}

    private static final LocalDate EXCEL_EPOCH = LocalDate.of(1899, 12, 30);

    public ParsedWorkbook parseXlsx(InputStream inputStream) throws Exception {
        Map<String, byte[]> entries = new HashMap<>();
        try (ZipInputStream zis = new ZipInputStream(inputStream)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entries.put(entry.getName(), zis.readAllBytes());
            }
        }

        List<String> sharedStrings = new ArrayList<>();
        if (entries.containsKey("xl/sharedStrings.xml")) {
            Document ssDoc = parseXml(entries.get("xl/sharedStrings.xml"));
            NodeList siList = ssDoc.getElementsByTagName("si");
            for (int i = 0; i < siList.getLength(); i++) {
                Element si = (Element) siList.item(i);
                NodeList tList = si.getElementsByTagName("t");
                StringBuilder sb = new StringBuilder();
                for (int j = 0; j < tList.getLength(); j++) {
                    sb.append(tList.item(j).getTextContent());
                }
                sharedStrings.add(sb.toString());
            }
        }

        Map<String, String> relMap = new HashMap<>();
        if (entries.containsKey("xl/_rels/workbook.xml.rels")) {
            Document relDoc = parseXml(entries.get("xl/_rels/workbook.xml.rels"));
            NodeList rels = relDoc.getElementsByTagName("Relationship");
            for (int i = 0; i < rels.getLength(); i++) {
                Element el = (Element) rels.item(i);
                relMap.put(el.getAttribute("Id"), el.getAttribute("Target"));
            }
        }

        List<ParsedTransactionRow> transactions = new ArrayList<>();
        List<ParsedBudgetRow> budgets = new ArrayList<>();

        if (entries.containsKey("xl/workbook.xml")) {
            Document wbDoc = parseXml(entries.get("xl/workbook.xml"));
            NodeList sheets = wbDoc.getElementsByTagName("sheet");
            for (int i = 0; i < sheets.getLength(); i++) {
                Element sheet = (Element) sheets.item(i);
                String name = sheet.getAttribute("name");
                String rid = sheet.getAttribute("r:id");
                String target = relMap.get(rid);
                if (target == null) continue;
                String zipPath = target.startsWith("/") ? target.substring(1) : (target.startsWith("xl/") ? target : "xl/" + target);
                byte[] sheetBytes = entries.get(zipPath);
                if (sheetBytes == null) continue;

                List<Map<String, String>> rows = parseSheetRows(sheetBytes, sharedStrings);
                if ("Transactions".equalsIgnoreCase(name.trim())) {
                    transactions.addAll(extractTransactions(rows));
                } else if ("Budget".equalsIgnoreCase(name.trim())) {
                    budgets.addAll(extractBudgets(rows));
                } else if (transactions.isEmpty() && i == 0) {
                    transactions.addAll(extractTransactions(rows));
                }
            }
        }
        return new ParsedWorkbook(transactions, budgets);
    }

    public List<ParsedTransactionRow> parseCsv(InputStream inputStream) throws Exception {
        String content = new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
        String[] lines = content.split("\\r?\\n");
        List<ParsedTransactionRow> result = new ArrayList<>();
        if (lines.length < 2) return result;

        List<String> headers = splitCsvLine(lines[0]);
        Map<String, Integer> idx = new HashMap<>();
        for (int i = 0; i < headers.size(); i++) {
            idx.put(headers.get(i).trim().toLowerCase(), i);
        }

        for (int r = 1; r < lines.length; r++) {
            if (lines[r].trim().isEmpty()) continue;
            List<String> cols = splitCsvLine(lines[r]);
            String dateStr = getCol(cols, idx, "date", "txdate", "tx_date");
            String desc = getCol(cols, idx, "description", "desc", "title", "memo");
            String cat = getCol(cols, idx, "category", "cat");
            String amtStr = getCol(cols, idx, "amount", "amt", "value");
            String type = getCol(cols, idx, "type");
            String pay = getCol(cols, idx, "paymentmethod", "payment_method", "payment", "mode");
            String notes = getCol(cols, idx, "notes", "note");

            LocalDate date = parseFlexibleDate(dateStr);
            BigDecimal amt = parseAmount(amtStr);
            if (date == null || amt == null || amt.compareTo(BigDecimal.ZERO) <= 0) continue;

            result.add(new ParsedTransactionRow(
                date,
                desc.isBlank() ? "Expense" : desc.trim(),
                cat.isBlank() ? "Other" : cat.trim(),
                amt,
                type.isBlank() ? "EXPENSE" : type.trim().toUpperCase(),
                pay.isBlank() ? "UPI" : pay.trim().toUpperCase(),
                notes
            ));
        }
        return result;
    }

    private List<Map<String, String>> parseSheetRows(byte[] sheetBytes, List<String> sharedStrings) throws Exception {
        Document doc = parseXml(sheetBytes);
        NodeList rowNodes = doc.getElementsByTagName("row");
        List<Map<String, String>> rows = new ArrayList<>();
        for (int i = 0; i < rowNodes.getLength(); i++) {
            Element rowEl = (Element) rowNodes.item(i);
            Map<String, String> rowMap = new LinkedHashMap<>();
            rowMap.put("_ROW_", rowEl.getAttribute("r"));
            NodeList cellNodes = rowEl.getElementsByTagName("c");
            for (int j = 0; j < cellNodes.getLength(); j++) {
                Element cell = (Element) cellNodes.item(j);
                String ref = cell.getAttribute("r");
                String col = ref.replaceAll("\\d+", "");
                String type = cell.getAttribute("t");
                String value = null;
                NodeList vNodes = cell.getElementsByTagName("v");
                if (vNodes.getLength() > 0) {
                    String raw = vNodes.item(0).getTextContent();
                    if ("s".equals(type)) {
                        int sIdx = Integer.parseInt(raw);
                        value = (sIdx >= 0 && sIdx < sharedStrings.size()) ? sharedStrings.get(sIdx) : raw;
                    } else {
                        value = raw;
                    }
                } else {
                    NodeList isNodes = cell.getElementsByTagName("is");
                    if (isNodes.getLength() > 0) {
                        value = isNodes.item(0).getTextContent();
                    }
                }
                if (value != null && !value.isBlank()) {
                    rowMap.put(col, value.trim());
                }
            }
            if (rowMap.size() > 1) {
                rows.add(rowMap);
            }
        }
        return rows;
    }

    private List<ParsedTransactionRow> extractTransactions(List<Map<String, String>> rows) {
        List<ParsedTransactionRow> list = new ArrayList<>();
        String dateCol = "A", descCol = "B", catCol = "C", amtCol = "D", typeCol = null, payCol = null, notesCol = null;
        int startIdx = 0;

        for (int i = 0; i < Math.min(rows.size(), 10); i++) {
            Map<String, String> row = rows.get(i);
            boolean hasHeader = false;
            for (Map.Entry<String, String> entry : row.entrySet()) {
                if ("_ROW_".equals(entry.getKey())) continue;
                String val = entry.getValue().toLowerCase();
                if (val.contains("date")) { dateCol = entry.getKey(); hasHeader = true; }
                else if (val.contains("description") || val.contains("desc")) { descCol = entry.getKey(); hasHeader = true; }
                else if (val.contains("category") || val.contains("cat")) { catCol = entry.getKey(); hasHeader = true; }
                else if (val.contains("amount") || val.contains("amt")) { amtCol = entry.getKey(); hasHeader = true; }
                else if (val.contains("type")) { typeCol = entry.getKey(); }
                else if (val.contains("payment") || val.contains("mode")) { payCol = entry.getKey(); }
                else if (val.contains("note")) { notesCol = entry.getKey(); }
            }
            if (hasHeader) {
                startIdx = i + 1;
                break;
            }
        }

        for (int i = startIdx; i < rows.size(); i++) {
            Map<String, String> r = rows.get(i);
            LocalDate date = parseFlexibleDate(r.get(dateCol));
            BigDecimal amt = parseAmount(r.get(amtCol));
            if (date == null || amt == null || amt.compareTo(BigDecimal.ZERO) <= 0) continue;

            String desc = r.getOrDefault(descCol, "Expense").trim();
            String cat = r.getOrDefault(catCol, "Other").trim();
            String type = typeCol != null ? r.getOrDefault(typeCol, "EXPENSE").trim().toUpperCase() : "EXPENSE";
            String pay = payCol != null ? r.getOrDefault(payCol, "UPI").trim().toUpperCase() : "UPI";
            String notes = notesCol != null ? r.getOrDefault(notesCol, "") : "";
            list.add(new ParsedTransactionRow(date, desc.isEmpty() ? "Expense" : desc, cat.isEmpty() ? "Other" : cat, amt, type, pay, notes));
        }
        return list;
    }

    private List<ParsedBudgetRow> extractBudgets(List<Map<String, String>> rows) {
        List<ParsedBudgetRow> list = new ArrayList<>();
        boolean inTable = false;
        for (Map<String, String> r : rows) {
            String a = r.get("A");
            String b = r.get("B");
            if (a == null) continue;
            if ("Category".equalsIgnoreCase(a.trim())) {
                inTable = true;
                continue;
            }
            if (inTable) {
                if ("Total".equalsIgnoreCase(a.trim())) break;
                BigDecimal budget = parseAmount(b);
                if (budget != null) {
                    list.add(new ParsedBudgetRow(a.trim(), budget));
                }
            }
        }
        return list;
    }

    private LocalDate parseFlexibleDate(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String s = raw.trim();
        try {
            if (s.matches("^\\d+(\\.\\d+)?$")) {
                long serial = (long) Double.parseDouble(s);
                if (serial > 20000 && serial < 90000) {
                    return EXCEL_EPOCH.plusDays(serial);
                }
            }
        } catch (Exception ignored) {}

        List<DateTimeFormatter> formatters = List.of(
            DateTimeFormatter.ISO_LOCAL_DATE,
            DateTimeFormatter.ofPattern("d/M/yyyy"),
            DateTimeFormatter.ofPattern("dd/MM/yyyy"),
            DateTimeFormatter.ofPattern("dd/MM/yy"),
            DateTimeFormatter.ofPattern("d/M/yy"),
            DateTimeFormatter.ofPattern("d-MMM-yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("yyyy/MM/dd")
        );
        for (DateTimeFormatter f : formatters) {
            try {
                return LocalDate.parse(s, f);
            } catch (Exception ignored) {}
        }
        return null;
    }

    private BigDecimal parseAmount(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String cleaned = raw.replaceAll("[₹$,\\s]", "").trim();
        try {
            return new BigDecimal(cleaned);
        } catch (Exception e) {
            return null;
        }
    }

    private Document parseXml(byte[] bytes) throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        dbf.setNamespaceAware(false);
        return dbf.newDocumentBuilder().parse(new ByteArrayInputStream(bytes));
    }

    private List<String> splitCsvLine(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') {
                inQuotes = !inQuotes;
            } else if (ch == ',' && !inQuotes) {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(ch);
            }
        }
        out.add(cur.toString());
        return out;
    }

    private String getCol(List<String> cols, Map<String, Integer> idx, String... keys) {
        for (String k : keys) {
            Integer pos = idx.get(k);
            if (pos != null && pos < cols.size()) {
                return cols.get(pos);
            }
        }
        return "";
    }
}
