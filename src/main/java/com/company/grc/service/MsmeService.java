package com.company.grc.service;

import com.company.grc.dto.MsmeDto;
import com.company.grc.entity.MsmeApiLogEntity;
import com.company.grc.entity.MsmeDetailsEntity;
import com.company.grc.repository.MsmeApiLogRepository;
import com.company.grc.repository.MsmeDetailsRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
@Slf4j
public class MsmeService {

    public static final int DAILY_AUTO_LIMIT = 50;
    private static final String LOG_STATUS_LIMIT_REACHED = "LIMIT_REACHED";
    private static final String LOG_STATUS_NOT_CONFIGURED = "NOT_CONFIGURED";
    private static final List<String> NON_QUOTA_STATUSES = List.of(LOG_STATUS_LIMIT_REACHED, LOG_STATUS_NOT_CONFIGURED);

    private static final Pattern PAN_PATTERN = Pattern.compile("^[A-Z]{5}[0-9]{4}[A-Z]{1}$");
    private static final Pattern GSTIN_PATTERN = Pattern.compile("^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z]{1}[0-9A-Z]{1}Z[0-9A-Z]{1}$");
    private static final Pattern YEAR_PATTERN = Pattern.compile("\\b(19|20)\\d{2}\\b");
    private static final Pattern DMY_DATE_PATTERN = Pattern.compile("^(\\d{1,2})[/-](\\d{1,2})[/-]((?:19|20)\\d{2})");
    private static final Pattern YMD_DATE_PATTERN = Pattern.compile("^((?:19|20)\\d{2})[/-](\\d{1,2})[/-](\\d{1,2})");

    private final MsmeDetailsRepository msmeDetailsRepository;
    private final MsmeApiLogRepository msmeApiLogRepository;
    private final RpacpcApiService rpacpcApiService;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ConcurrentHashMap<String, Object> panLocks = new ConcurrentHashMap<>();

    @Autowired(required = false)
    private org.springframework.context.ApplicationEventPublisher eventPublisher;

    @Autowired
    public MsmeService(
            MsmeDetailsRepository msmeDetailsRepository,
            MsmeApiLogRepository msmeApiLogRepository,
            RpacpcApiService rpacpcApiService,
            PlatformTransactionManager transactionManager) {
        this.msmeDetailsRepository = msmeDetailsRepository;
        this.msmeApiLogRepository = msmeApiLogRepository;
        this.rpacpcApiService = rpacpcApiService;
        if (transactionManager != null) {
            TransactionTemplate template = new TransactionTemplate(transactionManager);
            template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            this.transactionTemplate = template;
        } else {
            this.transactionTemplate = null;
        }
    }

    /**
     * Retrieves MSME / Udyam details by 10-character PAN using a Database-First architecture
     * and enforcing the 50/day automated external RPACPC API call cap.
     *
     * @param pan          10-character PAN identifier
     * @param isManual     true if triggered by an explicit manual refresh
     * @param forceRefresh true if caller requested bypassing local cache
     */
    public MsmeDto.MsmeDetailsResponse getMsmeDetailsByPan(String pan, boolean isManual, boolean forceRefresh) {
        String cleanPan = normalizeAndValidatePan(pan);
        return executeLockedLookup(null, cleanPan, isManual, forceRefresh);
    }

    /**
     * Retrieves MSME details for a given 15-character GSTIN following the Database-First architecture
     * and enforcing daily cost control rules via RPACPC PAN-to-MSME (bv008).
     *
     * @param gstin        15-character vendor GSTIN
     * @param isManual     true if triggered by a user's manual action (bypasses 50/day automated cap)
     * @param forceRefresh true if user explicitly requested a fresh check
     */
    public MsmeDto.MsmeDetailsResponse getMsmeDetails(String gstin, boolean isManual, boolean forceRefresh) {
        String cleanGstin = normalizeAndValidateGstin(gstin);
        String cleanPan = cleanGstin.substring(2, 12);
        return executeLockedLookup(cleanGstin, cleanPan, isManual, forceRefresh);
    }

    private MsmeDto.MsmeDetailsResponse executeLockedLookup(String cleanGstin, String cleanPan, boolean isManual, boolean forceRefresh) {
        Object lock = panLocks.computeIfAbsent(cleanPan, k -> new Object());
        synchronized (lock) {
            return executeInTransaction(() -> lookupAndFetchInternal(cleanGstin, cleanPan, isManual, forceRefresh));
        }
    }

    private <T> T executeInTransaction(Supplier<T> work) {
        if (transactionTemplate == null) {
            return work.get();
        }
        return transactionTemplate.execute(status -> work.get());
    }

    private long countAutoHitsToday(LocalDate today) {
        return msmeApiLogRepository.countByCallDateAndCallTypeAndStatusNotIn(today, "AUTO", NON_QUOTA_STATUSES);
    }

    private Optional<MsmeDetailsEntity> findInDatabase(String cleanGstin, String cleanPan) {
        Optional<MsmeDetailsEntity> existingOpt = Optional.empty();
        if (cleanGstin != null) {
            existingOpt = msmeDetailsRepository.findByGstinIgnoreCase(cleanGstin);
        }
        if (existingOpt.isEmpty()) {
            existingOpt = msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc(cleanPan);
        }
        return existingOpt;
    }

    /**
     * Strictly Database-Only MSME lookup for existing / older vendors.
     * Never calls external RPACPC API and never consumes daily quota.
     */
    @Transactional(readOnly = true)
    public MsmeDto.MsmeDetailsResponse getMsmeFromDatabaseOnly(String gstin) {
        String cleanGstin = normalizeAndValidateGstin(gstin);
        String cleanPan = cleanGstin.substring(2, 12);
        long remainingQuota = Math.max(0, DAILY_AUTO_LIMIT - countAutoHitsToday(LocalDate.now()));

        Optional<MsmeDetailsEntity> existingOpt = findInDatabase(cleanGstin, cleanPan);
        if (existingOpt.isPresent()) {
            log.info("MSME record found in local database for PAN: {} (GSTIN: {}). Zero external API calls made.", cleanPan, cleanGstin);
            return mapToResponse(existingOpt.get(), "DATABASE", true, remainingQuota,
                    "Retrieved from local database with zero external API cost.");
        }

        return MsmeDto.MsmeDetailsResponse.builder()
                .gstin(cleanGstin)
                .panNumber(cleanPan)
                .msmeStatus("DATA_UNAVAILABLE")
                .fromDatabase(false)
                .source("DATABASE")
                .dailyAutoQuotaRemaining(remainingQuota)
                .message("MSME details not found in local database. Use the 'Check MSME' button on the website to fetch manually.")
                .build();
    }

