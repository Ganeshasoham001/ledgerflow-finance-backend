package com.fintrack.backend;

import com.fintrack.backend.security.AuthTokenService;
import com.fintrack.backend.service.ExcelParserService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class FinanceBackendApplicationTests {

    @Test
    void csvParserParsesTransactionsCorrectly() throws Exception {
        String csv = "Date,Description,Category,Type,Amount,PaymentMethod\n"
                   + "2026-11-03,House rent,Home,EXPENSE,7343,BANK_TRANSFER\n"
                   + "2026-11-28,Movie ticket,Entertainment,EXPENSE,200,UPI\n";
        ExcelParserService parser = new ExcelParserService();
        List<ExcelParserService.ParsedTransactionRow> rows =
            parser.parseCsv(new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)));

        assertEquals(2, rows.size());
        assertEquals("House rent", rows.get(0).description());
        assertEquals("Home", rows.get(0).category());
        assertEquals(7343, rows.get(0).amount().intValue());
    }

    @Test
    void xlsxParserParsesBudgetAndTransactionsSheets() throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            writeEntry(zos, "xl/sharedStrings.xml",
                "<sst><si><t>Category</t></si><si><t>Budget</t></si><si><t>Food</t></si>" +
                "<si><t>Date</t></si><si><t>Description</t></si><si><t>Category</t></si><si><t>Amount</t></si>" +
                "<si><t>Lunch</t></si></sst>");
            writeEntry(zos, "xl/workbook.xml",
                "<workbook xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">" +
                "<sheets><sheet name=\"Budget\" sheetId=\"1\" r:id=\"rId1\"/>" +
                "<sheet name=\"Transactions\" sheetId=\"2\" r:id=\"rId2\"/></sheets></workbook>");
            writeEntry(zos, "xl/_rels/workbook.xml.rels",
                "<Relationships>" +
                "<Relationship Id=\"rId1\" Target=\"worksheets/sheet1.xml\"/>" +
                "<Relationship Id=\"rId2\" Target=\"worksheets/sheet2.xml\"/></Relationships>");
            writeEntry(zos, "xl/worksheets/sheet1.xml",
                "<worksheet><sheetData>" +
                "<row r=\"4\"><c r=\"A4\" t=\"s\"><v>0</v></c><c r=\"B4\" t=\"s\"><v>1</v></c></row>" +
                "<row r=\"5\"><c r=\"A5\" t=\"s\"><v>2</v></c><c r=\"B5\"><v>4000</v></c></row>" +
                "</sheetData></worksheet>");
            writeEntry(zos, "xl/worksheets/sheet2.xml",
                "<worksheet><sheetData>" +
                "<row r=\"2\"><c r=\"A2\" t=\"s\"><v>3</v></c><c r=\"B2\" t=\"s\"><v>4</v></c><c r=\"C2\" t=\"s\"><v>5</v></c><c r=\"D2\" t=\"s\"><v>6</v></c></row>" +
                "<row r=\"3\"><c r=\"A3\"><v>46328</v></c><c r=\"B3\" t=\"s\"><v>7</v></c><c r=\"C3\" t=\"s\"><v>2</v></c><c r=\"D3\"><v>130</v></c></row>" +
                "</sheetData></worksheet>");
        }

        ExcelParserService parser = new ExcelParserService();
        ExcelParserService.ParsedWorkbook wb = parser.parseXlsx(new ByteArrayInputStream(baos.toByteArray()));

        assertEquals(1, wb.budgets().size());
        assertEquals("Food", wb.budgets().get(0).category());
        assertEquals(4000, wb.budgets().get(0).budget().intValue());

        assertEquals(1, wb.transactions().size());
        assertEquals("2026-11-02", wb.transactions().get(0).date().toString());
        assertEquals("Lunch", wb.transactions().get(0).description());
        assertEquals("Food", wb.transactions().get(0).category());
        assertEquals(130, wb.transactions().get(0).amount().intValue());
    }

    @Test
    void tokenServiceEnforcesSignaturesAndStrictOwnership() {
        AuthTokenService svc = new AuthTokenService("test-secret-key", "fallback");
        String token = svc.issueToken(1L, "Soham", "ADMIN", "chatterjeesoham6@gmail.com");

        AuthTokenService.AuthenticatedUser actor = svc.verifyToken(token);
        assertEquals("Soham", actor.name());
        assertEquals(1L, actor.id());

        // Same owner allowed
        assertDoesNotThrow(() -> svc.assertOwner(actor, "Soham"));
        assertDoesNotThrow(() -> svc.assertOwner(actor, "soham"));

        // Different owner strictly forbidden (403)
        ResponseStatusException forbidden = assertThrows(ResponseStatusException.class, () -> svc.assertOwner(actor, "Sairindhri"));
        assertEquals(HttpStatus.FORBIDDEN, forbidden.getStatusCode());

        // Tampered token rejected (401)
        String tampered = token.substring(0, token.length() - 2) + "xx";
        ResponseStatusException unauth = assertThrows(ResponseStatusException.class, () -> svc.verifyToken(tampered));
        assertEquals(HttpStatus.UNAUTHORIZED, unauth.getStatusCode());
    }

    private void writeEntry(ZipOutputStream zos, String name, String xml) throws Exception {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(xml.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }
}
