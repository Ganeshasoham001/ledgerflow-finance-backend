package com.fintrack.backend.service;

import com.fintrack.backend.model.FinanceServerConfig;
import com.fintrack.backend.repository.FinanceServerConfigRepository;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

@Service
public class FinanceServerConfigService {

    private static final String DEFAULT_SERVER_1_URL = "https://ledgerflow-finance-backend.onrender.com/api";
    private static final String DEFAULT_SERVER_2_URL = "https://ledgerflow-finance-backend-223y.onrender.com/api";

    private final FinanceServerConfigRepository repo;
    private final String defaultServer1Url;
    private final String defaultServer2Url;

    @Autowired
    public FinanceServerConfigService(
            FinanceServerConfigRepository repo,
            @Value("${SERVER_1_URL:" + DEFAULT_SERVER_1_URL + "}") String defaultServer1Url,
            @Value("${SERVER_2_URL:" + DEFAULT_SERVER_2_URL + "}") String defaultServer2Url) {
        this.repo = repo;
        this.defaultServer1Url = normalizeApiUrlOrEmpty(defaultServer1Url);
        this.defaultServer2Url = normalizeApiUrlOrEmpty(defaultServer2Url);
    }

    @PostConstruct
    @Transactional
    public void ensureDefaultServersSeeded() {
        List<FinanceServerConfig> existing = repo.findAllByOrderByIdAsc();
        if (!existing.isEmpty()) {
            return;
        }
        FinanceServerConfig s1 = new FinanceServerConfig();
        s1.setServerName("server 1");
        s1.setUrl(defaultServer1Url.isEmpty() ? DEFAULT_SERVER_1_URL : defaultServer1Url);
        s1.setIsActive("Y");
        s1.setUpdatedAt(Instant.now());
        repo.save(s1);

        FinanceServerConfig s2 = new FinanceServerConfig();
        s2.setServerName("server 2");
        s2.setUrl(defaultServer2Url);
        s2.setIsActive("N");
        s2.setUpdatedAt(Instant.now());
        repo.save(s2);
    }

    public List<FinanceServerConfig> listServers() {
        List<FinanceServerConfig> rows = repo.findAllByOrderByIdAsc();
        for (FinanceServerConfig row : rows) {
            row.setIsActive(normalizeFlag(row.getIsActive()));
        }
        return rows;
    }

    public Optional<FinanceServerConfig> findActiveServer(List<FinanceServerConfig> rows) {
        return rows.stream()
            .filter(r -> "Y".equals(normalizeFlag(r.getIsActive())) && r.getUrl() != null && !r.getUrl().isBlank())
            .max(Comparator
                .comparing((FinanceServerConfig r) -> r.getUpdatedAt() != null ? r.getUpdatedAt() : Instant.EPOCH)
                .thenComparing(r -> r.getId() != null ? r.getId() : 0L));
    }

    @Transactional
    public FinanceServerConfig updateServer(Long id, String serverName, String rawUrl, String isActive) {
        FinanceServerConfig row = repo.findById(id)
            .orElseThrow(() -> new IllegalArgumentException("Server entry not found: id=" + id));

        if (serverName != null && !serverName.isBlank()) {
            row.setServerName(serverName.trim());
        }

        if (rawUrl != null) {
            String trimmed = rawUrl.trim();
            if (trimmed.isEmpty()) {
                if ("Y".equals(normalizeFlag(isActive != null ? isActive : row.getIsActive()))) {
                    throw new IllegalArgumentException("Active server URL cannot be empty.");
                }
                row.setUrl("");
            } else {
                row.setUrl(validateAndNormalizeApiUrl(trimmed));
            }
        }

        if (isActive != null && !isActive.isBlank()) {
            String flag = normalizeFlag(isActive);
            if ("Y".equals(flag)) {
                if (row.getUrl() == null || row.getUrl().isBlank()) {
                    throw new IllegalArgumentException("Please save a valid Render backend URL before activating " + row.getServerName() + ".");
                }
                activateInternal(row);
                return row;
            } else {
                row.setIsActive("N");
            }
        }

        row.setUpdatedAt(Instant.now());
        return repo.save(row);
    }