    private MsmeDto.MsmeDetailsResponse lookupAndFetchInternal(String cleanGstin, String cleanPan, boolean isManual, boolean forceRefresh) {
        LocalDate today = LocalDate.now();
        long todayAutoCalls = countAutoHitsToday(today);
        long remainingQuota = Math.max(0, DAILY_AUTO_LIMIT - todayAutoCalls);

        // 1. Database-First Layer: check local database first (zero external API cost)
        MsmeDetailsEntity staleVerifiedFallback = null;
        if (!forceRefresh) {
            Optional<MsmeDetailsEntity> existingOpt = findInDatabase(cleanGstin, cleanPan)
                    .filter(e -> e.getMsmeStatus() != null
                            && !"DATA_UNAVAILABLE".equalsIgnoreCase(e.getMsmeStatus().trim()));
            if (existingOpt.isPresent()) {
                MsmeDetailsEntity existing = existingOpt.get();
                if (!isIncompleteLegacyRpacpcRecord(existing)) {
                    log.info("MSME record found in local database for PAN: {} (GSTIN: {}). Zero external API calls made.", cleanPan, cleanGstin);
                    return mapToResponse(existing, "DATABASE", true, remainingQuota,
                            "Retrieved from local database with zero external API cost.");
                }
                if (!isManual && remainingQuota <= 0) {
                    log.info("Daily auto MSME quota exhausted; returning existing partial DB record for PAN: {} (GSTIN: {}).", cleanPan, cleanGstin);
                    return mapToResponse(existing, "DATABASE", true, remainingQuota,
                            "Retrieved from local database with zero external API cost.");
                }
                log.info("Cached RPACPC MSME record for PAN: {} lacks Udyam full details; refreshing once with get_all=true.", cleanPan);
                staleVerifiedFallback = existing;
            }
        }

        // 2. Cost Control Check: Automated calls capped per day
        String callType = isManual ? "MANUAL" : "AUTO";
        if (!isManual && todayAutoCalls >= DAILY_AUTO_LIMIT) {
            log.warn("MSME Daily Auto Limit Reached ({} / {}). Blocking automated fetch for PAN: {} (GSTIN: {})",
                    todayAutoCalls, DAILY_AUTO_LIMIT, cleanPan, cleanGstin);

            recordLog(today, "AUTO", cleanGstin, cleanPan, 429, LOG_STATUS_LIMIT_REACHED,
                    "Daily auto limit of " + DAILY_AUTO_LIMIT + " API hits reached. Automated sync blocked.");
            pruneAuditLogsOlderThan60Days(today);

            return MsmeDto.MsmeDetailsResponse.builder()
                    .gstin(cleanGstin)
                    .panNumber(cleanPan)
                    .msmeStatus("DATA_UNAVAILABLE")
                    .fromDatabase(false)
                    .source("BLOCKED_LIMIT")
                    .dailyAutoQuotaRemaining(0)
                    .message("Daily automated quota of " + DAILY_AUTO_LIMIT + " API hits reached. Please use manual refresh or try tomorrow.")
                    .build();
        }

        // Pre-flight check: do not burn paid quota if credentials are not configured on this environment
        if (!rpacpcApiService.hasCredentials()) {
            String missingMsg = "RPACPC credentials (RPACPC_TOKEN / RPACPC_SECRET_KEY) are not configured on server.";
            log.error("RPACPC MSME (bv008) skipped for PAN {}: {}", cleanPan, missingMsg);
            recordLog(today, callType, cleanGstin, cleanPan, 503, LOG_STATUS_NOT_CONFIGURED, missingMsg);
            pruneAuditLogsOlderThan60Days(today);

            return buildFailureOrFallbackResponse(staleVerifiedFallback, cleanGstin, cleanPan, remainingQuota, missingMsg);
        }

        // 3. Call RPACPC PAN to MSME API (bv008)
        long updatedRemaining = isManual ? remainingQuota : Math.max(0, remainingQuota - 1);
        try {
            log.info("Triggering RPACPC MSME (bv008) lookup for PAN: {} (mode: {})", cleanPan, callType);
            JsonNode responseJson = rpacpcApiService.fetchMsmeByPan(cleanPan);
            ParsedMsmePayload parsed = parseRpacpcMsmeResponse(responseJson);

            if (parsed.transientError()) {
                recordLog(today, callType, cleanGstin, cleanPan, parsed.httpStatus(), "FAILED", parsed.message());
                pruneAuditLogsOlderThan60Days(today);

                String errMsg = parsed.message() != null ? parsed.message()
                        : "Failed to fetch MSME details from RPACPC API.";
                return buildFailureOrFallbackResponse(staleVerifiedFallback, cleanGstin, cleanPan, updatedRemaining, errMsg);
            }

            MsmeDetailsEntity entity = resolveEntityForSave(cleanGstin, cleanPan);
            entity.setPanNumber(cleanPan);
            if (cleanGstin != null && entity.getGstin() == null) {
                entity.setGstin(cleanGstin);
            }
            entity.setMsmeStatus(parsed.msmeStatus());
            entity.setUdyamNumber(parsed.udyamNumber());
            entity.setEnterpriseName(parsed.enterpriseName());
            entity.setEnterpriseType(parsed.enterpriseType());
            entity.setOrganizationType(parsed.organizationType());
            entity.setMajorActivity(parsed.majorActivity());
            entity.setDateOfIncorporation(parsed.dateOfIncorporation());
            entity.setDateOfCommencement(parsed.dateOfCommencement());
            entity.setDateOfUdyamRegistration(parsed.dateOfUdyamRegistration());
            entity.setSocialCategory(parsed.socialCategory());
            entity.setDic(parsed.dic());
            entity.setMsmeDi(parsed.msmeDi());
            entity.setState(parsed.state());
            entity.setDistrict(parsed.district());
            entity.setPincode(parsed.pincode());
            entity.setMobile(parsed.mobile());
            entity.setEmail(parsed.email());
            entity.setRawResponseJson(writeRawJson(responseJson));
            entity.setIsManual(isManual);
            entity.setLastFetchedAt(LocalDateTime.now());

            MsmeDetailsEntity saved = msmeDetailsRepository.save(entity);
            if (eventPublisher != null) {
                eventPublisher.publishEvent(new DashboardCacheEvictEvent("msme_updated"));
            }
            String logStatus = "NO".equals(parsed.msmeStatus()) ? "NO_RECORD" : "SUCCESS";
            String resultMsg = "NO".equals(parsed.msmeStatus())
                    ? "No MSME / Udyam registration found for this PAN. Result cached locally."
                    : "MSME / Udyam details fetched from RPACPC and stored locally.";

            recordLog(today, callType, cleanGstin, cleanPan, 200, logStatus, parsed.message());
            pruneAuditLogsOlderThan60Days(today);

            return mapToResponse(saved, "RPACPC_BV008", false, updatedRemaining, resultMsg);
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            log.error("RPACPC MSME (bv008) call failed for PAN {}: {}", cleanPan, ex.getMessage());
            recordLog(today, callType, cleanGstin, cleanPan, 502, "FAILED", ex.getMessage());
            pruneAuditLogsOlderThan60Days(today);

            return buildFailureOrFallbackResponse(staleVerifiedFallback, cleanGstin, cleanPan, updatedRemaining,
                    "RPACPC MSME API error: " + ex.getMessage());
        }
    }

