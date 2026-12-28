package com.fintrack.backend.controller;

import com.fintrack.backend.security.AuthTokenService;
import com.fintrack.backend.service.FinanceAiService;
import com.fintrack.backend.service.FinanceSeedService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/ai")
@CrossOrigin(origins = "*", allowedHeaders = "*")
public class AiController {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @Autowired private FinanceAiService aiService;
    @Autowired private FinanceSeedService seedService;
    @Autowired private AuthTokenService authTokenService;

    @GetMapping("/status")
    public Map<String, Object> status(HttpServletRequest request) {
        AuthTokenService.AuthenticatedUser actor = authTokenService.requireUser(request);
        return aiService.getStatus(actor.name());
    }

    @PostMapping("/chat")
    @SuppressWarnings("unchecked")
    public ResponseEntity<?> chat(HttpServletRequest request, @RequestBody Map<String, Object> payload) {
        AuthTokenService.AuthenticatedUser actor = authTokenService.requireUser(request);
        String owner = payload.get("owner") != null ? payload.get("owner").toString().trim() : actor.name();
        seedService.ensureUserInitialized(owner, "Soham".equalsIgnoreCase(owner));

        LocalDate now = LocalDate.now(IST);
        int year = payload.get("year") != null ? Integer.parseInt(payload.get("year").toString()) : now.getYear();
        int month = payload.get("month") != null ? Integer.parseInt(payload.get("month").toString()) : now.getMonthValue();
        String message = payload.get("message") != null ? payload.get("message").toString() : "";
        String dataScope = payload.get("dataScope") != null ? payload.get("dataScope").toString() : "MONTH";
        List<Map<String, String>> history = payload.get("history") instanceof List<?> list
            ? (List<Map<String, String>>) list
            : List.of();

        try {
            return ResponseEntity.ok(aiService.chat(actor.name(), owner, year, month, message, history, dataScope));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    @PostMapping("/parse-entry")
    public ResponseEntity<?> parseEntry(HttpServletRequest request, @RequestBody Map<String, Object> payload) {
        AuthTokenService.AuthenticatedUser actor = authTokenService.requireUser(request);
        seedService.ensureUserInitialized(actor.name(), "Soham".equalsIgnoreCase(actor.name()));

        String text = payload.get("text") != null ? payload.get("text").toString() : "";
        String defaultDate = payload.get("defaultDate") != null ? payload.get("defaultDate").toString() : null;

        try {
            return ResponseEntity.ok(aiService.parseEntry(actor.name(), text, defaultDate));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }
}