    @Transactional
    public FinanceServerConfig activateServer(Long id) {
        FinanceServerConfig target = repo.findById(id)
            .orElseThrow(() -> new IllegalArgumentException("Server entry not found: id=" + id));
        if (target.getUrl() == null || target.getUrl().isBlank()) {
            throw new IllegalArgumentException("Please save a valid Render backend URL for " + target.getServerName() + " before activating it.");
        }
        activateInternal(target);
        return target;
    }

    private void activateInternal(FinanceServerConfig target) {
        Instant now = Instant.now();
        List<FinanceServerConfig> all = repo.findAllByOrderByIdAsc();
        for (FinanceServerConfig row : all) {
            if (row.getId().equals(target.getId())) {
                row.setIsActive("Y");
            } else {
                row.setIsActive("N");
            }
            row.setUpdatedAt(now);
            repo.save(row);
        }
        target.setIsActive("Y");
        target.setUpdatedAt(now);
    }

    /**
     * Standby servers marked 'N' in fin_server_config skip self-pings so Render puts them
     * to sleep after 15 minutes idle, preserving the 750h/month free-tier allowance.
     */
    public boolean shouldKeepAlive(String selfBaseUrl) {
        if (selfBaseUrl == null || selfBaseUrl.isBlank()) return true;
        String selfOrigin = normalizeOrigin(selfBaseUrl);
        try {
            List<FinanceServerConfig> rows = listServers();
            Optional<FinanceServerConfig> activeOpt = findActiveServer(rows);
            if (activeOpt.isEmpty()) {
                return true;
            }
            String activeOrigin = normalizeOrigin(activeOpt.get().getUrl());
            if (selfOrigin.equalsIgnoreCase(activeOrigin)) {
                return true;
            }
            // Only stand down if this instance is explicitly listed as an inactive ('N') server
            boolean listedAsStandby = rows.stream()
                .anyMatch(r -> r.getUrl() != null && !r.getUrl().isBlank()
                    && normalizeOrigin(r.getUrl()).equalsIgnoreCase(selfOrigin)
                    && "N".equals(normalizeFlag(r.getIsActive())));
            return !listedAsStandby;
        } catch (Exception ignored) {
            // If DB check transiently fails, keep current instance responsive.
            return true;
        }
    }

    public static String normalizeFlag(String raw) {
        if (raw == null) return "N";
        String s = raw.trim();
        return ("Y".equalsIgnoreCase(s) || "TRUE".equalsIgnoreCase(s) || "1".equals(s)) ? "Y" : "N";
    }

    public static String validateAndNormalizeApiUrl(String raw) {
        String cleaned = normalizeApiUrlOrEmpty(raw);
        if (cleaned.isEmpty()) {
            throw new IllegalArgumentException("URL cannot be empty.");
        }
        String lower = cleaned.toLowerCase();
        boolean allowed = lower.startsWith("https://")
            || lower.startsWith("http://localhost")
            || lower.startsWith("http://127.0.0.1");
        if (!allowed) {
            throw new IllegalArgumentException("Server URL must start with https:// (or http://localhost for local dev).");
        }
        return cleaned;
    }

    public static String normalizeApiUrlOrEmpty(String raw) {
        if (raw == null) return "";
        String s = raw.trim().replaceAll("/+$", "");
        if (s.isEmpty()) return "";
        if (!s.toLowerCase().endsWith("/api")) {
            s = s + "/api";
        }
        return s;
    }

    public static String normalizeOrigin(String raw) {
        if (raw == null) return "";
        String s = raw.trim().replaceAll("/+$", "");
        if (s.toLowerCase().endsWith("/api")) {
            s = s.substring(0, s.length() - 4);
        }
        return s.replaceAll("/+$", "");
    }
}
