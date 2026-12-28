package com.fintrack.backend.service;

import com.fintrack.backend.model.FinanceCategory;
import com.fintrack.backend.model.FinanceTransaction;
import com.fintrack.backend.repository.FinanceCategoryRepository;
import com.fintrack.backend.repository.FinanceTransactionRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.Month;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.TextStyle;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Multi-provider OpenAI-compatible AI assistant service (Groq, Gemini, Ollama/OpenRouter)
 * with a deterministic zero-key Local Smart Engine fallback for chat and NL entry parsing.
 */
@Service
public class FinanceAiService {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final String GROQ_DEFAULT_URL = "https://api.groq.com/openai/v1/chat/completions";
    private static final String GEMINI_DEFAULT_URL = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions";

    private static final Pattern AMOUNT_PATTERN = Pattern.compile(
        "(?i)(?:₹|rs\\.?|inr)?\\s*(\\d{1,3}(?:,\\d{2,3})+(?:\\.\\d{1,2})?|\\d+(?:\\.\\d{1,2})?)\\s*(k)?"
    );
    private static final Pattern ISO_DATE_PATTERN = Pattern.compile("\\b(20\\d{2}-\\d{2}-\\d{2})\\b");
    private static final Pattern SLASH_DATE_PATTERN = Pattern.compile("\\b(\\d{1,2})[/-](\\d{1,2})(?:[/-](\\d{2,4}))?\\b");
    private static final Pattern DAYS_AGO_PATTERN = Pattern.compile("\\b(\\d{1,2})\\s+days?\\s+ago\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern DAY_MONTH_PATTERN = Pattern.compile(
        "\\b(\\d{1,2})(?:st|nd|rd|th)?\\s+(jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\\b",
        Pattern.CASE_INSENSITIVE
    );

    public record ProviderConfig(String name, String endpoint, String apiKey, String model, boolean requiresKey) {}

    private record QuotaBucket(LocalDate day, int used) {}

