package com.company.grc.service;

import com.company.grc.GrcApplication;
import com.company.grc.dto.RpacpcGstDto;
import com.company.grc.dto.RpacpcMsmeDto;
import com.company.grc.dto.RpacpcPanToGstDto;
import com.company.grc.entity.ExternalApiHitLogEntity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

@Service
public class RpacpcApiService {

    private static final String CONSENT_TEXT =
            "I hear by declare my consent agreement for fetching my information via RPACPC API";
    private static final Pattern PAN_PATTERN = Pattern.compile("^[A-Z]{5}[0-9]{4}[A-Z]{1}$");

    @Value("${rpacpc.base-url:https://api.rpacpc.com}")
    private String baseUrl;

    @Value("${rpacpc.gst-endpoint:/services/bv010}")
    private String gstEndpoint;

        @Value("${rpacpc.msme-endpoint:/services/bv008}")
    private String msmeEndpoint;

    @Value("${rpacpc.pan-to-gst-endpoint:/services/bv012}")
    private String panToGstEndpoint;

    @Value("${rpacpc.token:}")
    private String token;

    @Value("${rpacpc.secret-key:}")
    private String secretKey;

    @Value("${rpacpc.daily-limit:50}")
    private int dailyLimit;

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ExternalApiHitLogService apiHitLogService;

    public RpacpcApiService() {
        this(GrcApplication.createRestTemplateWithTimeouts(10_000, 20_000), null);
    }

    public RpacpcApiService(@Qualifier("externalApiRestTemplate") RestTemplate restTemplate) {
        this(restTemplate, null);
    }

    @Autowired
    public RpacpcApiService(@Qualifier("externalApiRestTemplate") RestTemplate restTemplate,
                            @Autowired(required = false) ExternalApiHitLogService apiHitLogService) {
        this.restTemplate = restTemplate != null
                ? restTemplate
                : GrcApplication.createRestTemplateWithTimeouts(10_000, 20_000);
        this.apiHitLogService = apiHitLogService;
    }

    // In-memory cost control daily hit tracker for bv010 (bv008 uses DB-backed limit in MsmeService)
    private volatile LocalDate currentDay = LocalDate.now();
    private final AtomicInteger dailyHits = new AtomicInteger(0);

    private void enforceDailyCap() {
        LocalDate today = LocalDate.now();
        if (!today.equals(currentDay)) {
            currentDay = today;
            dailyHits.set(0);
        }
        if (dailyHits.incrementAndGet() > dailyLimit) {
            dailyHits.decrementAndGet();
            throw new IllegalStateException("Daily cost-control cap reached (" + dailyLimit + " API calls/day). Further calls blocked to avoid unexpected costs.");
        }
    }

    public boolean hasCredentials() {
        return token != null && !token.isBlank() && secretKey != null && !secretKey.isBlank();
    }