    private boolean isIncompleteLegacyRpacpcRecord(MsmeDetailsEntity entity) {
        if (entity == null || Boolean.TRUE.equals(entity.getIsManual())) {
            return false;
        }
        // Avoid repeatedly burning daily auto quota on the same PAN within the same calendar day
        if (entity.getLastFetchedAt() != null && entity.getLastFetchedAt().toLocalDate().equals(LocalDate.now())) {
            return false;
        }
        if (!"VERIFIED".equalsIgnoreCase(entity.getMsmeStatus()) || !hasText(entity.getRawResponseJson())) {
            return false;
        }
        ParsedMsmePayload rawExtra = parseRawPayloadQuietly(entity.getRawResponseJson());
        return !hasText(firstNonBlank(entity.getEnterpriseName(), rawExtra.enterpriseName()))
                && !hasText(firstNonBlank(entity.getEnterpriseType(), rawExtra.enterpriseType()))
                && !hasText(firstNonBlank(entity.getOrganizationType(), rawExtra.organizationType()))
                && !hasText(firstNonBlank(entity.getDateOfUdyamRegistration(), rawExtra.dateOfUdyamRegistration()));
    }

    private MsmeDto.MsmeDetailsResponse buildFailureOrFallbackResponse(
            MsmeDetailsEntity staleVerifiedFallback,
            String cleanGstin,
            String cleanPan,
            long remainingQuota,
            String errorMessage) {
        if (staleVerifiedFallback != null) {
            return mapToResponse(staleVerifiedFallback, "DATABASE", true, remainingQuota,
                    "Retrieved from local database (external detail refresh unavailable).");
        }
        return MsmeDto.MsmeDetailsResponse.builder()
                .gstin(cleanGstin)
                .panNumber(cleanPan)
                .msmeStatus("DATA_UNAVAILABLE")
                .fromDatabase(false)
                .source("API_ERROR")
                .dailyAutoQuotaRemaining(remainingQuota)
                .message(errorMessage)
                .build();
    }

    /**
     * Gets daily API usage statistics for the last 60 days and today's auto usage vs daily limit.
     */
    @Transactional(readOnly = true)
    public MsmeDto.DailyUsageStatsResponse getDailyUsageStats() {
        LocalDate today = LocalDate.now();
        long todayAuto = countAutoHitsToday(today);
        long todayManual = msmeApiLogRepository.countByCallDateAndCallType(today, "MANUAL");
        long remaining = Math.max(0, DAILY_AUTO_LIMIT - todayAuto);

        LocalDate since60Days = today.minusDays(60);
        List<Map<String, Object>> last60Days = msmeApiLogRepository.getDailyUsageStatsSummary(since60Days);
        List<MsmeApiLogEntity> recentLogs = msmeApiLogRepository.findTop10ByCallDateOrderByCallTimestampDesc(today);
        List<String> recentFailures = recentLogs == null ? List.of() : recentLogs.stream()
                .filter(l -> !"SUCCESS".equals(l.getStatus()) && !"NO_RECORD".equals(l.getStatus()))
                .limit(5)
                .map(l -> l.getCallTimestamp() + " [" + l.getCallType() + "/" + l.getStatus() + "/" + l.getHttpStatus() + "] "
                        + (l.getErrorMessage() != null ? l.getErrorMessage() : ""))
                .toList();

        return MsmeDto.DailyUsageStatsResponse.builder()
                .todayDate(today)
                .dailyAutoLimit(DAILY_AUTO_LIMIT)
                .todayAutoCalls(todayAuto)
                .todayRemainingAutoQuota(remaining)
                .todayManualCalls(todayManual)
                .todayTotalCalls(todayAuto + todayManual)
                .todayRecentFailures(recentFailures)
                .last60DaysUsage(last60Days)
                .build();
    }

    /**
     * Resets today's automated MSME quota count back to DAILY_AUTO_LIMIT while retaining audit logs.
     */
    @Transactional
    public MsmeDto.DailyUsageStatsResponse resetTodayAutoQuota() {
        LocalDate today = LocalDate.now();
        int updated = msmeApiLogRepository.resetAutoQuotaForDate(today, NON_QUOTA_STATUSES);
        log.info("Reset MSME daily automated quota for {}: {} AUTO log entries reclassified to AUTO_RESET", today, updated);
        return getDailyUsageStats();
    }