    private final FinanceAnalyticsService analyticsService;
    private final FinanceTransactionRepository txRepo;
    private final FinanceCategoryRepository categoryRepo;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(8))
        .build();

    private final String groqKey;
    private final String groqModel;
    private final String geminiKey;
    private final String geminiModel;
    private final String customBaseUrl;
    private final String customApiKey;
    private final String customModel;
    private final int dailyLimitPerUser;

    private final ConcurrentHashMap<String, QuotaBucket> quotas = new ConcurrentHashMap<>();

    @Autowired
    public FinanceAiService(
            FinanceAnalyticsService analyticsService,
            FinanceTransactionRepository txRepo,
            FinanceCategoryRepository categoryRepo,
            @Value("${GROQ_API_KEY:}") String groqKey,
            @Value("${GROQ_MODEL:openai/gpt-oss-20b}") String groqModel,
            @Value("${GEMINI_API_KEY:}") String geminiKey,
            @Value("${GEMINI_MODEL:gemini-2.5-flash}") String geminiModel,
            @Value("${AI_BASE_URL:}") String customBaseUrl,
            @Value("${AI_API_KEY:}") String customApiKey,
            @Value("${AI_MODEL:llama3.2}") String customModel,
            @Value("${AI_DAILY_LIMIT_PER_USER:35}") int dailyLimitPerUser) {
        this.analyticsService = analyticsService;
        this.txRepo = txRepo;
        this.categoryRepo = categoryRepo;
        this.groqKey = safeTrim(groqKey);
        this.groqModel = isBlank(groqModel) ? "openai/gpt-oss-20b" : groqModel.trim();
        this.geminiKey = safeTrim(geminiKey);
        this.geminiModel = isBlank(geminiModel) ? "gemini-2.5-flash" : geminiModel.trim();
        this.customBaseUrl = safeTrim(customBaseUrl);
        this.customApiKey = safeTrim(customApiKey);
        this.customModel = isBlank(customModel) ? "llama3.2" : customModel.trim();
        this.dailyLimitPerUser = Math.max(5, dailyLimitPerUser);
    }

    public List<ProviderConfig> resolveProviders() {
        List<ProviderConfig> list = new ArrayList<>();
        if (!groqKey.isEmpty()) {
            list.add(new ProviderConfig("Groq", GROQ_DEFAULT_URL, groqKey, groqModel, true));
        }
        if (!geminiKey.isEmpty()) {
            list.add(new ProviderConfig("Gemini", GEMINI_DEFAULT_URL, geminiKey, geminiModel, true));
        }
        if (!customBaseUrl.isEmpty()) {
            String normalized = customBaseUrl.endsWith("/chat/completions")
                ? customBaseUrl
                : customBaseUrl.replaceAll("/+$", "") + "/chat/completions";
            list.add(new ProviderConfig("Custom OpenAI-Compatible", normalized, customApiKey, customModel, false));
        }
        return list;
    }

    public Map<String, Object> getStatus(String username) {
        List<ProviderConfig> providers = resolveProviders();
        boolean configured = !providers.isEmpty();
        int used = getQuotaUsed(username);
        int remaining = Math.max(0, dailyLimitPerUser - used);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("configured", configured);
        res.put("activeProvider", configured ? providers.get(0).name() : "Local Smart Mode");
        res.put("activeModel", configured ? providers.get(0).model() : "built-in-finance-engine");
        res.put("providers", providers.stream().map(ProviderConfig::name).toList());
        res.put("dailyLimitPerUser", dailyLimitPerUser);
        res.put("remainingToday", remaining);
        res.put("privacyNote", "Only anonymized category totals and compact transaction lines are sent when a cloud AI provider is configured. Emails, passwords, and tokens are never shared.");
        return res;
    }

    public Map<String, Object> chat(
            String actorName,
            String ownerScope,
            int year,
            int month,
            String message,
            List<Map<String, String>> history) {
        return chat(actorName, ownerScope, year, month, message, history, "MONTH");
    }

    public Map<String, Object> chat(
            String actorName,
            String ownerScope,
            int year,
            int month,
            String message,
            List<Map<String, String>> history,
            String dataScope) {

        String cleanMsg = safeTrim(message);
        if (cleanMsg.isEmpty()) {
            throw new IllegalArgumentException("Please enter a question.");
        }

        boolean explicitFullLedger = "ALL".equalsIgnoreCase(safeTrim(dataScope));
        LocalDate today = LocalDate.now(IST);
        YearMonth selectedYm = YearMonth.of(year, month);
        boolean allOwners = ownerScope == null || ownerScope.isBlank() || "ALL".equalsIgnoreCase(ownerScope.trim());

        DetectedPeriod detected = detectRequestedPeriod(cleanMsg, selectedYm, explicitFullLedger);
        String scopeTag = detected.autoDetected() ? "Auto-loaded: " + detected.label() : detected.label();

        List<ProviderConfig> providers = resolveProviders();
        boolean quotaAvailable = getQuotaUsed(actorName) < dailyLimitPerUser;
        String fallbackReason = null;

        if ("ALL".equals(detected.mode())) {
            List<FinanceTransaction> allTxs = allOwners
                ? txRepo.findAllByOrderByTxDateDescIdDesc()
                : txRepo.findByOwnerUsernameOrderByTxDateDescIdDesc(ownerScope.trim());

            if (!providers.isEmpty() && quotaAvailable) {
                String contextJson = buildFullLedgerContextJson(ownerScope, today, allTxs, "FULL_LEDGER_ALL_TIME");
                String systemPrompt =
                    "You are Ask LedgerFlow, a concise, accurate personal finance assistant for an Indian household tracker (currency INR ₹). " +
                    "Scope: FULL LEDGER (All Time). Answer ONLY using the verified JSON data below. " +
                    "CRITICAL: NEVER substitute total monthly spend (byMonthTotalAllCategories) for a single category's spend! " +
                    "When asked which month had the highest spend for a specific category (e.g. Food), ALWAYS read categoryByMonth[categoryName] and report the exact month breakdown and precomputed peak. " +
                    "If the exact data needed is missing, say so instead of guessing. Respect exact requested counts. Plain text bullets with ₹ formatting — no ** markdown asterisks.\n\nFINANCE_DATA:\n" + contextJson;
                List<Map<String, String>> messages = buildPromptMessages(systemPrompt, history, cleanMsg);

                for (ProviderConfig provider : providers) {
                    try {
                        String reply = invokeChatCompletion(provider, messages, 0.2, 1600);
                        if (!isBlank(reply)) {
                            incrementQuota(actorName);
                            return chatResponse(reply.trim(), provider.name(), provider.model(), true, actorName, null, scopeTag, detected.autoDetected());
                        }
                    } catch (Exception ex) {
                        fallbackReason = provider.name() + " unavailable (" + shortMsg(ex) + ")";
                    }
                }
            } else if (!providers.isEmpty()) {
                fallbackReason = "Daily AI quota reached (" + dailyLimitPerUser + "/" + dailyLimitPerUser + ")";
            }

            String localReply = answerFullLedgerWithLocalSmartEngine(cleanMsg, ownerScope, today, allTxs, history);
            return chatResponse(localReply, "Local Smart Mode", "built-in-finance-engine", false, actorName, fallbackReason, scopeTag, detected.autoDetected());
        }

        if ("YEAR".equals(detected.mode())) {
            int y = detected.targetYear();
            LocalDate ys = LocalDate.of(y, 1, 1);
            LocalDate ye = LocalDate.of(y, 12, 31);
            List<FinanceTransaction> yearTxs = allOwners
                ? txRepo.findByTxDateBetweenOrderByTxDateDescIdDesc(ys, ye)
                : txRepo.findByOwnerUsernameAndTxDateBetweenOrderByTxDateDescIdDesc(ownerScope.trim(), ys, ye);

            if (!providers.isEmpty() && quotaAvailable) {
                String contextJson = buildFullLedgerContextJson(ownerScope, today, yearTxs, "YEAR_" + y);
                String systemPrompt =
                    "You are Ask LedgerFlow, a concise, accurate personal finance assistant for an Indian household tracker (currency INR ₹). " +
                    "Scope: Entire year " + y + ". Answer ONLY using the verified JSON data below. " +
                    "CRITICAL: NEVER substitute total monthly spend (byMonthTotalAllCategories) for a single category's spend! " +
                    "When asked about a specific category by month, ALWAYS read categoryByMonth[categoryName]. " +
                    "Never invent transactions or totals. Respect exact requested counts. Plain text bullets with ₹ formatting — no ** markdown asterisks.\n\nFINANCE_DATA:\n" + contextJson;
                List<Map<String, String>> messages = buildPromptMessages(systemPrompt, history, cleanMsg);

                for (ProviderConfig provider : providers) {
                    try {
                        String reply = invokeChatCompletion(provider, messages, 0.2, 1600);
                        if (!isBlank(reply)) {
                            incrementQuota(actorName);
                            return chatResponse(reply.trim(), provider.name(), provider.model(), true, actorName, null, scopeTag, detected.autoDetected());
                        }
                    } catch (Exception ex) {
                        fallbackReason = provider.name() + " unavailable (" + shortMsg(ex) + ")";
                    }
                }
            } else if (!providers.isEmpty()) {
                fallbackReason = "Daily AI quota reached (" + dailyLimitPerUser + "/" + dailyLimitPerUser + ")";
            }

            String localReply = answerFullLedgerWithLocalSmartEngine(cleanMsg, ownerScope, today, yearTxs, history);
            return chatResponse(localReply, "Local Smart Mode", "built-in-finance-engine", false, actorName, fallbackReason, scopeTag, detected.autoDetected());
        }

        if ("COMPARE".equals(detected.mode())) {
            YearMonth ymA = detected.primaryYm();
            YearMonth ymB = detected.secondaryYm();
            Map<String, Object> mA = analyticsService.getMonthlyAnalytics(ownerScope, ymA.getYear(), ymA.getMonthValue());
            Map<String, Object> mB = analyticsService.getMonthlyAnalytics(ownerScope, ymB.getYear(), ymB.getMonthValue());
            List<FinanceTransaction> txA = allOwners
                ? txRepo.findByTxDateBetweenOrderByTxDateDescIdDesc(ymA.atDay(1), ymA.atEndOfMonth())
                : txRepo.findByOwnerUsernameAndTxDateBetweenOrderByTxDateDescIdDesc(ownerScope.trim(), ymA.atDay(1), ymA.atEndOfMonth());
            List<FinanceTransaction> txB = allOwners
                ? txRepo.findByTxDateBetweenOrderByTxDateDescIdDesc(ymB.atDay(1), ymB.atEndOfMonth())
                : txRepo.findByOwnerUsernameAndTxDateBetweenOrderByTxDateDescIdDesc(ownerScope.trim(), ymB.atDay(1), ymB.atEndOfMonth());

            if (!providers.isEmpty() && quotaAvailable) {
                String contextJson = buildCompareContextJson(ownerScope, today, mA, txA, mB, txB);
                String systemPrompt =
                    "You are Ask LedgerFlow, a concise, accurate personal finance assistant for an Indian household tracker (currency INR ₹). " +
                    "Scope: Comparison of " + detected.label() + ". Answer ONLY using the verified JSON data below. " +
                    "Never invent transactions or totals. Highlight exact ₹ differences and category shifts with crisp bullets.\n\nFINANCE_DATA:\n" + contextJson;
                List<Map<String, String>> messages = buildPromptMessages(systemPrompt, history, cleanMsg);

                for (ProviderConfig provider : providers) {
                    try {
                        String reply = invokeChatCompletion(provider, messages, 0.2, 1600);
                        if (!isBlank(reply)) {
                            incrementQuota(actorName);
                            return chatResponse(reply.trim(), provider.name(), provider.model(), true, actorName, null, scopeTag, detected.autoDetected());
                        }
                    } catch (Exception ex) {
                        fallbackReason = provider.name() + " unavailable (" + shortMsg(ex) + ")";
                    }
                }
            } else if (!providers.isEmpty()) {
                fallbackReason = "Daily AI quota reached (" + dailyLimitPerUser + "/" + dailyLimitPerUser + ")";
            }

            String localReply = answerComparisonWithLocalSmartEngine(ownerScope, mA, txA, mB, txB);
            return chatResponse(localReply, "Local Smart Mode", "built-in-finance-engine", false, actorName, fallbackReason, scopeTag, detected.autoDetected());
        }

        YearMonth ym = detected.primaryYm();
        YearMonth prevYm = ym.minusMonths(1);
        Map<String, Object> monthly = analyticsService.getMonthlyAnalytics(ownerScope, ym.getYear(), ym.getMonthValue());
        Map<String, Object> prevMonthly = analyticsService.getMonthlyAnalytics(ownerScope, prevYm.getYear(), prevYm.getMonthValue());
        Map<String, Object> daily = analyticsService.getDailyAnalytics(ownerScope, today);
        Map<String, Object> yearly = analyticsService.getYearlyAnalytics(ownerScope, ym.getYear());

        List<FinanceTransaction> monthTxs = allOwners
            ? txRepo.findByTxDateBetweenOrderByTxDateDescIdDesc(ym.atDay(1), ym.atEndOfMonth())
            : txRepo.findByOwnerUsernameAndTxDateBetweenOrderByTxDateDescIdDesc(ownerScope.trim(), ym.atDay(1), ym.atEndOfMonth());
        List<FinanceTransaction> llmRecentTxs = monthTxs.stream().limit(55).toList();

        if (!providers.isEmpty() && quotaAvailable) {
            String contextJson = buildAnonymizedContextJson(ownerScope, today, monthly, prevMonthly, daily, yearly, monthTxs, llmRecentTxs);
            String systemPrompt =
                "You are Ask LedgerFlow, a concise, accurate personal finance assistant for an Indian household tracker (currency INR ₹). " +
                "Scope: " + detected.label() + ". Answer ONLY using the verified JSON data below. Never invent transactions or totals. " +
                "Respect exact requested counts (e.g. if user asks for top 10, return all 10). " +
                "If asked to modify data directly, explain that changes require user confirmation in Smart Entry or the ledger form. " +
                "Use crisp bullet points with ₹ formatting.\n\nFINANCE_DATA:\n" + contextJson;

            List<Map<String, String>> messages = buildPromptMessages(systemPrompt, history, cleanMsg);

            for (ProviderConfig provider : providers) {
                try {
                    String reply = invokeChatCompletion(provider, messages, 0.2, 1600);
                    if (!isBlank(reply)) {
                        incrementQuota(actorName);
                        return chatResponse(reply.trim(), provider.name(), provider.model(), true, actorName, null, scopeTag, detected.autoDetected());
                    }
                } catch (Exception ex) {
                    fallbackReason = provider.name() + " unavailable (" + shortMsg(ex) + ")";
                }
            }
        } else if (!providers.isEmpty()) {
            fallbackReason = "Daily AI quota reached (" + dailyLimitPerUser + "/" + dailyLimitPerUser + ")";
        }

        String localReply = answerWithLocalSmartEngine(cleanMsg, ownerScope, today, monthly, prevMonthly, daily, yearly, monthTxs, history);
        return chatResponse(localReply, "Local Smart Mode", "built-in-finance-engine", false, actorName, fallbackReason, scopeTag, detected.autoDetected());
    }

    private List<Map<String, String>> buildPromptMessages(String systemPrompt, List<Map<String, String>> history, String cleanMsg) {
        List<Map<String, String>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", systemPrompt));
        if (history != null) {
            int start = Math.max(0, history.size() - 6);
            for (int i = start; i < history.size(); i++) {
                Map<String, String> h = history.get(i);
                String role = "assistant".equalsIgnoreCase(h.get("role")) ? "assistant" : "user";
                String content = safeTrim(h.get("content"));
                if (!content.isEmpty()) {
                    messages.add(Map.of("role", role, "content", content.length() > 800 ? content.substring(0, 800) : content));
                }
            }
        }
        messages.add(Map.of("role", "user", "content", cleanMsg));
        return messages;
    }

    public Map<String, Object> parseEntry(String actorName, String text, String defaultDateIso) {
        String cleanText = safeTrim(text);
        if (cleanText.isEmpty()) {
            throw new IllegalArgumentException("Please describe the transaction to parse.");
        }

        LocalDate fallbackDate = parseSafeIsoDate(defaultDateIso, LocalDate.now(IST));
        List<FinanceCategory> ownCats = categoryRepo.findByOwnerUsernameAndActiveTrueOrderBySortOrderAscNameAsc(actorName);

        List<ProviderConfig> providers = resolveProviders();
        boolean quotaAvailable = getQuotaUsed(actorName) < dailyLimitPerUser;

        if (!providers.isEmpty() && quotaAvailable) {
            List<Map<String, Object>> catCatalog = ownCats.stream()
                .map(c -> Map.<String, Object>of("id", c.getId(), "name", c.getName(), "type", c.getType()))
                .toList();
            String systemPrompt =
                "Extract ALL financial transactions from the user's text (there may be 1 or multiple items separated by commas, newlines, 'and', etc.). " +
                "Return ONLY raw JSON (no markdown fences) with shape: " +
                "{\"items\":[{\"description\":string,\"amount\":number,\"type\":\"EXPENSE\"|\"INCOME\"|\"SAVINGS\",\"categoryName\":string," +
                "\"paymentMethod\":\"UPI\"|\"CASH\"|\"CARD\"|\"BANK_TRANSFER\"|\"WALLET\",\"txDate\":\"YYYY-MM-DD\",\"notes\":string}]}. " +
                "Never drop or merge separate priced items into one entry. Fix obvious spelling typos in description. " +
                "Today (IST) is " + LocalDate.now(IST) + ". Default date is " + fallbackDate + ". " +
                "Pick categoryName from the user's own categories list below whenever possible:\n" + toJsonSafe(catCatalog);

            List<Map<String, String>> messages = List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", cleanText)
            );

            for (ProviderConfig provider : providers) {
                try {
                    String raw = invokeChatCompletion(provider, messages, 0.0, 1200);
                    List<Map<String, Object>> items = tryMapParsedItemsJson(raw, ownCats, fallbackDate);
                    if (items != null && !items.isEmpty()) {
                        incrementQuota(actorName);
                        return buildMultiParseResponse(items, provider.name(), provider.model(), true, "high");
                    }
                } catch (Exception ignored) {
                    // Fall through to next provider or deterministic parser.
                }
            }
        }

        List<Map<String, Object>> fallbackItems = parseEntriesDeterministically(cleanText, ownCats, fallbackDate);
        boolean anyMissingAmt = fallbackItems.stream().anyMatch(m -> m.get("amount") == null);
        return buildMultiParseResponse(fallbackItems, "Local Smart Mode", "deterministic-nl-parser", false, anyMissingAmt ? "low" : "medium");
    }

    private Map<String, Object> buildMultiParseResponse(
            List<Map<String, Object>> items, String provider, String model, boolean usedCloudAi, String confidence) {
        Map<String, Object> primary = items.get(0);
        Map<String, Object> out = new LinkedHashMap<>();
        // Keep top-level fields from item #1 for backwards compatibility with inline Smart fill
        out.put("description", primary.get("description"));
        out.put("amount", primary.get("amount"));
        out.put("type", primary.get("type"));
        out.put("categoryId", primary.get("categoryId"));
        out.put("categoryName", primary.get("categoryName"));
        out.put("paymentMethod", primary.get("paymentMethod"));
        out.put("txDate", primary.get("txDate"));
        out.put("notes", primary.get("notes"));
        out.put("items", items);
        out.put("itemCount", items.size());
        out.put("provider", provider);
        out.put("model", model);
        out.put("usedCloudAi", usedCloudAi);
        out.put("confidence", confidence);
        return out;
    }

    private String invokeChatCompletion(
            ProviderConfig provider,
            List<Map<String, String>> messages,
            double temperature,
            int maxTokens) throws Exception {

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", provider.model());
        body.put("messages", messages);
        body.put("temperature", temperature);
        if ("Groq".equals(provider.name())) {
            body.put("max_completion_tokens", maxTokens);
            if (provider.model().contains("gpt-oss")) {
                body.put("reasoning_effort", "low");
            }
        } else {
            body.put("max_tokens", maxTokens);
        }

        String jsonBody = mapper.writeValueAsString(body);
        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
            .uri(URI.create(provider.endpoint()))
            .timeout(Duration.ofSeconds(22))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .header("User-Agent", "LedgerFlow-Finance-Tracker/1.0")
            .POST(HttpRequest.BodyPublishers.ofString(jsonBody));

        if (!isBlank(provider.apiKey())) {
            reqBuilder.header("Authorization", "Bearer " + provider.apiKey());
        }

        HttpResponse<String> resp = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IllegalStateException("HTTP " + resp.statusCode() + extractUpstreamError(resp.body()));
        }

        JsonNode root = mapper.readTree(resp.body());
        JsonNode choice = root.path("choices").path(0);
        JsonNode contentNode = choice.path("message").path("content");
        if (contentNode.isMissingNode() || contentNode.isNull()) {
            throw new IllegalStateException("Empty completion response");
        }
        String text = extractText(contentNode);
        if (isBlank(text)) {
            String finish = choice.path("finish_reason").asString("");
            throw new IllegalStateException("Blank reply" + (finish.isEmpty() ? "" : " (finish=" + finish + ")"));
        }
        return text;
    }

    private String extractUpstreamError(String rawBody) {
        if (isBlank(rawBody)) return "";
        try {
            JsonNode errMsg = mapper.readTree(rawBody).path("error").path("message");
            String txt = errMsg.isMissingNode() || errMsg.isNull() ? "" : extractText(errMsg).trim();
            if (txt.isEmpty()) return "";
            if (txt.length() > 110) txt = txt.substring(0, 110);
            return ": " + txt;
        } catch (Exception ignored) {
            return "";
        }
    }

    private List<Map<String, Object>> tryMapParsedItemsJson(String raw, List<FinanceCategory> ownCats, LocalDate fallbackDate) {
        if (isBlank(raw)) return null;
        String cleaned = raw.trim()
            .replaceAll("(?s)^```(?:json)?\\s*", "")
            .replaceAll("(?s)\\s*```$", "")
            .trim();

        int firstBrace = cleaned.indexOf('{');
        int firstBracket = cleaned.indexOf('[');
        String jsonSlice = null;
        if (firstBracket >= 0 && (firstBrace < 0 || firstBracket < firstBrace)) {
            int lastBracket = cleaned.lastIndexOf(']');
            if (lastBracket > firstBracket) jsonSlice = cleaned.substring(firstBracket, lastBracket + 1);
        } else if (firstBrace >= 0) {
            int lastBrace = cleaned.lastIndexOf('}');
            if (lastBrace > firstBrace) jsonSlice = cleaned.substring(firstBrace, lastBrace + 1);
        }
        if (jsonSlice == null) return null;

        try {
            JsonNode root = mapper.readTree(jsonSlice);
            List<Map<String, Object>> items = new ArrayList<>();
            if (root.isArray()) {
                for (JsonNode el : root) {
                    Map<String, Object> mapped = mapSingleJsonNode(el, ownCats, fallbackDate);
                    if (mapped != null) items.add(mapped);
                }
            } else if (root.isObject() && root.has("items") && root.get("items").isArray()) {
                for (JsonNode el : root.get("items")) {
                    Map<String, Object> mapped = mapSingleJsonNode(el, ownCats, fallbackDate);
                    if (mapped != null) items.add(mapped);
                }
            } else if (root.isObject()) {
                Map<String, Object> mapped = mapSingleJsonNode(root, ownCats, fallbackDate);
                if (mapped != null) items.add(mapped);
            }
            return items.isEmpty() ? null : items;
        } catch (Exception e) {
            return null;
        }
    }

    private Map<String, Object> mapSingleJsonNode(JsonNode node, List<FinanceCategory> ownCats, LocalDate fallbackDate) {
        if (node == null || !node.isObject()) return null;
        JsonNode amtNode = node.get("amount");
        BigDecimal amount = (amtNode == null || amtNode.isNull()) ? null : toDecimal(amtNode.isNumber() ? amtNode.decimalValue() : amtNode.asString(""));
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) return null;

        String rawType = node.hasNonNull("type") ? node.get("type").asString("EXPENSE") : "EXPENSE";
        String type = normalizeTxType(rawType);
        String requestedCat = safeTrim(node.hasNonNull("categoryName") ? node.get("categoryName").asString("") : "");
        String rawDesc = safeTrim(node.hasNonNull("description") ? node.get("description").asString("") : "");
        FinanceCategory matchedCat = findBestCategory(requestedCat, rawDesc, type, ownCats);

        String desc = rawDesc.isEmpty() ? (matchedCat != null ? matchedCat.getName() : "Expense") : rawDesc;
        String pm = normalizePaymentMethod(node.hasNonNull("paymentMethod") ? node.get("paymentMethod").asString("UPI") : "UPI");
        LocalDate date = parseSafeIsoDate(node.hasNonNull("txDate") ? node.get("txDate").asString("") : "", fallbackDate);
        String notes = safeTrim(node.hasNonNull("notes") ? node.get("notes").asString("") : "");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("description", desc);
        out.put("amount", amount.setScale(2, RoundingMode.HALF_UP));
        out.put("type", matchedCat != null ? matchedCat.getType() : type);
        out.put("categoryId", matchedCat != null ? matchedCat.getId() : null);
        out.put("categoryName", matchedCat != null ? matchedCat.getName() : (requestedCat.isEmpty() ? "Other" : requestedCat));
        out.put("paymentMethod", pm);
        out.put("txDate", date.toString());
        out.put("notes", notes.isEmpty() ? null : notes);
        return out;
    }

    List<Map<String, Object>> parseEntriesDeterministically(String rawText, List<FinanceCategory> ownCats, LocalDate fallbackDate) {
        List<String> segments = splitMultiEntrySegments(rawText);
        if (segments.size() <= 1) {
            return List.of(parseEntryDeterministically(rawText, ownCats, fallbackDate));
        }

        // Detect a unique explicit date across segments so e.g. "100 auto cash, 60 dinner cash yesterday" applies to all
        LocalDate sharedDate = fallbackDate;
        List<LocalDate> explicitDates = new ArrayList<>();
        for (String seg : segments) {
            LocalDate d = detectExplicitDate(seg, fallbackDate);
            if (d != null) explicitDates.add(d);
        }
        if (explicitDates.size() == 1) {
            sharedDate = explicitDates.get(0);
        }

        List<Map<String, Object>> out = new ArrayList<>();
        LocalDate runningDate = sharedDate;
        for (String seg : segments) {
            LocalDate segExplicit = detectExplicitDate(seg, fallbackDate);
            LocalDate effectiveFallback = segExplicit != null ? segExplicit : runningDate;
            Map<String, Object> parsed = parseEntryDeterministically(seg, ownCats, effectiveFallback);
            if (parsed.get("amount") != null) {
                if (segExplicit != null && explicitDates.size() > 1) {
                    runningDate = segExplicit;
                }
                out.add(parsed);
            }
        }
        return out.isEmpty() ? List.of(parseEntryDeterministically(rawText, ownCats, fallbackDate)) : out;
    }

    private List<String> splitMultiEntrySegments(String rawText) {
        String[] rough = rawText.split("(?i)(?:(?<!\\d),(?!\\d)|,(?!\\d)|;|\\r?\\n|\\s+(?:and|also|plus|then)\\s+|\\s+&\\s+)");
        if (rough.length <= 1) return List.of(rawText);

        List<String> cleaned = new ArrayList<>();
        for (String part : rough) {
            String t = part.trim();
            if (!t.isEmpty()) cleaned.add(t);
        }

        long amtSegments = cleaned.stream().filter(this::segmentHasAmount).count();
        if (amtSegments < 2) return List.of(rawText);

        // Merge orphan fragments without an amount back into an adjacent priced segment
        List<String> merged = new ArrayList<>();
        String pendingPrefix = "";
        for (String seg : cleaned) {
            if (segmentHasAmount(seg)) {
                merged.add(pendingPrefix.isEmpty() ? seg : pendingPrefix + " " + seg);
                pendingPrefix = "";
            } else if (!merged.isEmpty()) {
                int last = merged.size() - 1;
                merged.set(last, merged.get(last) + " and " + seg);
            } else {
                pendingPrefix = pendingPrefix.isEmpty() ? seg : pendingPrefix + " " + seg;
            }
        }
        if (!pendingPrefix.isEmpty() && !merged.isEmpty()) {
            merged.set(0, pendingPrefix + " " + merged.get(0));
        }
        return merged.size() >= 2 ? merged : List.of(rawText);
    }

    private boolean segmentHasAmount(String seg) {
        String stripped = ISO_DATE_PATTERN.matcher(seg).replaceAll(" ");
        stripped = DAY_MONTH_PATTERN.matcher(stripped).replaceAll(" ");
        stripped = SLASH_DATE_PATTERN.matcher(stripped).replaceAll(" ");
        stripped = DAYS_AGO_PATTERN.matcher(stripped).replaceAll(" ");
        return AMOUNT_PATTERN.matcher(stripped).find();
    }

    private LocalDate detectExplicitDate(String text, LocalDate fallbackDate) {
        String lower = text.toLowerCase(Locale.ROOT);
        Matcher isoM = ISO_DATE_PATTERN.matcher(text);
        if (isoM.find()) return parseSafeIsoDate(isoM.group(1), fallbackDate);
        Matcher dmM = DAY_MONTH_PATTERN.matcher(text);
        if (dmM.find()) {
            int day = Integer.parseInt(dmM.group(1));
            int month = monthNum(dmM.group(2));
            if (month > 0 && day >= 1 && day <= 31) return safeDate(fallbackDate.getYear(), month, day, fallbackDate);
        }
        Matcher slM = SLASH_DATE_PATTERN.matcher(text);
        if (slM.find()) {
            int d = Integer.parseInt(slM.group(1));
            int m = Integer.parseInt(slM.group(2));
            int y = slM.group(3) != null ? Integer.parseInt(slM.group(3)) : fallbackDate.getYear();
            if (y < 100) y += 2000;
            if (m >= 1 && m <= 12 && d >= 1 && d <= 31) return safeDate(y, m, d, fallbackDate);
        }
        Matcher agoM = DAYS_AGO_PATTERN.matcher(text);
        if (agoM.find()) return LocalDate.now(IST).minusDays(Integer.parseInt(agoM.group(1)));
        if (lower.contains("day before yesterday")) return LocalDate.now(IST).minusDays(2);
        if (lower.contains("yesterday")) return LocalDate.now(IST).minusDays(1);
        if (lower.contains("today")) return LocalDate.now(IST);
        return null;
    }

    Map<String, Object> parseEntryDeterministically(String rawText, List<FinanceCategory> ownCats, LocalDate fallbackDate) {
        String lower = rawText.toLowerCase(Locale.ROOT);

        // 1. Detect date first and strip it so numbers in dates aren't mistaken for rupee amounts
        LocalDate txDate = fallbackDate;
        String working = rawText;

        Matcher isoM = ISO_DATE_PATTERN.matcher(working);
        if (isoM.find()) {
            txDate = parseSafeIsoDate(isoM.group(1), fallbackDate);
            working = working.replace(isoM.group(0), " ");
        } else {
            Matcher dmM = DAY_MONTH_PATTERN.matcher(working);
            if (dmM.find()) {
                int day = Integer.parseInt(dmM.group(1));
                int month = monthNum(dmM.group(2));
                if (month > 0 && day >= 1 && day <= 31) {
                    txDate = safeDate(fallbackDate.getYear(), month, day, fallbackDate);
                }
                working = working.replace(dmM.group(0), " ");
            } else {
                Matcher slM = SLASH_DATE_PATTERN.matcher(working);
                if (slM.find()) {
                    int d = Integer.parseInt(slM.group(1));
                    int m = Integer.parseInt(slM.group(2));
                    int y = slM.group(3) != null ? Integer.parseInt(slM.group(3)) : fallbackDate.getYear();
                    if (y < 100) y += 2000;
                    if (m >= 1 && m <= 12 && d >= 1 && d <= 31) {
                        txDate = safeDate(y, m, d, fallbackDate);
                    }
                    working = working.replace(slM.group(0), " ");
                } else {
                    Matcher agoM = DAYS_AGO_PATTERN.matcher(working);
                    if (agoM.find()) {
                        txDate = LocalDate.now(IST).minusDays(Integer.parseInt(agoM.group(1)));
                        working = working.replace(agoM.group(0), " ");
                    } else if (lower.contains("day before yesterday")) {
                        txDate = LocalDate.now(IST).minusDays(2);
                        working = working.replaceAll("(?i)day before yesterday", " ");
                    } else if (lower.contains("yesterday")) {
                        txDate = LocalDate.now(IST).minusDays(1);
                        working = working.replaceAll("(?i)\\byesterday\\b", " ");
                    } else if (lower.contains("today")) {
                        txDate = LocalDate.now(IST);
                        working = working.replaceAll("(?i)\\btoday\\b", " ");
                    }
                }
            }
        }

        // 2. Detect payment method
        String paymentMethod = "UPI";
        if (lower.matches(".*\\b(cash|hard cash|coins|note)\\b.*")) {
            paymentMethod = "CASH";
        } else if (lower.matches(".*\\b(credit card|debit card|card|visa|mastercard|rupay)\\b.*")) {
            paymentMethod = "CARD";
        } else if (lower.matches(".*\\b(bank transfer|bank|neft|imps|rtgs|netbanking|transfer|salary account)\\b.*")) {
            paymentMethod = "BANK_TRANSFER";
        } else if (lower.matches(".*\\b(wallet|amazon pay|simpl|lazypay)\\b.*")) {
            paymentMethod = "WALLET";
        } else if (lower.matches(".*\\b(upi|gpay|google pay|phonepe|paytm|bhim)\\b.*")) {
            paymentMethod = "UPI";
        }

        // 3. Detect transaction type
        String type = "EXPENSE";
        if (lower.matches(".*\\b(salary|stipend|payroll|bonus|received|credited|freelance|income|paycheck|dividend|refund|cashback)\\b.*")) {
            type = "INCOME";
        } else if (lower.matches(".*\\b(sip|mutual fund|fd|rd|ppf|nps|invested|investment|saved|savings|stocks|etf)\\b.*")) {
            type = "SAVINGS";
        }

        // 4. Extract rupee amount
        BigDecimal amount = null;
        Matcher amtM = AMOUNT_PATTERN.matcher(working);
        if (amtM.find()) {
            String numStr = amtM.group(1).replace(",", "");
            BigDecimal base = new BigDecimal(numStr);
            if (amtM.group(2) != null && !amtM.group(2).isBlank()) {
                base = base.multiply(BigDecimal.valueOf(1000));
            }
            amount = base.setScale(2, RoundingMode.HALF_UP);
            working = working.substring(0, amtM.start()) + " " + working.substring(amtM.end());
        }

        // 5. Build clean description
        String desc = working
            .replaceAll("(?i)\\b(i|paid|spend|spent|bought|ordered|received|got|credited|added|logged|for|on|via|by|using|with|through|inr|rs\\.?|rupees?|ruppes?|bucks|upi|gpay|google pay|phonepe|paytm|bhim|cash|card|credit|debit|bank transfer|bank|neft|imps|rtgs|netbanking|wallet)\\b", " ")
            .replaceAll("[₹,;]+", " ")
            .replaceAll("\\s+", " ")
            .trim();
        if (desc.isEmpty()) {
            desc = type.equals("INCOME") ? "Income entry" : type.equals("SAVINGS") ? "Savings deposit" : "Expense entry";
        } else {
            desc = Character.toUpperCase(desc.charAt(0)) + desc.substring(1);
        }

        // 6. Match user's own active custom category
        FinanceCategory matchedCat = findBestCategory(desc, rawText, type, ownCats);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("description", desc);
        res.put("amount", amount);
        res.put("type", matchedCat != null ? matchedCat.getType() : type);
        res.put("categoryId", matchedCat != null ? matchedCat.getId() : null);
        res.put("categoryName", matchedCat != null ? matchedCat.getName() : (type.equals("INCOME") ? "Salary" : "Other"));
        res.put("paymentMethod", paymentMethod);
        res.put("txDate", txDate.toString());
        res.put("notes", null);
        res.put("confidence", amount != null ? "medium" : "low");
        return res;
    }

    private record DaySpendSummary(LocalDate date, BigDecimal total, int count, String topCategory) {}

    @SuppressWarnings("unchecked")
    String answerWithLocalSmartEngine(
            String question,
            String ownerScope,
            LocalDate today,
            Map<String, Object> monthly,
            Map<String, Object> prevMonthly,
            Map<String, Object> daily,
            Map<String, Object> yearly,
            List<FinanceTransaction> monthTxs) {
        return answerWithLocalSmartEngine(question, ownerScope, today, monthly, prevMonthly, daily, yearly, monthTxs, List.of());
    }

    @SuppressWarnings("unchecked")
    String answerWithLocalSmartEngine(
            String question,
            String ownerScope,
            LocalDate today,
            Map<String, Object> monthly,
            Map<String, Object> prevMonthly,
            Map<String, Object> daily,
            Map<String, Object> yearly,
            List<FinanceTransaction> monthTxs,
            List<Map<String, String>> history) {

        String qRaw = question.toLowerCase(Locale.ROOT);
        String scopeLabel = isAllOwners(ownerScope) ? "Combined Household" : ownerScope + "'s Ledger";
        String monthLabel = monthly.get("monthName") + " " + monthly.get("year");
        String prevLabel = prevMonthly.get("monthName") + " " + prevMonthly.get("year");

        BigDecimal totalBudget = toDecimalOrZero(monthly.get("totalBudget"));
        BigDecimal totalExpense = toDecimalOrZero(monthly.get("totalExpense"));
        BigDecimal totalIncome = toDecimalOrZero(monthly.get("totalIncome"));
        BigDecimal totalSavings = toDecimalOrZero(monthly.get("totalSavings"));
        BigDecimal variance = toDecimalOrZero(monthly.get("variance"));
        BigDecimal projected = toDecimalOrZero(monthly.get("projectedSpend"));
        BigDecimal prevExpense = toDecimalOrZero(prevMonthly.get("totalExpense"));
        BigDecimal safeDaily = toDecimalOrZero(daily.get("dailySafeAllowance"));
        List<Map<String, Object>> cats = (List<Map<String, Object>>) monthly.getOrDefault("categories", List.of());

        // Follow-up context: e.g. "I asked for top 10" inherits prior user query intent
        Integer requestedN = extractRequestedCount(qRaw);
        boolean isShortFollowUp = requestedN != null && qRaw.length() <= 35 &&
            qRaw.matches(".*\\b(asked|top|show|give|list|want|need|more|entries|enties)\\b.*");
        String q = qRaw;
        if (isShortFollowUp && history != null) {
            for (int i = history.size() - 1; i >= 0; i--) {
                Map<String, String> h = history.get(i);
                if ("user".equalsIgnoreCase(h.get("role")) && !isBlank(h.get("content"))) {
                    q = h.get("content").toLowerCase(Locale.ROOT) + " " + qRaw;
                    break;
                }
            }
        }
        int topN = requestedN != null ? requestedN : 5;

        boolean wantsPeakOrHigh = q.matches(".*\\b(high|highest|most|more|max|maximum|peak|biggest|largest|top)\\b.*");
        boolean wantsDays = q.matches(".*\\b(day|days|date|dates|when|which day)\\b.*");
        boolean wantsCategoryRank = q.matches(".*\\b(category|categories|catagory|catogary|catogry|catagories|cats)\\b.*");
        boolean wantsEntries = q.matches(".*\\b(entries|enties|entrys|items|records|transactions|tx|expenses|expences|list|spend|spent)\\b.*") || requestedN != null;

        // 1. Specific date lookup (e.g. "2026-12-19" or "19 Dec")
        LocalDate specificDate = extractSpecificDate(qRaw, today);
        if (specificDate != null && !wantsPeakOrHigh) {
            List<FinanceTransaction> onDate = monthTxs.stream()
                .filter(t -> specificDate.equals(t.getTxDate()))
                .sorted((a, b) -> b.getAmount().compareTo(a.getAmount()))
                .toList();
            if (onDate.isEmpty()) {
                return String.format("No transactions found on %s (%s) in %s.", specificDate, dayName(specificDate), scopeLabel);
            }
            BigDecimal sumExp = onDate.stream()
                .filter(t -> "EXPENSE".equalsIgnoreCase(t.getType()))
                .map(FinanceTransaction::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
            StringBuilder sb = new StringBuilder(String.format("Entries on %s (%s · %s)\n• Expense Total: %s (%d entries)\n",
                specificDate, dayName(specificDate), scopeLabel, inr(sumExp), onDate.size()));
            for (int i = 0; i < Math.min(onDate.size(), 25); i++) {
                FinanceTransaction t = onDate.get(i);
                sb.append(String.format("%d. %s — %s (%s, %s)\n",
                    i + 1, t.getDescription(), inr(t.getAmount()), t.getCategoryName(), t.getType()));
            }
            return sb.toString().trim();
        }

        // 2. Category-specific queries (word-boundary match avoids "another" matching "Other")
        Map<String, Object> matchedCat = findCategoryMentioned(q, cats);
        if (matchedCat != null) {
            return buildCategoryAnalysisReply(matchedCat, monthTxs, monthLabel, scopeLabel, wantsDays, wantsPeakOrHigh, wantsEntries || requestedN != null, requestedN != null, topN);
        }

        // 3. Compound "peak days + top categories + top N entries with date" query
        if ((wantsDays && wantsPeakOrHigh) || (wantsPeakOrHigh && wantsCategoryRank) || (wantsPeakOrHigh && wantsEntries) || (requestedN != null && wantsEntries)) {
            List<String> sections = new ArrayList<>();
            if (wantsDays && wantsPeakOrHigh) {
                sections.add(buildPeakDaysSection(monthTxs, monthLabel, scopeLabel, Math.min(Math.max(3, requestedN != null && !wantsEntries ? requestedN : 3), 10)));
            }
            if (wantsCategoryRank && wantsPeakOrHigh) {
                sections.add(buildTopCategoriesSection(cats, monthLabel, Math.min(5, cats.size())));
            }
            if (wantsEntries || !wantsDays || requestedN != null) {
                sections.add(buildTopEntriesSection(monthTxs, monthLabel, scopeLabel, topN, null));
            }
            return String.join("\n\n", sections);
        }

        // 4. Overspend check
        if (q.contains("overspend") || q.contains("over budget") || q.contains("exceeded")) {
            List<Map<String, Object>> over = cats.stream()
                .filter(c -> "EXPENSE".equals(c.get("type")) && "OVER".equals(c.get("status")))
                .sorted(Comparator.comparing(c -> toDecimalOrZero(c.get("difference"))))
                .toList();
            if (over.isEmpty()) {
                return String.format("Good news for %s (%s): no category is currently over budget!\n• Spent: %s of %s planned (%s remaining).",
                    monthLabel, scopeLabel, inr(totalExpense), inr(totalBudget), inr(variance));
            }
            StringBuilder sb = new StringBuilder(String.format("Categories over budget in %s (%s):\n", monthLabel, scopeLabel));
            for (Map<String, Object> c : over) {
                BigDecimal overBy = toDecimalOrZero(c.get("difference")).abs();
                sb.append(String.format("• %s %s: %s spent vs %s budget (%s over)\n",
                    c.get("icon"), c.get("name"), inr(toDecimalOrZero(c.get("actual"))), inr(toDecimalOrZero(c.get("budget"))), inr(overBy)));
            }
            return sb.toString().trim();
        }

        // 5. Month comparison
        if (q.contains("compare") || q.contains("last month") || q.contains("previous") || q.contains("vs")) {
            BigDecimal delta = totalExpense.subtract(prevExpense);
            String direction = delta.compareTo(BigDecimal.ZERO) > 0 ? "higher" : (delta.compareTo(BigDecimal.ZERO) < 0 ? "lower" : "identical");
            return String.format(
                "Month Comparison (%s)\n• %s: %s spent (%s entries)\n• %s: %s spent (%s entries)\n• Difference: %s %s than %s.",
                scopeLabel,
                monthLabel, inr(totalExpense), monthly.get("txCount"),
                prevLabel, inr(prevExpense), prevMonthly.get("txCount"),
                inr(delta.abs()), direction, prevLabel
            );
        }

        // 6. Daily pace / safe allowance / today
        if (q.contains("safe") || q.contains("daily") || q.contains("today")) {
            return String.format(
                "Daily Pace (%s · %s)\n• Today (%s): %s spent across %s entries\n• Daily safe allowance: %s/day\n• Month remaining: %s\n• Projected month total: %s.",
                scopeLabel, monthLabel,
                today, inr(toDecimalOrZero(daily.get("dayExpense"))), daily.get("dayTxCount"),
                inr(safeDaily),
                inr(toDecimalOrZero(daily.get("monthBudgetRemaining"))),
                inr(projected)
            );
        }

        // 7. Annual overview
        if (q.contains("year") || q.contains("annual")) {
            return String.format(
                "%s Annual Overview (%s)\n• Annual Expense: %s\n• Annual Income: %s\n• Annual Savings: %s\n• Peak month: %s (%s)\n• Avg active month: %s.",
                yearly.get("year"), scopeLabel,
                inr(toDecimalOrZero(yearly.get("annualExpense"))),
                inr(toDecimalOrZero(yearly.get("annualIncome"))),
                inr(toDecimalOrZero(yearly.get("annualSavings"))),
                yearly.get("highestMonth"), inr(toDecimalOrZero(yearly.get("highestMonthAmount"))),
                inr(toDecimalOrZero(yearly.get("avgMonthlyExpense")))
            );
        }

        // 8. Payment mode split
        if (q.contains("upi") || q.contains("cash") || q.contains("card") || q.contains("payment") || q.contains("mode")) {
            Map<String, BigDecimal> split = (Map<String, BigDecimal>) monthly.getOrDefault("paymentSplit", Map.of());
            if (split.isEmpty()) {
                return "No payment mode data found for " + monthLabel + ".";
            }
            StringBuilder sb = new StringBuilder(String.format("Payment Mode Split (%s · %s):\n", monthLabel, scopeLabel));
            split.forEach((mode, amt) -> sb.append(String.format("• %s: %s\n", mode.replace("_", " "), inr(amt))));
            return sb.toString().trim();
        }

        // 9. Cashflow / income / savings
        if (q.contains("income") || q.contains("saving") || q.contains("cashflow")) {
            return String.format(
                "Cashflow Summary (%s · %s)\n• Income: %s\n• Expense: %s\n• Savings: %s\n• Net Cashflow: %s.",
                monthLabel, scopeLabel,
                inr(totalIncome), inr(totalExpense), inr(totalSavings), inr(totalIncome.subtract(totalExpense))
            );
        }

        // 10. Default executive monthly summary
        Map<String, Object> topCat = cats.stream()
            .filter(c -> "EXPENSE".equals(c.get("type")))
            .max(Comparator.comparing(c -> toDecimalOrZero(c.get("actual"))))
            .orElse(null);

        String topLine = topCat != null
            ? String.format("• Top category: %s %s (%s, %s%%)\n", topCat.get("icon"), topCat.get("name"), inr(toDecimalOrZero(topCat.get("actual"))), topCat.get("sharePercent"))
            : "";

        return String.format(
            "%s Summary (%s)\n• Spent: %s vs %s planned (%s%% used)\n• Variance: %s\n%s• Daily safe pace: %s/day\n• Income: %s | Savings: %s\nTip: Try \"top 10 expenses with date\", \"which day I spent most on Auto\", \"overspend\", or \"compare vs last month\".",
            monthLabel, scopeLabel,
            inr(totalExpense), inr(totalBudget), monthly.get("budgetUsedPercent"),
            variance.compareTo(BigDecimal.ZERO) >= 0 ? "+" + inr(variance) + " under budget" : inr(variance.abs()) + " over budget",
            topLine,
            inr(safeDaily),
            inr(totalIncome), inr(totalSavings)
        );
    }

    private String buildCategoryAnalysisReply(
            Map<String, Object> cat,
            List<FinanceTransaction> monthTxs,
            String monthLabel,
            String scopeLabel,
            boolean wantsDays,
            boolean wantsPeak,
            boolean wantsEntries,
            boolean hasExplicitCount,
            int topN) {

        String catName = Objects.toString(cat.get("name"), "Category");
        String catType = Objects.toString(cat.get("type"), "EXPENSE");
        BigDecimal actual = toDecimalOrZero(cat.get("actual"));
        BigDecimal budget = toDecimalOrZero(cat.get("budget"));
        BigDecimal diff = budget.subtract(actual);

        List<FinanceTransaction> catTxs = monthTxs.stream()
            .filter(t -> catName.equalsIgnoreCase(t.getCategoryName()) && catType.equalsIgnoreCase(t.getType()))
            .toList();

        StringBuilder sb = new StringBuilder(String.format(
            "%s %s (%s · %s)\n• Spent: %s across %d entries (%s%% of outflow)\n• Budget: %s (%s)",
            cat.getOrDefault("icon", "📌"), catName, monthLabel, scopeLabel,
            inr(actual), catTxs.size(), cat.get("sharePercent"),
            inr(budget),
            diff.compareTo(BigDecimal.ZERO) >= 0 ? inr(diff) + " remaining" : inr(diff.abs()) + " over budget"
        ));

        if (!catTxs.isEmpty() && (wantsDays || wantsPeak)) {
            List<DaySpendSummary> peakDays = computeTopSpendingDays(catTxs, 3);
            sb.append("\n\nPeak spending day(s) for ").append(catName).append(":\n");
            for (int i = 0; i < peakDays.size(); i++) {
                DaySpendSummary d = peakDays.get(i);
                sb.append(String.format("%d. %s (%s) — %s across %d %s\n",
                    i + 1, d.date(), dayName(d.date()), inr(d.total()), d.count(), d.count() == 1 ? "entry" : "entries"));
            }
            // Show breakdown on the #1 highest spending day for this category
            LocalDate topDate = peakDays.get(0).date();
            List<FinanceTransaction> onTopDay = catTxs.stream()
                .filter(t -> topDate.equals(t.getTxDate()))
                .sorted((a, b) -> b.getAmount().compareTo(a.getAmount()))
                .toList();
            sb.append("Entries on ").append(topDate).append(": ");
            sb.append(String.join(", ", onTopDay.stream()
                .map(t -> String.format("%s (%s)", t.getDescription(), inr(t.getAmount())))
                .toList()));
        }

        if (!catTxs.isEmpty() && (hasExplicitCount || (!wantsDays && wantsEntries))) {
            sb.append("\n\n").append(buildTopEntriesSection(catTxs, monthLabel, scopeLabel, topN, catName));
        }

        return sb.toString().trim();
    }

    private String buildPeakDaysSection(List<FinanceTransaction> monthTxs, String monthLabel, String scopeLabel, int limit) {
        List<FinanceTransaction> expenses = monthTxs.stream()
            .filter(t -> "EXPENSE".equalsIgnoreCase(t.getType()))
            .toList();
        if (expenses.isEmpty()) {
            return "No expense days recorded in " + monthLabel + ".";
        }
        List<DaySpendSummary> days = computeTopSpendingDays(expenses, limit);
        StringBuilder sb = new StringBuilder(String.format("Peak Spending Days in %s (%s):\n", monthLabel, scopeLabel));
        for (int i = 0; i < days.size(); i++) {
            DaySpendSummary d = days.get(i);
            sb.append(String.format("%d. %s (%s) — %s (%d entries · top: %s)\n",
                i + 1, d.date(), dayName(d.date()), inr(d.total()), d.count(), d.topCategory()));
        }
        return sb.toString().trim();
    }

    private String buildTopCategoriesSection(List<Map<String, Object>> cats, String monthLabel, int limit) {
        List<Map<String, Object>> topCats = cats.stream()
            .filter(c -> "EXPENSE".equals(c.get("type")) && toDecimalOrZero(c.get("actual")).compareTo(BigDecimal.ZERO) > 0)
            .sorted((a, b) -> toDecimalOrZero(b.get("actual")).compareTo(toDecimalOrZero(a.get("actual"))))
            .limit(limit)
            .toList();
        if (topCats.isEmpty()) {
            return "No spending categories recorded in " + monthLabel + ".";
        }
        StringBuilder sb = new StringBuilder(String.format("Top Categories in %s:\n", monthLabel));
        for (int i = 0; i < topCats.size(); i++) {
            Map<String, Object> c = topCats.get(i);
            sb.append(String.format("%d. %s %s — %s (%s%% · budget %s)\n",
                i + 1, c.get("icon"), c.get("name"), inr(toDecimalOrZero(c.get("actual"))), c.get("sharePercent"), inr(toDecimalOrZero(c.get("budget")))));
        }
        return sb.toString().trim();
    }

    private String buildTopEntriesSection(
            List<FinanceTransaction> txs, String monthLabel, String scopeLabel, int topN, String categoryLabel) {
        List<FinanceTransaction> top = txs.stream()
            .filter(t -> "EXPENSE".equalsIgnoreCase(t.getType()))
            .sorted((a, b) -> b.getAmount().compareTo(a.getAmount()))
            .limit(topN)
            .toList();
        if (top.isEmpty()) {
            return "No expenses found in " + monthLabel + " for " + scopeLabel + ".";
        }
        String heading = categoryLabel != null
            ? String.format("Top %d %s entries in %s:", top.size(), categoryLabel, monthLabel)
            : String.format("Top %d expenses in %s (%s):", top.size(), monthLabel, scopeLabel);
        StringBuilder sb = new StringBuilder(heading).append("\n");
        for (int i = 0; i < top.size(); i++) {
            FinanceTransaction t = top.get(i);
            sb.append(String.format("%d. %s — %s (%s · %s)\n",
                i + 1, t.getDescription(), inr(t.getAmount()), t.getCategoryName(), t.getTxDate()));
        }
        return sb.toString().trim();
    }

    private List<DaySpendSummary> computeTopSpendingDays(List<FinanceTransaction> txs, int limit) {
        Map<LocalDate, List<FinanceTransaction>> byDay = new HashMap<>();
        for (FinanceTransaction t : txs) {
            if (t.getTxDate() == null) continue;
            byDay.computeIfAbsent(t.getTxDate(), k -> new ArrayList<>()).add(t);
        }
        List<DaySpendSummary> list = new ArrayList<>();
        for (Map.Entry<LocalDate, List<FinanceTransaction>> entry : byDay.entrySet()) {
            List<FinanceTransaction> dayList = entry.getValue();
            BigDecimal sum = dayList.stream()
                .map(FinanceTransaction::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
            Map<String, BigDecimal> catSum = new HashMap<>();
            for (FinanceTransaction dt : dayList) {
                String cn = dt.getCategoryName() != null ? dt.getCategoryName() : "Other";
                catSum.put(cn, catSum.getOrDefault(cn, BigDecimal.ZERO).add(dt.getAmount()));
            }
            String topCat = catSum.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey)
                .orElse("Other");
            list.add(new DaySpendSummary(entry.getKey(), sum, dayList.size(), topCat));
        }
        return list.stream()
            .sorted((a, b) -> b.total().compareTo(a.total()))
            .limit(limit)
            .toList();
    }

    private Integer extractRequestedCount(String q) {
        Matcher m1 = Pattern.compile("\\b(?:top|first|last|for|show|give|list)\\s+(\\d{1,2})\\b").matcher(q);
        if (m1.find()) {
            int n = Integer.parseInt(m1.group(1));
            if (n >= 1 && n <= 25) return n;
        }
        Matcher m2 = Pattern.compile("\\b(\\d{1,2})\\s+(?:entries|enties|entrys|items|records|transactions|expenses|expences|days)\\b").matcher(q);
        if (m2.find()) {
            int n = Integer.parseInt(m2.group(1));
            if (n >= 1 && n <= 25) return n;
        }
        return null;
    }

    private LocalDate extractSpecificDate(String q, LocalDate fallback) {
        Matcher isoM = ISO_DATE_PATTERN.matcher(q);
        if (isoM.find()) return parseSafeIsoDate(isoM.group(1), fallback);
        Matcher dmM = DAY_MONTH_PATTERN.matcher(q);
        if (dmM.find()) {
            int day = Integer.parseInt(dmM.group(1));
            int month = monthNum(dmM.group(2));
            if (month > 0 && day >= 1 && day <= 31) return safeDate(fallback.getYear(), month, day, fallback);
        }
        if (q.contains("yesterday")) return fallback.minusDays(1);
        return null;
    }

    private Map<String, Object> findCategoryMentioned(String q, List<Map<String, Object>> cats) {
        return cats.stream()
            .filter(c -> {
                String name = Objects.toString(c.get("name"), "").trim().toLowerCase(Locale.ROOT);
                if (name.isEmpty()) return false;
                return Pattern.compile("\\b" + Pattern.quote(name) + "\\b").matcher(q).find();
            })
            .max(Comparator.comparingInt(c -> Objects.toString(c.get("name"), "").length()))
            .orElse(null);
    }

    private static String dayName(LocalDate d) {
        return d.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.ENGLISH);
    }

    @SuppressWarnings("unchecked")
    private String buildAnonymizedContextJson(
            String ownerScope,
            LocalDate today,
            Map<String, Object> monthly,
            Map<String, Object> prevMonthly,
            Map<String, Object> daily,
            Map<String, Object> yearly,
            List<FinanceTransaction> allMonthTxs,
            List<FinanceTransaction> recentTxs) {

        List<DaySpendSummary> peakDays = computeTopSpendingDays(
            allMonthTxs.stream().filter(t -> "EXPENSE".equalsIgnoreCase(t.getType())).toList(),
            5
        );

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("todayIST", today.toString());
        payload.put("activeScope", isAllOwners(ownerScope) ? "Combined Household" : ownerScope);
        payload.put("peakSpendingDays", peakDays.stream().map(d -> Map.of(
            "date", d.date().toString(),
            "day", dayName(d.date()),
            "total", d.total(),
            "count", d.count(),
            "topCategory", d.topCategory()
        )).toList());
        Map<String, Object> selectedMonth = new LinkedHashMap<>();
        selectedMonth.put("label", monthly.get("monthName") + " " + monthly.get("year"));
        selectedMonth.put("totalBudget", monthly.get("totalBudget"));
        selectedMonth.put("totalExpense", monthly.get("totalExpense"));
        selectedMonth.put("totalIncome", monthly.get("totalIncome"));
        selectedMonth.put("totalSavings", monthly.get("totalSavings"));
        selectedMonth.put("variance", monthly.get("variance"));
        selectedMonth.put("budgetUsedPercent", monthly.get("budgetUsedPercent"));
        selectedMonth.put("avgDailySpend", monthly.get("avgDailySpend"));
        selectedMonth.put("projectedSpend", monthly.get("projectedSpend"));
        selectedMonth.put("dailySafeAllowance", daily.get("dailySafeAllowance"));
        selectedMonth.put("categories", monthly.get("categories"));
        selectedMonth.put("paymentSplit", monthly.get("paymentSplit"));
        payload.put("selectedMonth", selectedMonth);

        Map<String, Object> previousMonth = new LinkedHashMap<>();
        previousMonth.put("label", prevMonthly.get("monthName") + " " + prevMonthly.get("year"));
        previousMonth.put("totalExpense", prevMonthly.get("totalExpense"));
        previousMonth.put("totalIncome", prevMonthly.get("totalIncome"));
        previousMonth.put("txCount", prevMonthly.get("txCount"));
        payload.put("previousMonth", previousMonth);

        Map<String, Object> yearOverview = new LinkedHashMap<>();
        yearOverview.put("year", yearly.get("year"));
        yearOverview.put("annualExpense", yearly.get("annualExpense"));
        yearOverview.put("annualIncome", yearly.get("annualIncome"));
        yearOverview.put("annualSavings", yearly.get("annualSavings"));
        yearOverview.put("highestMonth", yearly.get("highestMonth"));
        yearOverview.put("highestMonthAmount", yearly.get("highestMonthAmount"));
        List<Map<String, Object>> trend = (List<Map<String, Object>>) yearly.getOrDefault("monthlyTrend", List.of());
        yearOverview.put("activeMonths", trend.stream()
            .filter(m -> toDecimalOrZero(m.get("expense")).compareTo(BigDecimal.ZERO) > 0 || toDecimalOrZero(m.get("income")).compareTo(BigDecimal.ZERO) > 0)
            .map(m -> String.format("%s:exp=%s,inc=%s,bgt=%s", m.get("label"), m.get("expense"), m.get("income"), m.get("budget")))
            .toList());
        payload.put("yearOverview", yearOverview);

        // Precompute each category's peak spending day from ALL month entries so LLM math is exact
        Map<String, List<FinanceTransaction>> expByCat = new LinkedHashMap<>();
        for (FinanceTransaction t : allMonthTxs) {
            if (!"EXPENSE".equalsIgnoreCase(t.getType())) continue;
            String cn = t.getCategoryName() != null ? t.getCategoryName() : "Other";
            expByCat.computeIfAbsent(cn, k -> new ArrayList<>()).add(t);
        }
        Map<String, String> peakByCat = new LinkedHashMap<>();
        expByCat.forEach((cn, list) -> {
            List<DaySpendSummary> p = computeTopSpendingDays(list, 1);
            if (!p.isEmpty()) {
                DaySpendSummary d = p.get(0);
                peakByCat.put(cn, d.date() + "(" + dayName(d.date()) + "):" + d.total() + "/" + d.count() + "tx");
            }
        });
        payload.put("peakDayByCategory", peakByCat);
        payload.put("entriesFormat", "date|cat|amt|type|mode|desc");
        payload.put("recentEntries", recentTxs.stream().map(t ->
            t.getTxDate() + "|" +
            (t.getCategoryName() != null ? t.getCategoryName() : "Other") + "|" +
            t.getAmount() + "|" +
            (t.getType() != null ? t.getType() : "EXPENSE") + "|" +
            (t.getPaymentMethod() != null ? t.getPaymentMethod() : "UPI") + "|" +
            (t.getDescription() != null ? t.getDescription().replace("|", " ") : "")
        ).toList());
        return toJsonSafe(payload);
    }

    record DetectedPeriod(String mode, YearMonth primaryYm, YearMonth secondaryYm, Integer targetYear, String label, boolean autoDetected) {}

    private static final Pattern YEAR_PATTERN = Pattern.compile("\\b(202[0-9]|203[0-5])\\b");
    private static final Pattern MONTH_MENTION_PATTERN = Pattern.compile(
        "\\b(january|jan|february|feb|march|mar|april|apr|may|june|jun|july|jul|august|aug|september|sept|sep|october|oct|november|nov|december|dec)\\b",
        Pattern.CASE_INSENSITIVE
    );

    DetectedPeriod detectRequestedPeriod(String rawMessage, YearMonth selectedYm, boolean explicitFullLedger) {
        String msg = safeTrim(rawMessage);
        String q = msg.toLowerCase(Locale.ROOT);

        // 1. Explicit "all time" / "full ledger" phrase overrides even when UI toggle is on This Month
        boolean mentionsAllTime = q.matches(".*\\b(all time|all-time|full ledger|entire history|overall|ever|across all months|all months|lifetime)\\b.*");
        if (mentionsAllTime) {
            return new DetectedPeriod("ALL", selectedYm, null, null, "Full Ledger (All Time)", !explicitFullLedger);
        }

        // 2. Detect explicit year (e.g. 2025, 2026)
        Integer explicitYear = null;
        Matcher ym = YEAR_PATTERN.matcher(msg);
        if (ym.find()) {
            explicitYear = Integer.parseInt(ym.group(1));
        }

        // 3. Detect explicit month mentions (guarding lowercase English verb "may")
        List<Integer> monthsFound = new ArrayList<>();
        Matcher mm = MONTH_MENTION_PATTERN.matcher(msg);
        while (mm.find()) {
            String token = mm.group(1);
            if ("may".equals(token)) {
                boolean hasDateCue = q.matches(".*\\b(in|for|of|during|compare|vs|and|from|to|month)\\s+may\\b.*") ||
                    q.matches(".*\\bmay\\s+(20\\d{2}|vs|and|expense|expenses|spend|spending|budget|report|total|entries)\\b.*");
                if (!hasDateCue) continue;
            }
            int mNum = monthNum(token);
            if (mNum > 0 && !monthsFound.contains(mNum)) {
                monthsFound.add(mNum);
            }
        }

        boolean mentionsLastMonth = q.matches(".*\\b(last month|previous month|prev month)\\b.*");
        boolean mentionsThisMonth = q.matches(".*\\b(this month|current month)\\b.*");

        if (monthsFound.size() >= 2) {
            int y = explicitYear != null ? explicitYear : selectedYm.getYear();
            YearMonth a = YearMonth.of(y, monthsFound.get(0));
            YearMonth b = YearMonth.of(y, monthsFound.get(1));
            String lbl = shortYmLabel(a) + " vs " + shortYmLabel(b);
            return new DetectedPeriod("COMPARE", a, b, null, lbl, true);
        }

        if (monthsFound.size() == 1) {
            int y = explicitYear != null ? explicitYear : selectedYm.getYear();
            YearMonth target = YearMonth.of(y, monthsFound.get(0));
            if (mentionsLastMonth && !target.equals(selectedYm.minusMonths(1))) {
                YearMonth prev = selectedYm.minusMonths(1);
                return new DetectedPeriod("COMPARE", prev, target, null, shortYmLabel(prev) + " vs " + shortYmLabel(target), true);
            }
            if (mentionsThisMonth && !target.equals(selectedYm)) {
                return new DetectedPeriod("COMPARE", target, selectedYm, null, shortYmLabel(target) + " vs " + shortYmLabel(selectedYm), true);
            }
            boolean changed = explicitFullLedger || !target.equals(selectedYm);
            return new DetectedPeriod("MONTH", target, null, null, fullYmLabel(target), changed);
        }

        if (mentionsLastMonth) {
            YearMonth prev = selectedYm.minusMonths(1);
            if (mentionsThisMonth) {
                return new DetectedPeriod("COMPARE", prev, selectedYm, null, shortYmLabel(prev) + " vs " + shortYmLabel(selectedYm), true);
            }
            return new DetectedPeriod("MONTH", prev, null, null, fullYmLabel(prev), true);
        }

        // 4. Detect whole-year queries (e.g. "entire 2026", "year 2025", "annual")
        boolean mentionsWholeYear = q.matches(".*\\b(entire year|whole year|full year|this year|annual|yearly|all of 20\\d{2})\\b.*") ||
            (explicitYear != null && !mentionsThisMonth);
        if (mentionsWholeYear) {
            int y = explicitYear != null ? explicitYear : selectedYm.getYear();
            return new DetectedPeriod("YEAR", selectedYm, null, y, "Year " + y, true);
        }

        // 5. Fallback to explicit UI toggle
        if (explicitFullLedger) {
            return new DetectedPeriod("ALL", selectedYm, null, null, "Full Ledger (All Time)", false);
        }
        return new DetectedPeriod("MONTH", selectedYm, null, null, fullYmLabel(selectedYm), false);
    }

    private static String shortYmLabel(YearMonth ym) {
        return ym.getMonth().getDisplayName(TextStyle.SHORT, Locale.ENGLISH) + " " + ym.getYear();
    }

    private static String fullYmLabel(YearMonth ym) {
        return ym.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " " + ym.getYear();
    }

    @SuppressWarnings("unchecked")
    private String buildCompareContextJson(
            String ownerScope,
            LocalDate today,
            Map<String, Object> mA,
            List<FinanceTransaction> txA,
            Map<String, Object> mB,
            List<FinanceTransaction> txB) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("todayIST", today.toString());
        payload.put("scope", "COMPARE_TWO_MONTHS");
        payload.put("activeScope", isAllOwners(ownerScope) ? "Combined Household" : ownerScope);
        payload.put("monthA", compactMonthSnapshot(mA, txA));
        payload.put("monthB", compactMonthSnapshot(mB, txB));
        return toJsonSafe(payload);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> compactMonthSnapshot(Map<String, Object> monthly, List<FinanceTransaction> txs) {
        Map<String, Object> snap = new LinkedHashMap<>();
        snap.put("label", monthly.get("monthName") + " " + monthly.get("year"));
        snap.put("budget", monthly.get("totalBudget"));
        snap.put("expense", monthly.get("totalExpense"));
        snap.put("income", monthly.get("totalIncome"));
        snap.put("savings", monthly.get("totalSavings"));
        snap.put("txCount", monthly.get("txCount"));
        List<Map<String, Object>> cats = (List<Map<String, Object>>) monthly.getOrDefault("categories", List.of());
        snap.put("categories", cats.stream()
            .filter(c -> "EXPENSE".equals(c.get("type")))
            .map(c -> c.get("name") + "=" + c.get("actual") + "(bgt=" + c.get("budget") + ")")
            .toList());
        List<DaySpendSummary> peak = computeTopSpendingDays(
            txs.stream().filter(t -> "EXPENSE".equalsIgnoreCase(t.getType())).toList(), 3);
        snap.put("peakDays", peak.stream().map(d -> d.date() + ":" + d.total() + "(" + d.topCategory() + ")").toList());
        snap.put("topEntries", txs.stream()
            .filter(t -> "EXPENSE".equalsIgnoreCase(t.getType()))
            .sorted((a, b) -> b.getAmount().compareTo(a.getAmount()))
            .limit(8)
            .map(t -> t.getTxDate() + "|" + t.getCategoryName() + "|" + t.getAmount() + "|" + (t.getDescription() != null ? t.getDescription().replace("|", " ") : ""))
            .toList());
        return snap;
    }

    @SuppressWarnings("unchecked")
    private String answerComparisonWithLocalSmartEngine(
            String ownerScope,
            Map<String, Object> mA,
            List<FinanceTransaction> txA,
            Map<String, Object> mB,
            List<FinanceTransaction> txB) {
        String scopeLabel = isAllOwners(ownerScope) ? "Combined Household" : ownerScope + "'s Ledger";
        String lblA = mA.get("monthName") + " " + mA.get("year");
        String lblB = mB.get("monthName") + " " + mB.get("year");
        BigDecimal expA = toDecimalOrZero(mA.get("totalExpense"));
        BigDecimal expB = toDecimalOrZero(mB.get("totalExpense"));
        BigDecimal diff = expB.subtract(expA);
        String dir = diff.compareTo(BigDecimal.ZERO) > 0 ? "higher" : (diff.compareTo(BigDecimal.ZERO) < 0 ? "lower" : "same");

        StringBuilder sb = new StringBuilder(String.format(
            "Comparison: %s vs %s (%s)\n• %s: %s (%s entries)\n• %s: %s (%s entries)\n• Difference: %s is %s %s than %s.\n\nCategory shifts:",
            lblA, lblB, scopeLabel,
            lblA, inr(expA), mA.get("txCount"),
            lblB, inr(expB), mB.get("txCount"),
            lblB, inr(diff.abs()), dir, lblA
        ));

        Map<String, BigDecimal> catA = new LinkedHashMap<>();
        Map<String, BigDecimal> catB = new LinkedHashMap<>();
        ((List<Map<String, Object>>) mA.getOrDefault("categories", List.of())).stream()
            .filter(c -> "EXPENSE".equals(c.get("type")))
            .forEach(c -> catA.put(Objects.toString(c.get("name"), "Other"), toDecimalOrZero(c.get("actual"))));
        ((List<Map<String, Object>>) mB.getOrDefault("categories", List.of())).stream()
            .filter(c -> "EXPENSE".equals(c.get("type")))
            .forEach(c -> catB.put(Objects.toString(c.get("name"), "Other"), toDecimalOrZero(c.get("actual"))));

        Set<String> allCatNames = new LinkedHashSet<>();
        allCatNames.addAll(catA.keySet());
        allCatNames.addAll(catB.keySet());
        for (String name : allCatNames) {
            BigDecimal a = catA.getOrDefault(name, BigDecimal.ZERO);
            BigDecimal b = catB.getOrDefault(name, BigDecimal.ZERO);
            if (a.compareTo(BigDecimal.ZERO) == 0 && b.compareTo(BigDecimal.ZERO) == 0) continue;
            BigDecimal d = b.subtract(a);
            sb.append(String.format("\n• %s: %s → %s (%s%s)", name, inr(a), inr(b), d.compareTo(BigDecimal.ZERO) >= 0 ? "+" : "-", inr(d.abs())));
        }
        return sb.toString().trim();
    }

    public String buildFullLedgerContextJson(String ownerScope, LocalDate today, List<FinanceTransaction> allTxs, String scopeName) {
        BigDecimal totalExp = BigDecimal.ZERO;
        BigDecimal totalInc = BigDecimal.ZERO;
        BigDecimal totalSav = BigDecimal.ZERO;
        LocalDate minDate = null;
        LocalDate maxDate = null;

        Map<Integer, BigDecimal[]> byYear = new TreeMap<>();
        Map<YearMonth, BigDecimal[]> byMonth = new TreeMap<>();
        Map<String, List<FinanceTransaction>> expByCat = new LinkedHashMap<>();
        Map<String, BigDecimal> paymentSplit = new LinkedHashMap<>();
        Map<String, BigDecimal[]> descRollup = new HashMap<>();
        List<FinanceTransaction> allExpenses = new ArrayList<>();

        for (FinanceTransaction t : allTxs) {
            LocalDate d = t.getTxDate();
            if (d != null) {
                if (minDate == null || d.isBefore(minDate)) minDate = d;
                if (maxDate == null || d.isAfter(maxDate)) maxDate = d;
            }
            String type = t.getType() != null ? t.getType().toUpperCase(Locale.ROOT) : "EXPENSE";
            BigDecimal amt = t.getAmount() != null ? t.getAmount() : BigDecimal.ZERO;
            int idx = "INCOME".equals(type) ? 1 : ("SAVINGS".equals(type) ? 2 : 0);

            if (idx == 0) {
                totalExp = totalExp.add(amt);
                allExpenses.add(t);
                String cat = t.getCategoryName() != null && !t.getCategoryName().isBlank() ? t.getCategoryName().trim() : "Other";
                expByCat.computeIfAbsent(cat, k -> new ArrayList<>()).add(t);
                String pm = t.getPaymentMethod() != null ? t.getPaymentMethod() : "UPI";
                paymentSplit.put(pm, paymentSplit.getOrDefault(pm, BigDecimal.ZERO).add(amt));
                String desc = t.getDescription() != null && !t.getDescription().isBlank() ? t.getDescription().trim() : "Untitled";
                BigDecimal[] ds = descRollup.computeIfAbsent(desc, k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
                ds[0] = ds[0].add(amt);
                ds[1] = ds[1].add(BigDecimal.ONE);
            } else if (idx == 1) {
                totalInc = totalInc.add(amt);
            } else {
                totalSav = totalSav.add(amt);
            }

            if (d != null) {
                BigDecimal[] ys = byYear.computeIfAbsent(d.getYear(), k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO});
                ys[idx] = ys[idx].add(amt);
                ys[3] = ys[3].add(BigDecimal.ONE);

                YearMonth ym = YearMonth.from(d);
                BigDecimal[] ms = byMonth.computeIfAbsent(ym, k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO});
                ms[idx] = ms[idx].add(amt);
                ms[3] = ms[3].add(BigDecimal.ONE);
            }
        }

        // Compact merged category summary (case-insensitive normalized)
        Map<String, List<FinanceTransaction>> normCat = new LinkedHashMap<>();
        Map<String, String> catDisplay = new LinkedHashMap<>();
        expByCat.forEach((name, list) -> {
            String key = name.toLowerCase(Locale.ROOT);
            catDisplay.putIfAbsent(key, name);
            normCat.computeIfAbsent(key, k -> new ArrayList<>()).addAll(list);
        });

        final BigDecimal finalTotalExp = totalExp;
        List<String> catLines = normCat.entrySet().stream()
            .map(e -> {
                BigDecimal sum = e.getValue().stream().map(FinanceTransaction::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
                List<DaySpendSummary> pk = computeTopSpendingDays(e.getValue(), 1);
                String pkStr = pk.isEmpty() ? "" : "|peak=" + pk.get(0).date() + ":" + pk.get(0).total();
                double share = finalTotalExp.compareTo(BigDecimal.ZERO) > 0
                    ? Math.round((sum.doubleValue() / finalTotalExp.doubleValue()) * 1000.0) / 10.0
                    : 0.0;
                return Map.entry(sum, catDisplay.get(e.getKey()) + "=" + sum + "(" + share + "%," + e.getValue().size() + "tx)" + pkStr);
            })
            .sorted((a, b) -> b.getKey().compareTo(a.getKey()))
            .map(Map.Entry::getValue)
            .toList();

        List<DaySpendSummary> topDays = computeTopSpendingDays(allExpenses, 5);
        List<String> topExpenses = allExpenses.stream()
            .sorted((a, b) -> b.getAmount().compareTo(a.getAmount()))
            .limit(15)
            .map(t -> t.getTxDate() + "|" + t.getCategoryName() + "|" + t.getAmount() + "|" + t.getPaymentMethod() + "|" + (t.getDescription() != null ? t.getDescription().replace("|", " ") : ""))
            .toList();
        List<String> topDescriptions = descRollup.entrySet().stream()
            .sorted((a, b) -> b.getValue()[0].compareTo(a.getValue()[0]))
            .limit(10)
            .map(e -> e.getKey() + "=" + e.getValue()[0] + "(" + e.getValue()[1].intValue() + "x)")
            .toList();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("todayIST", today.toString());
        payload.put("scope", scopeName);
        payload.put("activeScope", isAllOwners(ownerScope) ? "Combined Household" : ownerScope);
        payload.put("dateRange", (minDate != null ? minDate + " to " + maxDate : "No entries") + " (" + allTxs.size() + " total entries)");
        payload.put("allTimeTotals", Map.of(
            "expense", totalExp,
            "income", totalInc,
            "savings", totalSav,
            "netCashflow", totalInc.subtract(totalExp)
        ));
        payload.put("byYear", byYear.entrySet().stream()
            .map(e -> e.getKey() + ":exp=" + e.getValue()[0] + ",inc=" + e.getValue()[1] + ",sav=" + e.getValue()[2] + ",tx=" + e.getValue()[3].intValue())
            .toList());
        Map<String, String> categoryByMonth = new LinkedHashMap<>();
        normCat.entrySet().stream()
            .sorted((a, b) -> {
                BigDecimal sa = a.getValue().stream().map(FinanceTransaction::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
                BigDecimal sb = b.getValue().stream().map(FinanceTransaction::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
                return sb.compareTo(sa);
            })
            .forEach(e -> {
                Map<YearMonth, BigDecimal> perM = new TreeMap<>();
                for (FinanceTransaction t : e.getValue()) {
                    if (t.getTxDate() == null) continue;
                    YearMonth ym = YearMonth.from(t.getTxDate());
                    perM.put(ym, perM.getOrDefault(ym, BigDecimal.ZERO).add(t.getAmount()));
                }
                Map.Entry<YearMonth, BigDecimal> peak = perM.entrySet().stream()
                    .max(Map.Entry.comparingByValue())
                    .orElse(null);
                String monthlyList = String.join(", ", perM.entrySet().stream()
                    .map(me -> me.getKey() + ":" + me.getValue())
                    .toList());
                if (peak != null) {
                    monthlyList += " | HIGHEST_MONTH=" + peak.getKey() + "(" + peak.getKey().getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " " + peak.getKey().getYear() + "):" + peak.getValue();
                }
                categoryByMonth.put(catDisplay.get(e.getKey()), monthlyList);
            });

        payload.put("byMonthTotalAllCategories", byMonth.entrySet().stream()
            .map(e -> e.getKey() + ":allCatExp=" + e.getValue()[0] + ",inc=" + e.getValue()[1] + ",sav=" + e.getValue()[2] + ",tx=" + e.getValue()[3].intValue())
            .toList());
        payload.put("byCategoryAllTime", catLines);
        payload.put("categoryByMonth", categoryByMonth);
        payload.put("paymentSplit", paymentSplit);
        payload.put("peakSpendingDays", topDays.stream().map(d -> d.date() + "(" + dayName(d.date()) + "):" + d.total() + "/" + d.count() + "tx/top=" + d.topCategory()).toList());
        payload.put("topExpenses", topExpenses);
        payload.put("topDescriptions", topDescriptions);
        payload.put("recentEntries", allTxs.stream().limit(20).map(t ->
            t.getTxDate() + "|" + t.getCategoryName() + "|" + t.getAmount() + "|" + t.getType() + "|" +
            (t.getDescription() != null ? t.getDescription().replace("|", " ") : "")
        ).toList());
        return toJsonSafe(payload);
    }

    private String answerFullLedgerWithLocalSmartEngine(
            String question,
            String ownerScope,
            LocalDate today,
            List<FinanceTransaction> allTxs,
            List<Map<String, String>> history) {

        String scopeLabel = isAllOwners(ownerScope) ? "Combined Household" : ownerScope + "'s Ledger";
        if (allTxs.isEmpty()) {
            return "No transactions recorded yet in Full Ledger for " + scopeLabel + ".";
        }

        String qRaw = question.toLowerCase(Locale.ROOT);
        Integer requestedN = extractRequestedCount(qRaw);
        int topN = requestedN != null ? requestedN : 10;

        BigDecimal totalExp = BigDecimal.ZERO;
        BigDecimal totalInc = BigDecimal.ZERO;
        BigDecimal totalSav = BigDecimal.ZERO;
        Map<YearMonth, BigDecimal> monthExp = new TreeMap<>();
        Map<String, List<FinanceTransaction>> expByNormCat = new LinkedHashMap<>();
        Map<String, String> catDisplay = new LinkedHashMap<>();
        Map<String, BigDecimal> paySplit = new LinkedHashMap<>();
        List<FinanceTransaction> expenses = new ArrayList<>();

        for (FinanceTransaction t : allTxs) {
            BigDecimal amt = t.getAmount() != null ? t.getAmount() : BigDecimal.ZERO;
            String type = t.getType() != null ? t.getType().toUpperCase(Locale.ROOT) : "EXPENSE";
            if ("INCOME".equals(type)) {
                totalInc = totalInc.add(amt);
            } else if ("SAVINGS".equals(type)) {
                totalSav = totalSav.add(amt);
            } else {
                totalExp = totalExp.add(amt);
                expenses.add(t);
                if (t.getTxDate() != null) {
                    YearMonth ym = YearMonth.from(t.getTxDate());
                    monthExp.put(ym, monthExp.getOrDefault(ym, BigDecimal.ZERO).add(amt));
                }
                String cn = t.getCategoryName() != null && !t.getCategoryName().isBlank() ? t.getCategoryName().trim() : "Other";
                String key = cn.toLowerCase(Locale.ROOT);
                catDisplay.putIfAbsent(key, cn);
                expByNormCat.computeIfAbsent(key, k -> new ArrayList<>()).add(t);
                String pm = t.getPaymentMethod() != null ? t.getPaymentMethod() : "UPI";
                paySplit.put(pm, paySplit.getOrDefault(pm, BigDecimal.ZERO).add(amt));
            }
        }

        // Category-specific lookup across all time (including exact per-month breakdown & highest month)
        for (String key : expByNormCat.keySet()) {
            if (Pattern.compile("\\b" + Pattern.quote(key) + "\\b").matcher(qRaw).find()) {
                List<FinanceTransaction> catList = expByNormCat.get(key);
                BigDecimal sum = catList.stream().map(FinanceTransaction::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
                Map<YearMonth, BigDecimal> perMonth = new TreeMap<>();
                for (FinanceTransaction ct : catList) {
                    if (ct.getTxDate() == null) continue;
                    YearMonth ym = YearMonth.from(ct.getTxDate());
                    perMonth.put(ym, perMonth.getOrDefault(ym, BigDecimal.ZERO).add(ct.getAmount()));
                }
                Map.Entry<YearMonth, BigDecimal> peakMonth = perMonth.entrySet().stream()
                    .max(Map.Entry.comparingByValue())
                    .orElse(null);

                List<DaySpendSummary> peak = computeTopSpendingDays(catList, 3);
                StringBuilder sb = new StringBuilder(String.format("%s — Full Ledger (%s)\n• Total Spent: %s across %d entries\n",
                    catDisplay.get(key), scopeLabel, inr(sum), catList.size()));
                if (peakMonth != null) {
                    sb.append(String.format("• Highest month: %s %d (%s)\n",
                        peakMonth.getKey().getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH),
                        peakMonth.getKey().getYear(),
                        inr(peakMonth.getValue())));
                    sb.append("By month: ").append(String.join(", ", perMonth.entrySet().stream()
                        .map(me -> me.getKey() + ": " + inr(me.getValue()))
                        .toList())).append("\n");
                }
                sb.append("Peak spending day(s):\n");
                for (int i = 0; i < peak.size(); i++) {
                    DaySpendSummary d = peak.get(i);
                    sb.append(String.format("%d. %s (%s) — %s (%d entries)\n", i + 1, d.date(), dayName(d.date()), inr(d.total()), d.count()));
                }
                return sb.toString().trim();
            }
        }

        if (qRaw.contains("compare") || qRaw.contains("months") || qRaw.contains("monthly")) {
            StringBuilder sb = new StringBuilder(String.format("Monthly Spending Trend — Full Ledger (%s):\n", scopeLabel));
            monthExp.forEach((ym, amt) -> sb.append(String.format("• %s: %s\n", ym, inr(amt))));
            return sb.toString().trim();
        }
        if (qRaw.contains("payment") || qRaw.contains("mode") || qRaw.contains("upi") || qRaw.contains("cash") || qRaw.contains("card")) {
            StringBuilder sb = new StringBuilder(String.format("All-Time Payment Mode Split (%s):\n", scopeLabel));
            paySplit.forEach((mode, amt) -> sb.append(String.format("• %s: %s\n", mode.replace("_", " "), inr(amt))));
            return sb.toString().trim();
        }
        if (qRaw.contains("top") || qRaw.contains("largest") || qRaw.contains("biggest") || qRaw.contains("day") || qRaw.contains("highest")) {
            List<String> sections = new ArrayList<>();
            if (qRaw.contains("day") || qRaw.contains("date")) {
                sections.add(buildPeakDaysSection(expenses, "All Time", scopeLabel, 5));
            }
            sections.add(buildTopEntriesSection(expenses, "All Time", scopeLabel, topN, null));
            return String.join("\n\n", sections);
        }

        List<Map.Entry<String, BigDecimal>> topCats = expByNormCat.entrySet().stream()
            .map(e -> Map.entry(catDisplay.get(e.getKey()), e.getValue().stream().map(FinanceTransaction::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add)))
            .sorted((a, b) -> b.getValue().compareTo(a.getValue()))
            .limit(5)
            .toList();

        StringBuilder sb = new StringBuilder(String.format(
            "Full Ledger Summary (%s · %d entries)\n• All-Time Expense: %s\n• All-Time Income: %s\n• All-Time Savings: %s\n• Active Months: %d\n\nTop Categories:\n",
            scopeLabel, allTxs.size(), inr(totalExp), inr(totalInc), inr(totalSav), monthExp.size()
        ));
        for (int i = 0; i < topCats.size(); i++) {
            sb.append(String.format("%d. %s — %s\n", i + 1, topCats.get(i).getKey(), inr(topCats.get(i).getValue())));
        }
        return sb.toString().trim();
    }

    private FinanceCategory findBestCategory(String candidateName, String rawText, String preferredType, List<FinanceCategory> ownCats) {
        if (ownCats.isEmpty()) return null;
        String cand = safeTrim(candidateName).toLowerCase(Locale.ROOT);
        String text = safeTrim(rawText).toLowerCase(Locale.ROOT);

        // Exact name match
        for (FinanceCategory c : ownCats) {
            if (!cand.isEmpty() && c.getName().trim().equalsIgnoreCase(cand)) {
                return c;
            }
        }
        // Name contained inside description/rawText
        for (FinanceCategory c : ownCats) {
            String cn = c.getName().trim().toLowerCase(Locale.ROOT);
            if (!cn.isEmpty() && (text.contains(cn) || cand.contains(cn))) {
                return c;
            }
        }
        // Keyword synonym mapping for common Indian spending terms
        Map<String, List<String>> synonyms = Map.of(
            "food", List.of("lunch", "dinner", "breakfast", "tea", "coffee", "chai", "snack", "biryani", "zomato", "swiggy", "restaurant", "cafe", "tiffin", "meal"),
            "auto", List.of("auto", "rickshaw", "toto", "cab", "uber", "ola", "rapido", "bus", "metro", "office commute", "commute"),
            "travel", List.of("train", "flight", "irctc", "ticket", "trip", "hotel", "fuel", "petrol", "diesel"),
            "flat", List.of("grocery", "groceries", "vegetable", "veggies", "milk", "atta", "bread", "rice", "egg", "chicken", "fish", "mart", "blinkit", "zepto", "instamart"),
            "home", List.of("rent", "house", "maid", "cook", "maintenance", "furniture"),
            "utilities", List.of("electricity", "electric", "wifi", "broadband", "recharge", "mobile", "gas", "cylinder", "water bill", "bill"),
            "entertainment", List.of("movie", "cinema", "netflix", "spotify", "outing", "party", "game"),
            "personal items", List.of("shirt", "shoes", "clothes", "amazon", "flipkart", "myntra", "shampoo", "skincare", "haircut", "salon"),
            "salary", List.of("salary", "stipend", "payroll", "paycheck", "bonus")
        );

        for (Map.Entry<String, List<String>> entry : synonyms.entrySet()) {
            boolean kwHit = entry.getValue().stream().anyMatch(kw -> text.contains(kw) || cand.contains(kw));
            if (kwHit) {
                for (FinanceCategory c : ownCats) {
                    if (c.getName().toLowerCase(Locale.ROOT).contains(entry.getKey())) {
                        return c;
                    }
                }
            }
        }

        // Default fallback matching preferredType
        return ownCats.stream()
            .filter(c -> preferredType.equalsIgnoreCase(c.getType()))
            .findFirst()
            .orElse(ownCats.get(0));
    }

    private Map<String, Object> chatResponse(
            String reply, String provider, String model, boolean usedCloudAi, String actorName, String fallbackNote, String detectedScope, boolean autoDetected) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("reply", reply);
        out.put("provider", provider);
        out.put("model", model);
        out.put("usedCloudAi", usedCloudAi);
        out.put("remainingToday", Math.max(0, dailyLimitPerUser - getQuotaUsed(actorName)));
        out.put("detectedScope", detectedScope);
        out.put("autoDetected", autoDetected);
        if (fallbackNote != null) {
            out.put("notice", fallbackNote);
        }
        return out;
    }

    private int getQuotaUsed(String username) {
        LocalDate today = LocalDate.now(IST);
        QuotaBucket b = quotas.get(username.toLowerCase(Locale.ROOT));
        if (b == null || !today.equals(b.day())) return 0;
        return b.used();
    }

    private void incrementQuota(String username) {
        LocalDate today = LocalDate.now(IST);
        String key = username.toLowerCase(Locale.ROOT);
        quotas.compute(key, (k, existing) -> {
            if (existing == null || !today.equals(existing.day())) {
                return new QuotaBucket(today, 1);
            }
            return new QuotaBucket(today, existing.used() + 1);
        });
    }

    private String extractText(JsonNode contentNode) {
        if (contentNode.isString()) return contentNode.stringValue();
        return contentNode.asString("");
    }

    private String toJsonSafe(Object obj) {
        try {
            return mapper.writeValueAsString(obj);
        } catch (Exception e) {
            return "{}";
        }
    }

    private static boolean isAllOwners(String owner) {
        return owner == null || owner.isBlank() || "ALL".equalsIgnoreCase(owner.trim());
    }

    private static String normalizeTxType(String raw) {
        String u = safeTrim(raw).toUpperCase(Locale.ROOT);
        return ("INCOME".equals(u) || "SAVINGS".equals(u)) ? u : "EXPENSE";
    }

    private static String normalizePaymentMethod(String raw) {
        String u = safeTrim(raw).toUpperCase(Locale.ROOT).replace(" ", "_");
        return switch (u) {
            case "CASH", "CARD", "BANK_TRANSFER", "WALLET", "UPI" -> u;
            case "BANK" -> "BANK_TRANSFER";
            default -> "UPI";
        };
    }

    private static int monthNum(String abbr) {
        String k = abbr.toLowerCase(Locale.ROOT).substring(0, 3);
        for (Month m : Month.values()) {
            if (m.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).toLowerCase(Locale.ROOT).equals(k)) {
                return m.getValue();
            }
        }
        return -1;
    }

    private static LocalDate safeDate(int y, int m, int d, LocalDate fallback) {
        try {
            return LocalDate.of(y, m, Math.min(d, YearMonth.of(y, m).lengthOfMonth()));
        } catch (Exception e) {
            return fallback;
        }
    }

    private static LocalDate parseSafeIsoDate(String raw, LocalDate fallback) {
        if (isBlank(raw)) return fallback;
        try {
            return LocalDate.parse(raw.trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    private static BigDecimal toDecimal(Object v) {
        if (v == null) return null;
        try {
            return new BigDecimal(v.toString().replace(",", "").trim());
        } catch (Exception e) {
            return null;
        }
    }

    private static BigDecimal toDecimalOrZero(Object v) {
        BigDecimal d = toDecimal(v);
        return d != null ? d : BigDecimal.ZERO;
    }

    private static String inr(BigDecimal val) {
        if (val == null) return "₹0";
        return String.format("₹%,.0f", val.doubleValue());
    }

    private static String safeTrim(String s) {
        return s == null ? "" : s.trim();
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static String shortMsg(Exception e) {
        String m = e.getMessage();
        return (m == null || m.isBlank()) ? e.getClass().getSimpleName() : (m.length() > 60 ? m.substring(0, 60) : m);
    }
}
