package com.fintrack.backend;

import com.fintrack.backend.model.FinanceCategory;
import com.fintrack.backend.model.FinanceServerConfig;
import com.fintrack.backend.model.FinanceTransaction;
import com.fintrack.backend.repository.FinanceCategoryRepository;
import com.fintrack.backend.repository.FinanceMonthlyBudgetRepository;
import com.fintrack.backend.repository.FinanceServerConfigRepository;
import com.fintrack.backend.repository.FinanceTransactionRepository;
import com.fintrack.backend.security.AuthTokenService;
import com.fintrack.backend.service.ExcelParserService;
import com.fintrack.backend.service.FinanceAiService;
import com.fintrack.backend.service.FinanceAnalyticsService;
import com.fintrack.backend.service.FinanceServerConfigService;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;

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

    @Test
    @SuppressWarnings("unchecked")
    void combinedHouseholdMergesDuplicateCategoriesAcrossMonthlyAndYearlyAnalytics() {
        FinanceTransactionRepository txRepo = Mockito.mock(FinanceTransactionRepository.class);
        FinanceCategoryRepository catRepo = Mockito.mock(FinanceCategoryRepository.class);
        FinanceMonthlyBudgetRepository budgetRepo = Mockito.mock(FinanceMonthlyBudgetRepository.class);

        FinanceCategory sohamFood = mkCat(1L, "Soham", "Food", "4000", true);
        FinanceCategory sairindhriFood = mkCat(2L, "Sairindhri", "Food", "2000", true);
        FinanceCategory sohamHome = mkCat(3L, "Soham", "Home", "7800", true);

        FinanceTransaction t1 = mkTx(10L, "Soham", 1L, "Food", "1200", LocalDate.of(2026, 12, 5));
        FinanceTransaction t2 = mkTx(11L, "Sairindhri", 2L, "Food", "800", LocalDate.of(2026, 12, 10));
        FinanceTransaction t3 = mkTx(12L, "Soham", 3L, "Home", "6000", LocalDate.of(2026, 12, 2));

        when(catRepo.findAllByOrderBySortOrderAscNameAsc())
            .thenReturn(List.of(sohamFood, sairindhriFood, sohamHome));
        when(txRepo.findByTxDateBetweenOrderByTxDateDescIdDesc(any(), any()))
            .thenReturn(List.of(t1, t2, t3));
        when(txRepo.findAllByOrderByTxDateDescIdDesc())
            .thenReturn(List.of(t1, t2, t3));
        when(budgetRepo.findByBudgetYearAndBudgetMonth(anyInt(), anyInt()))
            .thenReturn(List.of());
        when(budgetRepo.findByBudgetYear(anyInt()))
            .thenReturn(List.of());

        FinanceAnalyticsService service = new FinanceAnalyticsService(txRepo, catRepo, budgetRepo);

        Map<String, Object> monthly = service.getMonthlyAnalytics("ALL", 2026, 12);
        assertEquals(new BigDecimal("13800"), monthly.get("totalBudget"));
        assertEquals(new BigDecimal("8000"), monthly.get("totalExpense"));

        List<Map<String, Object>> mCats = (List<Map<String, Object>>) monthly.get("categories");
        assertEquals(2, mCats.size(), "Food should be merged into a single row alongside Home");
        Map<String, Object> foodRow = mCats.stream().filter(c -> "Food".equals(c.get("name"))).findFirst().orElseThrow();
        assertEquals(new BigDecimal("6000"), foodRow.get("budget"));
        assertEquals(new BigDecimal("2000"), foodRow.get("actual"));
        assertEquals(2, foodRow.get("txCount"));
        assertEquals(25.0, (Double) foodRow.get("sharePercent"), 0.01);

        Map<String, Object> yearly = service.getYearlyAnalytics("ALL", 2026);
        List<Map<String, Object>> matrix = (List<Map<String, Object>>) yearly.get("categoryMatrix");
        assertEquals(2, matrix.size(), "Yearly matrix should also merge duplicate household categories");
        Map<String, Object> foodMatrix = matrix.stream().filter(c -> "Food".equals(c.get("name"))).findFirst().orElseThrow();
        assertEquals(new BigDecimal("2000"), foodMatrix.get("annualTotal"));
    }

    @Test
    void aiServiceLocalSmartModeParsesNaturalLanguageAndAnswersChat() {
        FinanceTransactionRepository txRepo = Mockito.mock(FinanceTransactionRepository.class);
        FinanceCategoryRepository catRepo = Mockito.mock(FinanceCategoryRepository.class);
        FinanceMonthlyBudgetRepository budgetRepo = Mockito.mock(FinanceMonthlyBudgetRepository.class);

        FinanceCategory autoCat = mkCat(1L, "Soham", "Auto", "1800", true);
        FinanceCategory foodCat = mkCat(2L, "Soham", "Food", "4000", true);
        FinanceCategory salaryCat = mkCat(3L, "Soham", "Salary", "0", true);
        salaryCat.setType("INCOME");

        FinanceTransaction t1 = mkTx(10L, "Soham", 2L, "Food", "4500", LocalDate.of(2026, 12, 5));
        t1.setDescription("Zomato dinner");

        when(catRepo.findByOwnerUsernameAndActiveTrueOrderBySortOrderAscNameAsc("Soham"))
            .thenReturn(List.of(autoCat, foodCat, salaryCat));
        when(catRepo.findByOwnerUsernameOrderBySortOrderAscNameAsc("Soham"))
            .thenReturn(List.of(autoCat, foodCat, salaryCat));
        when(txRepo.findByOwnerUsernameAndTxDateBetweenOrderByTxDateDescIdDesc(any(), any(), any()))
            .thenReturn(List.of(t1));
        when(txRepo.findByOwnerUsernameOrderByTxDateDescIdDesc("Soham"))
            .thenReturn(List.of(t1));
        when(budgetRepo.findByOwnerUsernameAndBudgetYearAndBudgetMonth(any(), anyInt(), anyInt()))
            .thenReturn(List.of());
        when(budgetRepo.findByOwnerUsernameAndBudgetYear(any(), anyInt()))
            .thenReturn(List.of());

        FinanceAnalyticsService analytics = new FinanceAnalyticsService(txRepo, catRepo, budgetRepo);
        FinanceAiService ai = new FinanceAiService(analytics, txRepo, catRepo, "", "", "", "", "", "", "", 35);

        Map<String, Object> status = ai.getStatus("Soham");
        assertEquals(false, status.get("configured"));
        assertEquals("Local Smart Mode", status.get("activeProvider"));

        Map<String, Object> autoParsed = ai.parseEntry("Soham", "180 auto to office cash yesterday", "2026-12-28");
        assertEquals(new BigDecimal("180.00"), autoParsed.get("amount"));
        assertEquals("Auto", autoParsed.get("categoryName"));
        assertEquals("CASH", autoParsed.get("paymentMethod"));
        assertEquals("EXPENSE", autoParsed.get("type"));

        Map<String, Object> salParsed = ai.parseEntry("Soham", "Received 50000 salary bank transfer today", "2026-12-28");
        assertEquals(new BigDecimal("50000.00"), salParsed.get("amount"));
        assertEquals("INCOME", salParsed.get("type"));
        assertEquals("BANK_TRANSFER", salParsed.get("paymentMethod"));
        assertEquals("Salary", salParsed.get("categoryName"));

        Map<String, Object> datedParsed = ai.parseEntry("Soham", "Grocery 620 upi 12 Dec", "2026-12-28");
        assertEquals(new BigDecimal("620.00"), datedParsed.get("amount"));
        assertEquals("2026-12-12", datedParsed.get("txDate"));

        Map<String, Object> chatReply = ai.chat("Soham", "Soham", 2026, 12, "Where did I overspend?", List.of());
        String reply = (String) chatReply.get("reply");
        assertTrue(reply.contains("Food"), "Expected Food overspend summary, got: " + reply);
        assertEquals("Local Smart Mode", chatReply.get("provider"));
    }

    @Test
    void aiServiceHandlesTop10CompoundFollowUpAndAutoPeakDayQueries() {
        FinanceTransactionRepository txRepo = Mockito.mock(FinanceTransactionRepository.class);
        FinanceCategoryRepository catRepo = Mockito.mock(FinanceCategoryRepository.class);
        FinanceMonthlyBudgetRepository budgetRepo = Mockito.mock(FinanceMonthlyBudgetRepository.class);

        FinanceCategory autoCat = mkCat(1L, "Soham", "Auto", "1000", true);
        FinanceCategory foodCat = mkCat(2L, "Soham", "Food", "4000", true);
        FinanceCategory travelCat = mkCat(3L, "Soham", "Travel", "2000", true);

        List<FinanceTransaction> decTxs = List.of(
            mkTx(1L, "Soham", 2L, "Food", "1100", LocalDate.of(2026, 12, 24)),
            mkTx(2L, "Soham", 3L, "Travel", "680", LocalDate.of(2026, 12, 19)),
            mkTx(3L, "Soham", 2L, "Food", "502", LocalDate.of(2026, 12, 19)),
            mkTx(4L, "Soham", 3L, "Travel", "500", LocalDate.of(2026, 12, 19)),
            mkTx(5L, "Soham", 1L, "Auto", "120", LocalDate.of(2026, 12, 19)),
            mkTx(6L, "Soham", 1L, "Auto", "180", LocalDate.of(2026, 12, 19)), // Peak Auto day: 300 total
            mkTx(7L, "Soham", 1L, "Auto", "210", LocalDate.of(2026, 12, 5)),  // Single bigger ride, lower day sum
            mkTx(8L, "Soham", 2L, "Food", "300", LocalDate.of(2026, 12, 10)),
            mkTx(9L, "Soham", 2L, "Food", "250", LocalDate.of(2026, 12, 11)),
            mkTx(10L, "Soham", 2L, "Food", "220", LocalDate.of(2026, 12, 12)),
            mkTx(11L, "Soham", 2L, "Food", "190", LocalDate.of(2026, 12, 13)),
            mkTx(12L, "Soham", 2L, "Food", "170", LocalDate.of(2026, 12, 14))
        );

        when(catRepo.findByOwnerUsernameOrderBySortOrderAscNameAsc("Soham"))
            .thenReturn(List.of(autoCat, foodCat, travelCat));
        when(txRepo.findByOwnerUsernameAndTxDateBetweenOrderByTxDateDescIdDesc(any(), any(), any()))
            .thenReturn(decTxs);
        when(txRepo.findByOwnerUsernameOrderByTxDateDescIdDesc("Soham"))
            .thenReturn(decTxs);
        when(budgetRepo.findByOwnerUsernameAndBudgetYearAndBudgetMonth(any(), anyInt(), anyInt()))
            .thenReturn(List.of());
        when(budgetRepo.findByOwnerUsernameAndBudgetYear(any(), anyInt()))
            .thenReturn(List.of());

        FinanceAnalyticsService analytics = new FinanceAnalyticsService(txRepo, catRepo, budgetRepo);
        FinanceAiService ai = new FinanceAiService(analytics, txRepo, catRepo, "", "", "", "", "", "", "", 35);

        String compound = (String) ai.chat("Soham", "Soham", 2026, 12,
            "Give me days and catagory is spend high this month top 10 enties with date", List.of()).get("reply");
        assertTrue(compound.contains("Peak Spending Days"), compound);
        assertTrue(compound.contains("Top Categories"), compound);
        assertTrue(compound.contains("Top 10 expenses"), compound);
        assertTrue(compound.contains("10. "), compound);

        String followUp = (String) ai.chat("Soham", "Soham", 2026, 12,
            "I asked for top 10",
            List.of(Map.of("role", "user", "content", "Give me top expenses this month"))).get("reply");
        assertTrue(followUp.contains("Top 10 expenses"), followUp);

        String autoPeak = (String) ai.chat("Soham", "Soham", 2026, 12,
            "which day I spent more for Auto catogary with date", List.of()).get("reply");
        assertTrue(autoPeak.contains("Peak spending day(s) for Auto"), autoPeak);
        assertTrue(autoPeak.contains("2026-12-19"), "Should pick summed peak day 2026-12-19 (₹300), got: " + autoPeak);
        assertTrue(autoPeak.contains("₹300"), autoPeak);

        // Full Ledger scope across Nov + Dec
        List<FinanceTransaction> allTimeTxs = List.of(
            mkTx(20L, "Soham", 2L, "Food", "3500", LocalDate.of(2026, 11, 15)),
            mkTx(21L, "Soham", 1L, "Auto", "900", LocalDate.of(2026, 11, 20)),
            mkTx(22L, "Soham", 2L, "Food", "1100", LocalDate.of(2026, 12, 24))
        );
        when(txRepo.findByOwnerUsernameOrderByTxDateDescIdDesc("Soham")).thenReturn(allTimeTxs);
        String fullSummary = (String) ai.chat("Soham", "Soham", 2026, 12,
            "All-time spending summary", List.of(), "ALL").get("reply");
        assertTrue(fullSummary.contains("Full Ledger Summary"), fullSummary);
        assertTrue(fullSummary.contains("₹5,500"), fullSummary);
        assertTrue(fullSummary.contains("Active Months: 2"), fullSummary);

        // Verify Food per-month peak accurately picks November (3500) instead of December total
        String foodMonthPeak = (String) ai.chat("Soham", "Soham", 2026, 12,
            "In which month I spend most on Food category among months", List.of(), "ALL").get("reply");
        assertTrue(foodMonthPeak.contains("Highest month: November 2026"), foodMonthPeak);
        assertTrue(foodMonthPeak.contains("₹3,500"), foodMonthPeak);

        String ctxJson = ai.buildFullLedgerContextJson("Soham", LocalDate.of(2026, 12, 28), allTimeTxs, "FULL_LEDGER_ALL_TIME");
        assertTrue(ctxJson.contains("\"categoryByMonth\""), ctxJson);
        assertTrue(ctxJson.contains("HIGHEST_MONTH=2026-11(November 2026):3500"), ctxJson);
        assertTrue(ctxJson.contains("\"byMonthTotalAllCategories\""), ctxJson);
    }

    @Test
    void aiServiceAutoDetectsMonthsComparisonsYearsAndAllTime() {
        FinanceTransactionRepository txRepo = Mockito.mock(FinanceTransactionRepository.class);
        FinanceCategoryRepository catRepo = Mockito.mock(FinanceCategoryRepository.class);
        FinanceMonthlyBudgetRepository budgetRepo = Mockito.mock(FinanceMonthlyBudgetRepository.class);

        FinanceCategory food = mkCat(2L, "Soham", "Food", "4000", true);
        FinanceTransaction novTx = mkTx(1L, "Soham", 2L, "Food", "3500", LocalDate.of(2026, 11, 10));
        FinanceTransaction decTx = mkTx(2L, "Soham", 2L, "Food", "1200", LocalDate.of(2026, 12, 10));

        when(catRepo.findByOwnerUsernameOrderBySortOrderAscNameAsc("Soham")).thenReturn(List.of(food));
        when(txRepo.findByOwnerUsernameOrderByTxDateDescIdDesc("Soham")).thenReturn(List.of(decTx, novTx));
        when(txRepo.findByOwnerUsernameAndTxDateBetweenOrderByTxDateDescIdDesc(any(), any(), any()))
            .thenAnswer(inv -> {
                LocalDate s = inv.getArgument(1);
                LocalDate e = inv.getArgument(2);
                return List.of(decTx, novTx).stream()
                    .filter(t -> !t.getTxDate().isBefore(s) && !t.getTxDate().isAfter(e))
                    .toList();
            });
        when(budgetRepo.findByOwnerUsernameAndBudgetYearAndBudgetMonth(any(), anyInt(), anyInt())).thenReturn(List.of());
        when(budgetRepo.findByOwnerUsernameAndBudgetYear(any(), anyInt())).thenReturn(List.of());

        FinanceAnalyticsService analytics = new FinanceAnalyticsService(txRepo, catRepo, budgetRepo);
        FinanceAiService ai = new FinanceAiService(analytics, txRepo, catRepo, "", "", "", "", "", "", "", 35);

        Map<String, Object> nov = ai.chat("Soham", "Soham", 2026, 12, "How was November?", List.of(), "MONTH");
        assertEquals(true, nov.get("autoDetected"));
        assertEquals("Auto-loaded: November 2026", nov.get("detectedScope"));
        assertTrue(((String) nov.get("reply")).contains("₹3,500"), nov.toString());

        Map<String, Object> last = ai.chat("Soham", "Soham", 2026, 12, "Show last month summary", List.of(), "MONTH");
        assertEquals("Auto-loaded: November 2026", last.get("detectedScope"));

        Map<String, Object> cmp = ai.chat("Soham", "Soham", 2026, 12, "compare Nov vs Dec", List.of(), "MONTH");
        assertEquals("Auto-loaded: Nov 2026 vs Dec 2026", cmp.get("detectedScope"));
        assertTrue(((String) cmp.get("reply")).contains("Food"), cmp.toString());
        assertTrue(((String) cmp.get("reply")).contains("₹3,500"), cmp.toString());

        Map<String, Object> all = ai.chat("Soham", "Soham", 2026, 12, "all time spending", List.of(), "MONTH");
        assertEquals("Auto-loaded: Full Ledger (All Time)", all.get("detectedScope"));
        assertTrue(((String) all.get("reply")).contains("₹4,700"), all.toString());

        Map<String, Object> yr = ai.chat("Soham", "Soham", 2026, 12, "entire 2025 summary", List.of(), "MONTH");
        assertEquals("Auto-loaded: Year 2025", yr.get("detectedScope"));

        Map<String, Object> mayVerb = ai.chat("Soham", "Soham", 2026, 12, "How may I reduce spending?", List.of(), "MONTH");
        assertEquals(false, mayVerb.get("autoDetected"));
        assertEquals("December 2026", mayVerb.get("detectedScope"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aiServiceParsesMultipleEntriesAndPreservesSingleEntryCommas() {
        FinanceTransactionRepository txRepo = Mockito.mock(FinanceTransactionRepository.class);
        FinanceCategoryRepository catRepo = Mockito.mock(FinanceCategoryRepository.class);
        FinanceMonthlyBudgetRepository budgetRepo = Mockito.mock(FinanceMonthlyBudgetRepository.class);

        FinanceCategory autoCat = mkCat(1L, "Soham", "Auto", "1800", true);
        FinanceCategory foodCat = mkCat(2L, "Soham", "Food", "4000", true);
        FinanceCategory flatCat = mkCat(3L, "Soham", "Flat", "2500", true);

        when(catRepo.findByOwnerUsernameAndActiveTrueOrderBySortOrderAscNameAsc("Soham"))
            .thenReturn(List.of(autoCat, foodCat, flatCat));

        FinanceAnalyticsService analytics = new FinanceAnalyticsService(txRepo, catRepo, budgetRepo);
        FinanceAiService ai = new FinanceAiService(analytics, txRepo, catRepo, "", "", "", "", "", "", "", 35);

        Map<String, Object> multi = ai.parseEntry(
            "Soham",
            "today I spend 100 ruppes using cash on auto for office jouney, spend 60 ruppes today for dinner using cash",
            "2026-12-28"
        );
        assertEquals(2, multi.get("itemCount"), multi.toString());
        assertEquals(new BigDecimal("100.00"), multi.get("amount"));
        List<Map<String, Object>> items = (List<Map<String, Object>>) multi.get("items");
        assertEquals(2, items.size());

        assertEquals(new BigDecimal("100.00"), items.get(0).get("amount"));
        assertEquals("Auto", items.get(0).get("categoryName"));
        assertEquals("CASH", items.get(0).get("paymentMethod"));
        assertFalse(items.get(0).get("description").toString().toLowerCase().contains("ruppe"), items.get(0).toString());

        assertEquals(new BigDecimal("60.00"), items.get(1).get("amount"));
        assertEquals("Food", items.get(1).get("categoryName"));
        assertEquals("CASH", items.get(1).get("paymentMethod"));
        assertFalse(items.get(1).get("description").toString().toLowerCase().contains("ruppe"), items.get(1).toString());

        Map<String, Object> sharedDateMulti = ai.parseEntry("Soham", "100 auto cash and 60 dinner upi yesterday", "2026-12-28");
        assertEquals(2, sharedDateMulti.get("itemCount"), sharedDateMulti.toString());
        List<Map<String, Object>> yItems = (List<Map<String, Object>>) sharedDateMulti.get("items");
        assertEquals(yItems.get(0).get("txDate"), yItems.get(1).get("txDate"));
        assertEquals("CASH", yItems.get(0).get("paymentMethod"));
        assertEquals("UPI", yItems.get(1).get("paymentMethod"));

        Map<String, Object> singleComma = ai.parseEntry("Soham", "1,200 grocery and snacks via card", "2026-12-28");
        assertEquals(1, singleComma.get("itemCount"), singleComma.toString());
        assertEquals(new BigDecimal("1200.00"), singleComma.get("amount"));
        assertEquals("CARD", singleComma.get("paymentMethod"));
    }

    @Test
    void serverConfigEnforcesSingleActiveServerAndKeepAliveStandby() {
        FinanceServerConfigRepository repo = Mockito.mock(FinanceServerConfigRepository.class);
        FinanceServerConfig s1 = new FinanceServerConfig();
        s1.setId(1L);
        s1.setServerName("server 1");
        s1.setUrl("https://ledgerflow-finance-backend.onrender.com/api");
        s1.setIsActive("Y");

        FinanceServerConfig s2 = new FinanceServerConfig();
        s2.setId(2L);
        s2.setServerName("server 2");
        s2.setUrl("https://ledgerflow-server-2.onrender.com/api");
        s2.setIsActive("N");

        when(repo.findAllByOrderByIdAsc()).thenReturn(List.of(s1, s2));
        when(repo.findById(2L)).thenReturn(java.util.Optional.of(s2));
        when(repo.save(any(FinanceServerConfig.class))).thenAnswer(inv -> inv.getArgument(0));

        FinanceServerConfigService svc = new FinanceServerConfigService(
            repo, "https://ledgerflow-finance-backend.onrender.com", ""
        );

        assertTrue(svc.shouldKeepAlive("https://ledgerflow-finance-backend.onrender.com"));
        assertFalse(svc.shouldKeepAlive("https://ledgerflow-server-2.onrender.com"));

        // Activate server 2 -> server 1 flips to 'N' and stops self-pinging
        svc.activateServer(2L);
        assertEquals("N", s1.getIsActive());
        assertEquals("Y", s2.getIsActive());
        assertFalse(svc.shouldKeepAlive("https://ledgerflow-finance-backend.onrender.com"));
        assertTrue(svc.shouldKeepAlive("https://ledgerflow-server-2.onrender.com"));

        // URL normalization adds /api and rejects non-https remote URLs
        assertEquals("https://srv2.onrender.com/api", FinanceServerConfigService.validateAndNormalizeApiUrl("https://srv2.onrender.com/"));
        assertThrows(IllegalArgumentException.class, () -> FinanceServerConfigService.validateAndNormalizeApiUrl("http://evil.example.com"));
    }

    private FinanceCategory mkCat(Long id, String owner, String name, String budget, boolean active) {
        FinanceCategory c = new FinanceCategory();
        c.setId(id);
        c.setOwnerUsername(owner);
        c.setName(name);
        c.setType("EXPENSE");
        c.setDefaultBudget(new BigDecimal(budget));
        c.setActive(active);
        return c;
    }

    private FinanceTransaction mkTx(Long id, String owner, Long catId, String catName, String amt, LocalDate date) {
        FinanceTransaction t = new FinanceTransaction();
        t.setId(id);
        t.setOwnerUsername(owner);
        t.setDescription("Entry " + id);
        t.setCategoryId(catId);
        t.setCategoryName(catName);
        t.setType("EXPENSE");
        t.setAmount(new BigDecimal(amt));
        t.setTxDate(date);
        return t;
    }

    private void writeEntry(ZipOutputStream zos, String name, String xml) throws Exception {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(xml.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }
}