    /**
     * Seeds or updates a local MSME record directly in the database.
     * Useful for storing and verifying MSME records under the Database-First architecture without external API dependencies.
     */
    @Transactional
    public MsmeDto.MsmeDetailsResponse seedTestMsmeRecord(MsmeDto.SeedMsmeRequest request) {
        if (request == null || request.getGstin() == null || request.getGstin().trim().length() < 15) {
            throw new IllegalArgumentException("Valid 15-character GSTIN is required for seeding record.");
        }

        String cleanGstin = request.getGstin().trim().toUpperCase();
        String pan = cleanGstin.substring(2, 12);

        MsmeDetailsEntity entity = msmeDetailsRepository.findByGstinIgnoreCase(cleanGstin)
                .orElse(MsmeDetailsEntity.builder().gstin(cleanGstin).panNumber(pan).build());

        entity.setPanNumber(pan);
        entity.setMsmeStatus(request.getMsmeStatus() != null ? request.getMsmeStatus() : "VERIFIED");
        entity.setUdyamNumber(request.getUdyamNumber() != null ? request.getUdyamNumber() : "UDYAM-" + pan);
        entity.setEnterpriseName(request.getEnterpriseName() != null ? request.getEnterpriseName() : "LOCAL ENTERPRISE");
        entity.setEnterpriseType(request.getEnterpriseType() != null ? request.getEnterpriseType() : "Small");
        entity.setMajorActivity(request.getMajorActivity() != null ? request.getMajorActivity() : "Services");
        entity.setState(request.getState() != null ? request.getState() : "DELHI");
        entity.setPincode(request.getPincode() != null ? request.getPincode() : "110001");
        entity.setIsManual(true);
        entity.setLastFetchedAt(LocalDateTime.now());

        MsmeDetailsEntity saved = msmeDetailsRepository.save(entity);

        long todayAuto = countAutoHitsToday(LocalDate.now());
        long remaining = Math.max(0, DAILY_AUTO_LIMIT - todayAuto);

        return mapToResponse(saved, "DATABASE_LOCAL", true, remaining, "Record successfully stored in local database.");
    }

    private String normalizeAndValidatePan(String pan) {
        if (pan == null) {
            throw new IllegalArgumentException("Invalid PAN: 10-character alphanumeric PAN is required (e.g., ABCDE1234F).");
        }
        String cleanPan = pan.trim().toUpperCase(Locale.ROOT);
        if (!PAN_PATTERN.matcher(cleanPan).matches()) {
            throw new IllegalArgumentException("Invalid PAN format: expected 10-character PAN like ABCDE1234F.");
        }
        return cleanPan;
    }

    private String normalizeAndValidateGstin(String gstin) {
        if (gstin == null) {
            throw new IllegalArgumentException("Invalid GSTIN: 15-character alphanumeric GSTIN is required.");
        }
        String cleanGstin = gstin.trim().toUpperCase(Locale.ROOT);
        if (!GSTIN_PATTERN.matcher(cleanGstin).matches()) {
            throw new IllegalArgumentException("Invalid GSTIN format: expected 15-character GSTIN.");
        }
        return cleanGstin;
    }

    private MsmeDetailsEntity resolveEntityForSave(String cleanGstin, String cleanPan) {
        if (cleanGstin != null) {
            Optional<MsmeDetailsEntity> byGstin = msmeDetailsRepository.findByGstinIgnoreCase(cleanGstin);
            if (byGstin.isPresent()) {
                return byGstin.get();
            }
            Optional<MsmeDetailsEntity> byPan = msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc(cleanPan);
            if (byPan.isPresent() && byPan.get().getGstin() == null) {
                return byPan.get();
            }
            return MsmeDetailsEntity.builder()
                    .gstin(cleanGstin)
                    .panNumber(cleanPan)
                    .build();
        }
        return msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc(cleanPan)
                .orElseGet(() -> MsmeDetailsEntity.builder().panNumber(cleanPan).build());
    }

    private void recordLog(LocalDate date, String type, String gstin, String pan, int httpStatus, String status, String error) {
        try {
            MsmeApiLogEntity logEntry = MsmeApiLogEntity.builder()
                    .callDate(date)
                    .callTimestamp(LocalDateTime.now())
                    .callType(type)
                    .gstin(gstin)
                    .panNumber(pan)
                    .httpStatus(httpStatus)
                    .status(status)
                    .errorMessage(truncate(error, 1000))
                    .build();
            msmeApiLogRepository.save(logEntry);
        } catch (Exception ex) {
            log.error("Failed to record MSME API log entry: {}", ex.getMessage());
        }
    }

    private void pruneAuditLogsOlderThan60Days(LocalDate today) {
        try {
            LocalDate cutoff = today.minusDays(60);
            msmeApiLogRepository.deleteByCallDateBefore(cutoff);
        } catch (Exception ex) {
            log.warn("Could not prune MSME logs older than 60 days: {}", ex.getMessage());
        }
    }

    /**
     * Converts a stored {@link MsmeDetailsEntity} into a response DTO without making any external API calls.
     */
    public MsmeDto.MsmeDetailsResponse toDatabaseSummary(MsmeDetailsEntity entity) {
        if (entity == null) {
            return null;
        }
        return mapToResponse(entity, "DATABASE", true, -1L, "Retrieved from local database.");
    }

    private MsmeDto.MsmeDetailsResponse mapToResponse(MsmeDetailsEntity entity, String source, boolean fromDb,
                                                      long quotaRemaining, String message) {
        ParsedMsmePayload rawExtra = parseRawPayloadQuietly(entity.getRawResponseJson());
        String resolvedEnterpriseType = firstNonBlank(entity.getEnterpriseType(), rawExtra.enterpriseType());
        List<String> classificationHistory = (rawExtra.classificationHistory() != null && !rawExtra.classificationHistory().isEmpty())
                ? rawExtra.classificationHistory()
                : (hasText(resolvedEnterpriseType) ? List.of(resolvedEnterpriseType) : List.of());
        List<String> nicCodes = rawExtra.nicActivityCodes() != null ? rawExtra.nicActivityCodes() : List.of();

        return MsmeDto.MsmeDetailsResponse.builder()
                .gstin(entity.getGstin())
                .panNumber(entity.getPanNumber())
                .msmeStatus(entity.getMsmeStatus())
                .udyamNumber(firstNonBlank(entity.getUdyamNumber(), rawExtra.udyamNumber()))
                .enterpriseName(firstNonBlank(entity.getEnterpriseName(), rawExtra.enterpriseName()))
                .enterpriseType(resolvedEnterpriseType)
                .classificationYear(rawExtra.classificationYear())
                .lastYearEnterpriseType(rawExtra.lastYearEnterpriseType())
                .lastYearClassificationYear(rawExtra.lastYearClassificationYear())
                .lastYearDataYear(rawExtra.lastYearDataYear())
                .enterpriseClassificationHistory(classificationHistory)
                .nicBusinessActivityCodes(nicCodes)
                .organizationType(firstNonBlank(entity.getOrganizationType(), rawExtra.organizationType()))
                .majorActivity(firstNonBlank(entity.getMajorActivity(), rawExtra.majorActivity()))
                .dateOfIncorporation(firstNonBlank(entity.getDateOfIncorporation(), rawExtra.dateOfIncorporation()))
                .dateOfCommencement(firstNonBlank(entity.getDateOfCommencement(), rawExtra.dateOfCommencement()))
                .dateOfUdyamRegistration(firstNonBlank(entity.getDateOfUdyamRegistration(), rawExtra.dateOfUdyamRegistration()))
                .socialCategory(firstNonBlank(entity.getSocialCategory(), rawExtra.socialCategory()))
                .dic(firstNonBlank(entity.getDic(), rawExtra.dic()))
                .msmeDi(firstNonBlank(entity.getMsmeDi(), rawExtra.msmeDi()))
                .state(firstNonBlank(entity.getState(), rawExtra.state()))
                .district(firstNonBlank(entity.getDistrict(), rawExtra.district()))
                .pincode(firstNonBlank(entity.getPincode(), rawExtra.pincode()))
                .mobile(firstNonBlank(entity.getMobile(), rawExtra.mobile()))
                .email(firstNonBlank(entity.getEmail(), rawExtra.email()))
                .lastFetchedAt(entity.getLastFetchedAt())
                .source(source)
                .fromDatabase(fromDb)
                .hasCertificatePdf(hasText(rawExtra.pdfBase64()))
                .dailyAutoQuotaRemaining(quotaRemaining)
                .message(message)
                .build();
    }