    private JsonNode postToRpacpc(String endpoint, Object payload, String apiLabel, String apiType, String identifier) {
        if (!hasCredentials()) {
            throw new IllegalStateException("RPACPC credentials (token or secretKey) are missing.");
        }

        String normalizedPath = endpoint.startsWith("/") ? endpoint : "/" + endpoint;
        String targetUrl = baseUrl.replaceAll("/+$", "") + normalizedPath;

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("token", token.trim());
        headers.set("secretkey", secretKey.trim());

        HttpEntity<Object> entity = new HttpEntity<>(payload, headers);

        long startNanos = System.nanoTime();
        Integer httpStatus = null;
        boolean success = false;
        String errorMessage = null;

        try {
            ResponseEntity<String> response = restTemplate.postForEntity(targetUrl, entity, String.class);
            httpStatus = response.getStatusCode().value();
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
                errorMessage = "HTTP " + response.getStatusCode();
                throw new RuntimeException("RPACPC " + apiLabel + " returned HTTP " + response.getStatusCode());
            }
            JsonNode root = objectMapper.readTree(response.getBody());
            String status = root.path("status").asText("");
            if ("UNAUTHORISED".equalsIgnoreCase(status) || "UNAUTHORIZED".equalsIgnoreCase(status)) {
                errorMessage = root.path("message").asText("Not Authorized");
                throw new RuntimeException("RPACPC " + apiLabel + " unauthorized: " + errorMessage);
            }
            success = true;
            return root;
        } catch (HttpStatusCodeException e) {
            httpStatus = e.getStatusCode().value();
            String respBody = e.getResponseBodyAsString();
            errorMessage = respBody.isBlank() ? e.getMessage() : respBody;
            throw new RuntimeException("RPACPC " + apiLabel + " error (" + e.getStatusCode() + "): " + errorMessage);
        } catch (RuntimeException e) {
            if (errorMessage == null) {
                errorMessage = e.getMessage();
            }
            throw e;
        } catch (Exception e) {
            errorMessage = e.getMessage();
            throw new RuntimeException("RPACPC " + apiLabel + " invocation failed: " + e.getMessage(), e);
        } finally {
            if (apiHitLogService != null) {
                long latencyMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
                apiHitLogService.recordHit(
                        apiType,
                        ExternalApiHitLogEntity.PROVIDER_RPACPC,
                        normalizedPath,
                        identifier,
                        httpStatus,
                        success,
                        latencyMs,
                        errorMessage
                );
            }
        }
    }

    private String generateRequestId() {
        return System.currentTimeMillis() + String.valueOf((int) (Math.random() * 1000));
    }

    /**
     * Calls the RPACPC GST Details Advance API (bv010).
     * Enforces daily hit limits and returns parsed JsonNode payload.
     */
    public JsonNode fetchGstDetails(String gstin) {
        if (gstin == null || gstin.trim().isBlank()) {
            throw new IllegalArgumentException("GSTIN cannot be empty");
        }
        String cleanGstin = gstin.trim().toUpperCase();
        enforceDailyCap();

        RpacpcGstDto.RequestPayload payload = RpacpcGstDto.RequestPayload.builder()
                .request_id(generateRequestId())
                .consent("Y")
                .consent_text(CONSENT_TEXT)
                .gstNumber(cleanGstin)
                .hsnDetails(true)
                .branchDetails(true)
                .filingDetails(true)
                .filingFrequency(true)
                .liabilityPaidDetails(true)
                .build();

        return postToRpacpc(
                gstEndpoint,
                payload,
                "GST (bv010)",
                ExternalApiHitLogEntity.TYPE_GST_TO_COMPANY,
                cleanGstin
        );
    }

    /**
     * Calls the RPACPC PAN to Udyam / MSME Details API (bv008).
     * Note: Persistent DB-First cache and 50/day auto quota are enforced in MsmeService before invoking this.
     */
    public JsonNode fetchMsmeByPan(String panNumber) {
        if (panNumber == null || panNumber.trim().isBlank()) {
            throw new IllegalArgumentException("PAN number cannot be empty");
        }
        String cleanPan = panNumber.trim().toUpperCase();
        if (!PAN_PATTERN.matcher(cleanPan).matches()) {
            throw new IllegalArgumentException("Invalid PAN format: " + cleanPan);
        }

        RpacpcMsmeDto.RequestPayload payload = RpacpcMsmeDto.RequestPayload.builder()
                .request_id(generateRequestId())
                .consent("Y")
                .consent_text(CONSENT_TEXT)
                .pan_number(cleanPan)
                .get_all(true)
                .is_printable(true)
                .build();

        return postToRpacpc(
                msmeEndpoint,
                payload,
                "MSME (bv008)",
                ExternalApiHitLogEntity.TYPE_MSME_UPDATE,
                cleanPan
        );
    }

    /**
     * Calls the RPACPC PAN to GSTIN List API (bv012).
     * Strictly manually triggered — never invoked from automated background jobs or page loads.
     */
    public JsonNode fetchGstinsByPan(String panNumber) {
        if (panNumber == null || panNumber.trim().isBlank()) {
            throw new IllegalArgumentException("PAN number cannot be empty");
        }
        String cleanPan = panNumber.trim().toUpperCase();
        if (!PAN_PATTERN.matcher(cleanPan).matches()) {
            throw new IllegalArgumentException("Invalid PAN format: " + cleanPan);
        }

        RpacpcPanToGstDto.RequestPayload payload = RpacpcPanToGstDto.RequestPayload.builder()
                .pan(cleanPan)
                .build();

        return postToRpacpc(
                panToGstEndpoint,
                payload,
                "PAN-to-GST (bv012)",
                ExternalApiHitLogEntity.TYPE_PAN_TO_GST,
                cleanPan
        );
    }

    public int getRemainingDailyQuota() {
        LocalDate today = LocalDate.now();
        if (!today.equals(currentDay)) {
            currentDay = today;
            dailyHits.set(0);
        }
        return Math.max(0, dailyLimit - dailyHits.get());
    }
}
