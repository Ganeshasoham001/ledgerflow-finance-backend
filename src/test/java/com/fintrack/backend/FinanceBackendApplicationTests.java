package com.fintrack.backend;

import com.fintrack.backend.service.ExcelParserService;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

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
}