    /**
     * Reads the stored RPACPC Udyam Certificate PDF bytes for a vendor GSTIN strictly from the local database
     * (zero external API cost).
     */
    @Transactional(readOnly = true)
    public Optional<byte[]> getCertificatePdfBytes(String gstin) {
        String cleanGstin = normalizeAndValidateGstin(gstin);
        String cleanPan = cleanGstin.substring(2, 12);
        Optional<MsmeDetailsEntity> existingOpt = findInDatabase(cleanGstin, cleanPan);
        if (existingOpt.isEmpty()) {
            return Optional.empty();
        }
        ParsedMsmePayload rawExtra = parseRawPayloadQuietly(existingOpt.get().getRawResponseJson());
        if (!hasText(rawExtra.pdfBase64())) {
            return Optional.empty();
        }
        try {
            String cleaned = rawExtra.pdfBase64().trim();
            int commaIdx = cleaned.indexOf("base64,");
            if (commaIdx >= 0) {
                cleaned = cleaned.substring(commaIdx + "base64,".length());
            }
            cleaned = cleaned.replaceAll("\\s+", "");
            byte[] decoded = java.util.Base64.getDecoder().decode(cleaned);
            return decoded.length > 0 ? Optional.of(decoded) : Optional.empty();
        } catch (IllegalArgumentException ex) {
            log.warn("Stored MSME PDF base64 was invalid for GSTIN {}: {}", cleanGstin, ex.getMessage());
            return Optional.empty();
        }
    }

