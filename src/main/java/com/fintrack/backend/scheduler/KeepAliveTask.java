package com.fintrack.backend.scheduler;

import com.fintrack.backend.service.FinanceServerConfigService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

@Component
public class KeepAliveTask {

    private static final Logger logger = LoggerFactory.getLogger(KeepAliveTask.class);
    private final RestTemplate restTemplate = new RestTemplate();

    @Autowired
    private FinanceServerConfigService serverConfigService;

    @Value("${RENDER_EXTERNAL_URL:}")
    private String renderExternalUrl;

    @Value("${KEEPALIVE_URL:https://ledgerflow-finance-backend.onrender.com}")
    private String fallbackUrl;

    // Ping the blank /api/ping endpoint every 10 minutes (600,000 ms) ONLY if this instance is active ('Y').
    // Standby servers marked 'N' in fin_server_config skip pinging so Render sleeps them and saves 750h/mo quota.
    @Scheduled(fixedRate = 600000, initialDelay = 120000)
    public void pingSelf() {
        String base = (renderExternalUrl != null && !renderExternalUrl.isBlank())
            ? renderExternalUrl.trim()
            : fallbackUrl.trim();
        if (serverConfigService != null && !serverConfigService.shouldKeepAlive(base)) {
            logger.info("Keep-alive skipped: {} is marked standby ('N') in fin_server_config", base);
            return;
        }
        String url = base.replaceAll("/$", "") + "/api/ping";
        try {
            logger.info("Keep-alive ping to: {}", url);
            restTemplate.getForObject(url, String.class);
        } catch (Exception e) {
            logger.warn("Keep-alive ping failed for {}: {}", url, e.getMessage());
        }
    }
}
