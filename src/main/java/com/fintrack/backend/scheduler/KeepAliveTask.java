package com.fintrack.backend.scheduler;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

@Component
public class KeepAliveTask {

    private static final Logger logger = LoggerFactory.getLogger(KeepAliveTask.class);
    private final RestTemplate restTemplate = new RestTemplate();

    @Value("${RENDER_EXTERNAL_URL:}")
    private String renderExternalUrl;

    @Value("${KEEPALIVE_URL:https://ledgerflow-finance-backend.onrender.com}")
    private String fallbackUrl;

    // Ping the blank /api/ping endpoint every 10 minutes (600,000 ms) so Render free tier stays awake
    @Scheduled(fixedRate = 600000, initialDelay = 120000)
    public void pingSelf() {
        String base = (renderExternalUrl != null && !renderExternalUrl.isBlank())
            ? renderExternalUrl.trim()
            : fallbackUrl.trim();
        String url = base.replaceAll("/$", "") + "/api/ping";
        try {
            logger.info("Keep-alive ping to: {}", url);
            restTemplate.getForObject(url, String.class);
        } catch (Exception e) {
            logger.warn("Keep-alive ping failed for {}: {}", url, e.getMessage());
        }
    }
}