    private ParsedMsmePayload parseRawPayloadQuietly(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return ParsedMsmePayload.empty();
        }
        try {
            return parseRpacpcMsmeResponse(objectMapper.readTree(rawJson));
        } catch (Exception ex) {
            return ParsedMsmePayload.empty();
        }
    }

    private ParsedMsmePayload parseRpacpcMsmeResponse(JsonNode root) {
        if (root == null || root.isNull() || root.isMissingNode()) {
            return ParsedMsmePayload.error(502, "Empty response received from RPACPC MSME API.");
        }

        List<JsonNode> candidates = collectCandidateNodes(root);
        List<JsonNode> addressAndCandidates = collectAddressAndCandidateNodes(candidates);

        String statusVal = extractText(candidates, "status", "status_code", "statusCode", "response_code", "responseCode", "code", "success");
        String msmeStatusVal = extractText(candidates, "msme_status", "msmeStatus");
        String messageVal = extractText(candidates, "message", "msg", "error", "error_message", "errorMessage", "response_message", "responseMessage");

        String statusLower = statusVal != null ? statusVal.toLowerCase(Locale.ROOT) : "";
        String msmeStatusLower = msmeStatusVal != null ? msmeStatusVal.toLowerCase(Locale.ROOT) : "";
        String msgLower = messageVal != null ? messageVal.toLowerCase(Locale.ROOT) : "";
        String combined = (statusLower + " " + msmeStatusLower + " " + msgLower).trim();

        boolean isTransient = containsAny(combined,
                "unauthori", "invalid token", "invalid key", "invalid secret", "secret key",
                "expired", "forbidden", "too many", "rate limit", "timeout", "timed out",
                "unavailable", "internal error", "server error", "bad gateway", "try again", "system error")
                || isFailureHttpStatusCode(statusLower);

        if (isTransient) {
            return ParsedMsmePayload.error(502, firstNonBlank(messageVal, statusVal));
        }

        String udyamNumber = extractText(candidates, "udyam_registration_number", "udyamRegistrationNumber",
                "udyam_number", "udyamNumber", "udyam_no", "udyamNo", "uam_number",
                "registration_number", "registrationNumber", "udyam");
        String enterpriseName = extractText(candidates, "enterprise_name", "enterpriseName",
                "name_of_enterprise", "nameOfEnterprise", "unit_name", "unitName", "company_name", "companyName", "name");
        EnterpriseTypeHistory typeHistory = extractEnterpriseTypeHistory(candidates);
        String enterpriseType = firstNonBlank(
                typeHistory.currentType(),
                extractText(candidates, "enterprise_type", "enterpriseType",
                        "enterprise_category", "enterpriseCategory", "type_of_enterprise", "typeOfEnterprise", "classification"));
        List<String> nicActivityCodes = extractNicBusinessActivityCodes(candidates);
        String organizationType = extractText(candidates, "organisation_type", "organization_type",
                "organisationType", "organizationType", "type_of_organisation", "typeOfOrganisation",
                "type_of_organization", "typeOfOrganization", "entity_type", "entityType");
        String majorActivity = extractText(candidates, "major_activity", "majorActivity",
                "activity", "primary_activity", "primaryActivity");
        String dateOfIncorporation = extractText(candidates, "date_of_incorporation", "dateOfIncorporation",
                "incorporation_date", "incorporationDate");
        String dateOfCommencement = extractText(candidates, "date_of_commencement", "dateOfCommencement",
                "commencement_date", "commencementDate",
                "date_of_commencement_of_production/business", "date_of_commencement_of_production");
        String dateOfUdyamRegistration = extractText(candidates, "date_of_udyam_registration", "dateOfUdyamRegistration",
                "udyam_registration_date", "udyamRegistrationDate", "registration_date", "registrationDate",
                "date_of_registration");
        String socialCategory = extractText(candidates, "social_category", "socialCategory", "category");
        String dic = extractText(candidates, "dic", "dic_name", "dicName", "district_industries_centre");
        String msmeDi = extractText(candidates, "msme_di", "msmeDi", "msme-dfo", "msme_dfo", "msmeDfo", "msme-di", "msme_d_i");

        String state = extractText(addressAndCandidates, "state", "state_name", "stateName");
        String district = extractText(addressAndCandidates, "district", "district_name", "districtName", "city");
        String pincode = extractText(addressAndCandidates, "pincode", "pin_code", "pinCode", "pin", "postal_code");
        String mobile = extractText(addressAndCandidates, "mobile", "mobile_no", "mobileNo", "mobile_number", "mobileNumber", "phone", "masked_mobile");
        String email = extractText(addressAndCandidates, "email", "email_id", "emailId", "email_address", "emailAddress", "masked_email");
        String pdfBase64 = extractText(candidates, "pdf", "certificate_pdf", "certificatePdf", "udyam_pdf", "udyamPdf");

        boolean hasRecord = hasText(udyamNumber) || hasText(enterpriseName);
        boolean msmeStatusIndicatesNo = "no".equals(msmeStatusLower) || "n".equals(msmeStatusLower)
                || "false".equals(msmeStatusLower) || "not registered".equals(msmeStatusLower)
                || "not an msme".equals(msmeStatusLower);
        boolean noRecordHint = msmeStatusIndicatesNo || containsAny(combined,
                "no record", "not found", "not registered", "no data", "no udyam",
                "udyam not found", "record not found", "no msme");
        boolean explicitSuccess = "true".equals(statusLower) || "success".equals(statusLower)
                || "ok".equals(statusLower) || "verified".equals(statusLower)
                || "valid".equals(statusLower) || "200".equals(statusLower) || "100".equals(statusLower)
                || "yes".equals(msmeStatusLower) || msmeStatusIndicatesNo
                || msgLower.contains("fetched successfully");

        String msmeStatus;
        if (hasRecord && !noRecordHint) {
            msmeStatus = "VERIFIED";
        } else if (noRecordHint || (explicitSuccess && !hasRecord)) {
            msmeStatus = "NO";
        } else {
            return ParsedMsmePayload.error(502, firstNonBlank(messageVal, "Unexpected response from RPACPC MSME API."));
        }

        return new ParsedMsmePayload(
                false, 200, messageVal, msmeStatus,
                udyamNumber, enterpriseName, enterpriseType,
                typeHistory.currentClassificationYear(),
                typeHistory.lastYearType(),
                typeHistory.lastYearClassificationYear(),
                typeHistory.lastYearDataYear(),
                typeHistory.historyLabels(),
                nicActivityCodes,
                organizationType, majorActivity,
                dateOfIncorporation, dateOfCommencement, dateOfUdyamRegistration,
                socialCategory, dic, msmeDi, state, district, pincode, mobile, email, pdfBase64
        );
    }

    private List<JsonNode> collectCandidateNodes(JsonNode root) {
        List<JsonNode> nodes = new ArrayList<>();
        addNodeOrFirstElement(nodes, root);

        String[] wrapperKeys = {
                "data", "result", "response", "output",
                "udyam_full_details", "udyamFullDetails", "full_details", "fullDetails",
                "udyam_details", "udyamDetails", "udyam_data", "udyamData",
                "msme_details", "msmeDetails", "enterprise_details", "enterpriseDetails",
                "profile", "main_details", "mainDetails"
        };

        int scanLimit = nodes.size();
        for (int pass = 0; pass < 3; pass++) {
            for (int i = 0; i < scanLimit; i++) {
                JsonNode parent = nodes.get(i);
                if (parent != null && parent.isObject()) {
                    for (String key : wrapperKeys) {
                        if (parent.has(key)) {
                            addNodeOrFirstElement(nodes, parent.get(key));
                        }
                    }
                }
            }
            scanLimit = nodes.size();
        }
        return nodes;
    }

    private List<JsonNode> collectAddressAndCandidateNodes(List<JsonNode> candidates) {
        List<JsonNode> nodes = new ArrayList<>(candidates);
        String[] addressKeys = {
                "official_address_of_enterprise", "officialAddressOfEnterprise",
                "official_address", "officialAddress",
                "unit/plant_locations_details", "unit_plant_locations_details",
                "address", "enterprise_address", "enterpriseAddress",
                "communication_address", "communicationAddress"
        };
        for (JsonNode parent : candidates) {
            if (parent != null && parent.isObject()) {
                for (String key : addressKeys) {
                    if (parent.has(key)) {
                        addNodeOrFirstElement(nodes, parent.get(key));
                    }
                }
            }
        }
        return nodes;
    }

    private void addNodeOrFirstElement(List<JsonNode> list, JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return;
        }
        JsonNode target = node.isArray() && !node.isEmpty() ? node.get(0) : node;
        if (target != null && !target.isNull() && !target.isMissingNode() && !list.contains(target)) {
            list.add(target);
        }
    }

    private String extractText(List<JsonNode> nodes, String... keys) {
        for (JsonNode node : nodes) {
            if (node == null || !node.isObject()) {
                continue;
            }
            for (String key : keys) {
                JsonNode field = node.get(key);
                String extracted = readScalarOrNestedText(field, key);
                if (hasText(extracted)) {
                    return extracted;
                }
            }
        }
        return null;
    }

    private String readScalarOrNestedText(JsonNode field, String keyHint) {
        if (field == null || field.isNull() || field.isMissingNode()) {
            return null;
        }
        if (field.isValueNode()) {
            String text = field.asText().trim();
            return (!text.isEmpty() && !"null".equalsIgnoreCase(text)) ? text : null;
        }
        if (field.isArray() && !field.isEmpty()) {
            JsonNode latest = selectLatestArrayElement(field);
            String fromLatest = readScalarOrNestedText(latest, keyHint);
            if (hasText(fromLatest)) {
                return fromLatest;
            }
            for (JsonNode element : field) {
                String candidate = readScalarOrNestedText(element, keyHint);
                if (hasText(candidate)) {
                    return candidate;
                }
            }
            return null;
        }
        if (field.isObject()) {
            String[] nestedKeys = {keyHint, "enterprise_type", "classification", "type", "value", "name", "description"};
            for (String nestedKey : nestedKeys) {
                if (nestedKey != null && field.has(nestedKey)) {
                    String val = readScalarOrNestedText(field.get(nestedKey), null);
                    if (hasText(val)) {
                        return val;
                    }
                }
            }
        }
        return null;
    }

    private EnterpriseTypeHistory extractEnterpriseTypeHistory(List<JsonNode> candidates) {
        String[] typeKeys = {"enterprise_type", "enterpriseType", "enterprise_category",
                "enterpriseCategory", "type_of_enterprise", "typeOfEnterprise", "classification"};
        for (JsonNode node : candidates) {
            if (node == null || !node.isObject()) {
                continue;
            }
            for (String key : typeKeys) {
                JsonNode field = node.get(key);
                if (field != null && field.isArray() && !field.isEmpty()) {
                    List<JsonNode> sorted = sortArrayElementsNewestFirst(field);
                    List<EnterpriseTypeEntry> entries = new ArrayList<>();
                    for (JsonNode el : sorted) {
                        String label = readScalarOrNestedText(el, key);
                        if (hasText(label)) {
                            String classYr = readElementText(el, "classification_year", "classificationYear");
                            String dataYr = readElementText(el, "data_year", "dataYear", "financial_year", "financialYear", "year");
                            int distYear = resolveDistinguishingYear(el);
                            entries.add(new EnterpriseTypeEntry(label, classYr, dataYr, distYear));
                        }
                    }
                    if (!entries.isEmpty()) {
                        EnterpriseTypeEntry latest = entries.get(0);
                        EnterpriseTypeEntry lastYear = findPreviousYearEntry(entries, latest);
                        List<String> historyLabels = buildClassificationHistoryLabels(entries);
                        return new EnterpriseTypeHistory(
                                latest.enterpriseType(),
                                firstNonBlank(latest.classificationYear(), latest.dataYear()),
                                lastYear != null ? lastYear.enterpriseType() : null,
                                lastYear != null ? lastYear.classificationYear() : null,
                                lastYear != null ? lastYear.dataYear() : null,
                                historyLabels
                        );
                    }
                }
            }
        }
        return EnterpriseTypeHistory.empty();
    }

    /**
     * Builds up to 6 newest classification entries (current + previous 5 years), deduplicating repeated years.
     */
    private List<String> buildClassificationHistoryLabels(List<EnterpriseTypeEntry> sortedEntries) {
        List<String> result = new ArrayList<>();
        java.util.Set<Integer> seenYears = new java.util.HashSet<>();
        java.util.Set<String> seenLabels = new java.util.HashSet<>();

        for (EnterpriseTypeEntry entry : sortedEntries) {
            if (entry.distinguishingYear() > 0 && !seenYears.add(entry.distinguishingYear())) {
                continue;
            }
            String yrLabel = hasText(entry.classificationYear())
                    ? entry.classificationYear()
                    : (hasText(entry.dataYear()) ? "Data " + entry.dataYear() : null);
            String formatted = yrLabel != null ? (yrLabel + ": " + entry.enterpriseType()) : entry.enterpriseType();
            if (!seenLabels.add(formatted.toLowerCase(Locale.ROOT))) {
                continue;
            }
            result.add(formatted);
            if (result.size() >= 6) {
                break;
            }
        }
        return result;
    }

    private List<String> extractNicBusinessActivityCodes(List<JsonNode> candidates) {
        String[] nicKeys = {
                "national_industry_classification_code", "nationalIndustryClassificationCode",
                "nic_codes", "nicCodes", "nic_code", "nicCode"
        };
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for (JsonNode node : candidates) {
            if (node == null || !node.isObject()) {
                continue;
            }
            for (String key : nicKeys) {
                JsonNode field = node.get(key);
                if (field == null || field.isNull() || field.isMissingNode()) {
                    continue;
                }
                if (field.isArray()) {
                    for (JsonNode el : field) {
                        String formatted = formatNicEntry(el);
                        if (hasText(formatted)) {
                            seen.add(formatted);
                        }
                    }
                } else {
                    String formatted = formatNicEntry(field);
                    if (hasText(formatted)) {
                        seen.add(formatted);
                    }
                }
                if (!seen.isEmpty()) {
                    return new ArrayList<>(seen);
                }
            }
        }
        return List.of();
    }

    private String formatNicEntry(JsonNode el) {
        if (el == null || el.isNull() || el.isMissingNode()) {
            return null;
        }
        if (el.isValueNode()) {
            String raw = el.asText().trim();
            return (!raw.isEmpty() && !"null".equalsIgnoreCase(raw)) ? raw : null;
        }
        if (!el.isObject()) {
            return null;
        }
        String nic5 = readElementText(el, "nic_5_digit", "nic5Digit", "nic_5", "nic5", "code");
        String nic4 = readElementText(el, "nic_4_digit", "nic4Digit", "nic_4", "nic4");
        String nic2 = readElementText(el, "nic_2_digit", "nic2Digit", "nic_2", "nic2");
        String activity = readElementText(el, "activity", "major_activity", "majorActivity", "description");

        List<String> parts = new ArrayList<>();
        if (hasText(nic5)) parts.add("5-digit: " + nic5);
        if (hasText(nic4)) parts.add("4-digit: " + nic4);
        if (hasText(nic2)) parts.add("2-digit: " + nic2);
        if (parts.isEmpty()) {
            String fallback = readElementText(el, "nic", "value", "name");
            if (hasText(fallback)) parts.add(fallback);
        }
        if (parts.isEmpty() && !hasText(activity)) {
            return null;
        }
        String joined = String.join(" | ", parts);
        if (hasText(activity)) {
            return joined.isEmpty() ? activity : joined + " (" + activity + ")";
        }
        return joined;
    }

    private EnterpriseTypeEntry findPreviousYearEntry(List<EnterpriseTypeEntry> sortedEntries, EnterpriseTypeEntry latest) {
        if (sortedEntries.size() < 2) {
            return null;
        }
        if (latest.distinguishingYear() > 0) {
            for (int i = 1; i < sortedEntries.size(); i++) {
                EnterpriseTypeEntry candidate = sortedEntries.get(i);
                if (candidate.distinguishingYear() > 0 && candidate.distinguishingYear() < latest.distinguishingYear()) {
                    return candidate;
                }
            }
            return null;
        }
        return sortedEntries.get(1);
    }

    private int resolveDistinguishingYear(JsonNode element) {
        int classYear = extractYearScore(element, "classification_year", "classificationYear", "classification_date", "classificationDate");
        if (classYear > 0) {
            return classYear;
        }
        return extractYearScore(element, "data_year", "dataYear", "financial_year", "financialYear", "year");
    }

    private String readElementText(JsonNode node, String... keys) {
        if (node == null || !node.isObject()) {
            return null;
        }
        for (String key : keys) {
            String val = readScalarOrNestedText(node.get(key), key);
            if (hasText(val)) {
                return val;
            }
        }
        return null;
    }

    private JsonNode selectLatestArrayElement(JsonNode arrayNode) {
        List<JsonNode> sorted = sortArrayElementsNewestFirst(arrayNode);
        return sorted.isEmpty() ? arrayNode.get(0) : sorted.get(0);
    }

    private List<JsonNode> sortArrayElementsNewestFirst(JsonNode arrayNode) {
        record IndexedElement(int index, int primaryYear, int secondaryYear, int dateScore, JsonNode node) {}
        List<IndexedElement> items = new ArrayList<>();
        for (int i = 0; i < arrayNode.size(); i++) {
            JsonNode element = arrayNode.get(i);
            if (element == null || !element.isObject()) {
                continue;
            }
            int dataYear = extractYearScore(element, "data_year", "dataYear", "financial_year", "financialYear", "year");
            int classYear = extractYearScore(element, "classification_year", "classificationYear", "classification_date", "classificationDate");
            int primary = Math.max(dataYear, classYear);
            int secondary = Math.min(dataYear, classYear);
            int dateScore = parseDateScore(readElementText(element, "classification_date", "classificationDate"));
            items.add(new IndexedElement(i, primary, secondary, dateScore, element));
        }
        items.sort((a, b) -> {
            int cmp = Integer.compare(b.primaryYear(), a.primaryYear());
            if (cmp != 0) return cmp;
            cmp = Integer.compare(b.secondaryYear(), a.secondaryYear());
            if (cmp != 0) return cmp;
            cmp = Integer.compare(b.dateScore(), a.dateScore());
            if (cmp != 0) return cmp;
            return Integer.compare(a.index(), b.index());
        });
        List<JsonNode> sorted = new ArrayList<>(items.size());
        for (IndexedElement item : items) {
            sorted.add(item.node());
        }
        return sorted;
    }

    private int parseDateScore(String dateStr) {
        if (!hasText(dateStr)) {
            return 0;
        }
        String trimmed = dateStr.trim();
        Matcher dmy = DMY_DATE_PATTERN.matcher(trimmed);
        if (dmy.find()) {
            int day = Integer.parseInt(dmy.group(1));
            int month = Integer.parseInt(dmy.group(2));
            int year = Integer.parseInt(dmy.group(3));
            return year * 10000 + month * 100 + day;
        }
        Matcher ymd = YMD_DATE_PATTERN.matcher(trimmed);
        if (ymd.find()) {
            int year = Integer.parseInt(ymd.group(1));
            int month = Integer.parseInt(ymd.group(2));
            int day = Integer.parseInt(ymd.group(3));
            return year * 10000 + month * 100 + day;
        }
        return 0;
    }

    private int extractYearScore(JsonNode obj, String... keys) {
        for (String key : keys) {
            JsonNode node = obj.get(key);
            if (node != null && node.isValueNode()) {
                String val = node.asText("").trim();
                Matcher m = YEAR_PATTERN.matcher(val);
                if (m.find()) {
                    try {
                        return Integer.parseInt(m.group());
                    } catch (NumberFormatException ignored) {
                        // Fall through to next key
                    }
                }
            }
        }
        return -1;
    }

    private boolean isFailureHttpStatusCode(String statusLower) {
        return "401".equals(statusLower) || "403".equals(statusLower)
                || "429".equals(statusLower) || "500".equals(statusLower)
                || "502".equals(statusLower) || "503".equals(statusLower)
                || "504".equals(statusLower);
    }

    private boolean containsAny(String haystack, String... needles) {
        if (haystack == null || haystack.isEmpty()) {
            return false;
        }
        for (String needle : needles) {
            if (haystack.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private String writeRawJson(JsonNode node) {
        try {
            return node != null ? objectMapper.writeValueAsString(node) : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private String firstNonBlank(String primary, String fallback) {
        if (hasText(primary)) {
            return primary.trim();
        }
        if (hasText(fallback)) {
            return fallback.trim();
        }
        return null;
    }

    private boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }

    private String truncate(String value, int maxLen) {
        if (value == null || value.length() <= maxLen) {
            return value;
        }
        return value.substring(0, maxLen);
    }

    private record EnterpriseTypeEntry(
            String enterpriseType,
            String classificationYear,
            String dataYear,
            int distinguishingYear
    ) {}

    private record EnterpriseTypeHistory(
            String currentType,
            String currentClassificationYear,
            String lastYearType,
            String lastYearClassificationYear,
            String lastYearDataYear,
            List<String> historyLabels
    ) {
        static EnterpriseTypeHistory empty() {
            return new EnterpriseTypeHistory(null, null, null, null, null, List.of());
        }
    }

    private record ParsedMsmePayload(
            boolean transientError,
            int httpStatus,
            String message,
            String msmeStatus,
            String udyamNumber,
            String enterpriseName,
            String enterpriseType,
            String classificationYear,
            String lastYearEnterpriseType,
            String lastYearClassificationYear,
            String lastYearDataYear,
            List<String> classificationHistory,
            List<String> nicActivityCodes,
            String organizationType,
            String majorActivity,
            String dateOfIncorporation,
            String dateOfCommencement,
            String dateOfUdyamRegistration,
            String socialCategory,
            String dic,
            String msmeDi,
            String state,
            String district,
            String pincode,
            String mobile,
            String email,
            String pdfBase64
    ) {
        static ParsedMsmePayload error(int httpStatus, String message) {
            return new ParsedMsmePayload(
                    true, httpStatus, message, "DATA_UNAVAILABLE",
                    null, null, null, null, null, null, null, List.of(), List.of(),
                    null, null, null, null, null, null, null, null, null, null, null, null, null, null
            );
        }

        static ParsedMsmePayload empty() {
            return new ParsedMsmePayload(
                    false, 200, null, null,
                    null, null, null, null, null, null, null, List.of(), List.of(),
                    null, null, null, null, null, null, null, null, null, null, null, null, null, null
            );
        }
    }
}
