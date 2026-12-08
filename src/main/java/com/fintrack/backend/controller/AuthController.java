package com.fintrack.backend.controller;

import com.fintrack.backend.security.AuthTokenService;
import com.fintrack.backend.service.FinanceSeedService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api")
@CrossOrigin(origins = "*")
public class AuthController {

    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private BCryptPasswordEncoder passwordEncoder;
    @Autowired private FinanceSeedService seedService;
    @Autowired private AuthTokenService authTokenService;

    @GetMapping("/ping")
    public ResponseEntity<String> ping() {
        return ResponseEntity.ok("ok");
    }

    @GetMapping("/health")
    public ResponseEntity<?> health() {
        try {
            Integer one = jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            return ResponseEntity.ok(Map.of("status", "UP", "db", one != null && one == 1 ? "CONNECTED" : "UNKNOWN"));
        } catch (Exception e) {
            return ResponseEntity.status(503).body(Map.of("status", "DOWN", "error", e.getMessage()));
        }
    }

    @GetMapping("/auth/users")
    public ResponseEntity<?> listProfiles() {
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, name, role, email FROM users WHERE name IS NOT NULL AND TRIM(name) <> '' ORDER BY id ASC"
            );
            return ResponseEntity.ok(rows);
        } catch (Exception e) {
            return ResponseEntity.ok(List.of(
                Map.of("id", 1L, "name", "Soham", "role", "ADMIN", "email", "chatterjeesoham6@gmail.com")
            ));
        }
    }

    @PostMapping("/auth/login")
    public ResponseEntity<?> login(@RequestBody Map<String, String> payload) {
        String identifier = payload.get("email");
        if (identifier == null || identifier.isBlank()) {
            identifier = payload.get("identifier");
        }
        String password = payload.get("password");

        if (identifier == null || identifier.isBlank() || password == null || password.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "Email/name and password are required"));
        }

        String idClean = identifier.trim();
        String passClean = password.trim();

        List<Map<String, Object>> users = jdbcTemplate.queryForList(
            "SELECT id, name, role, email, password FROM users WHERE LOWER(TRIM(email)) = LOWER(?) OR LOWER(TRIM(name)) = LOWER(?) LIMIT 1",
            idClean, idClean
        );

        if (users.isEmpty()) {
            return ResponseEntity.status(401).body(Map.of("message", "Account not found"));
        }

        Map<String, Object> user = users.get(0);
        String stored = user.get("password") != null ? user.get("password").toString() : "";
        boolean valid = stored.startsWith("$2")
            ? passwordEncoder.matches(passClean, stored)
            : stored.equals(passClean);

        if (!valid) {
            return ResponseEntity.status(401).body(Map.of("message", "Invalid password"));
        }

        String name = user.get("name") != null ? user.get("name").toString() : "Soham";
        String role = user.get("role") != null ? user.get("role").toString() : "USER";
        String email = user.get("email") != null ? user.get("email").toString() : "";
        Long id = ((Number) user.get("id")).longValue();
        seedService.ensureUserInitialized(name, "Soham".equalsIgnoreCase(name));

        String token = authTokenService.issueToken(id, name, role, email);

        Map<String, Object> safeUser = new LinkedHashMap<>();
        safeUser.put("id", id);
        safeUser.put("name", name);
        safeUser.put("role", role);
        safeUser.put("email", email);
        safeUser.put("token", token);
        return ResponseEntity.ok(safeUser);
    }
}
