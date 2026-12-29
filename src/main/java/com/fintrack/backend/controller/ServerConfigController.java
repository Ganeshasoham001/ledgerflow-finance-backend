package com.fintrack.backend.controller;

import com.fintrack.backend.model.FinanceServerConfig;
import com.fintrack.backend.security.AuthTokenService;
import com.fintrack.backend.service.FinanceServerConfigService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/servers")
@CrossOrigin(origins = "*", allowedHeaders = "*")
public class ServerConfigController {

    @Autowired private FinanceServerConfigService serverConfigService;
    @Autowired private AuthTokenService authTokenService;

    @Value("${RENDER_EXTERNAL_URL:}")
    private String renderExternalUrl;

    /**
     * Public discovery endpoint so the Login screen and failover probe can detect
     * whichever server row is marked is_active = 'Y' in Supabase (fin_server_config).
     */
    @GetMapping
    public ResponseEntity<?> listServers() {
        return ResponseEntity.ok(buildResponse(null));
    }

    @PutMapping("/{id}")
    public ResponseEntity<?> updateServer(
            HttpServletRequest request,
            @PathVariable Long id,
            @RequestBody Map<String, Object> payload) {
        authTokenService.requireUser(request);
        String serverName = payload.get("serverName") != null ? payload.get("serverName").toString() : null;
        String url = payload.get("url") != null ? payload.get("url").toString() : null;
        String isActive = payload.get("isActive") != null ? payload.get("isActive").toString() : null;
        try {
            FinanceServerConfig updated = serverConfigService.updateServer(id, serverName, url, isActive);
            return ResponseEntity.ok(buildResponse(updated));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    @PutMapping("/{id}/activate")
    public ResponseEntity<?> activateServer(HttpServletRequest request, @PathVariable Long id) {
        authTokenService.requireUser(request);
        try {
            FinanceServerConfig active = serverConfigService.activateServer(id);
            return ResponseEntity.ok(buildResponse(active));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
    }

    private Map<String, Object> buildResponse(FinanceServerConfig updated) {
        List<FinanceServerConfig> servers = serverConfigService.listServers();
        FinanceServerConfig active = serverConfigService.findActiveServer(servers).orElse(null);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("servers", servers);
        body.put("activeServer", active);
        if (updated != null) {
            body.put("updatedServer", updated);
        }
        if (renderExternalUrl != null && !renderExternalUrl.isBlank()) {
            body.put("currentInstanceUrl", FinanceServerConfigService.normalizeApiUrlOrEmpty(renderExternalUrl));
        }
        return body;
    }
}
