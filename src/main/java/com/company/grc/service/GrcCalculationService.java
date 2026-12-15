package com.company.grc.service;

import com.company.grc.config.GrcScoreConfig;
import com.company.grc.dto.ApiDto;
import com.company.grc.dto.MsmeDto;
import com.company.grc.entity.GrcScoreEntity;
import com.company.grc.entity.GstDetailsEntity;
import com.company.grc.entity.MsmeDetailsEntity;
import com.company.grc.repository.GrcScoreRepository;
import com.company.grc.repository.GstDetailsRepository;
import com.company.grc.repository.PanHsnConfigRepository;
import com.company.grc.repository.HsnCategoryRepository;
import com.company.grc.repository.Gstr7FilingDetailRepository;
import com.company.grc.repository.Gstr7ReviewRepository;
import com.company.grc.repository.MsmeDetailsRepository;
import com.company.grc.entity.PanHsnConfigEntity;
import com.company.grc.entity.HsnCategoryEntity;
import com.company.grc.rule.GrcRuleEngine;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;

import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Collectors;

@Slf4j
@Service
public class GrcCalculationService {

    private final GstFetchService gstFetchService;
    private final GrcRuleEngine ruleEngine;
    private final GrcScoreRepository grcScoreRepository;
    private final GstDetailsRepository gstDetailsRepository;
    private final GrcScoreConfig config;
    private final PanHsnConfigRepository panHsnConfigRepository;
    private final HsnCategoryRepository hsnCategoryRepository;
    private final Gstr7FilingDetailRepository gstr7FilingDetailRepository;
    private final Gstr7ReviewRepository gstr7ReviewRepository;
    private final MsmeService msmeService;
    private final MsmeDetailsRepository msmeDetailsRepository;
    private final Gstr7Service gstr7Service;

    private static final long DETAILS_CACHE_SOFT_TTL_MS = 30_000L;
    private static final long DETAILS_CACHE_HARD_TTL_MS = 300_000L;
    private volatile List<ApiDto.GstAppDetailsResponse> cachedDetailsList;
    private volatile long cachedDetailsAtMs = 0L;
    private final Object detailsCacheLock = new Object();
    private final java.util.concurrent.atomic.AtomicBoolean asyncRefreshRunning =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    @org.springframework.beans.factory.annotation.Value("${app.frontend.url:https://grc.scrapli.in}")
    private String frontendBaseUrl;

    public String buildReportUrl(String gstin) {
        if (gstin == null || gstin.isBlank()) return null;
        String base = (frontendBaseUrl != null && !frontendBaseUrl.isBlank()) ? frontendBaseUrl.trim() : "https://grc.scrapli.in";
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/vendor-report/" + gstin.trim().toUpperCase();
    }

    public GrcCalculationService(GstFetchService gstFetchService,
            GrcRuleEngine ruleEngine,
            GrcScoreRepository grcScoreRepository,
            GstDetailsRepository gstDetailsRepository,
            GrcScoreConfig config,
            PanHsnConfigRepository panHsnConfigRepository,
            HsnCategoryRepository hsnCategoryRepository,
            Gstr7FilingDetailRepository gstr7FilingDetailRepository,
            Gstr7ReviewRepository gstr7ReviewRepository,
            MsmeService msmeService,
            MsmeDetailsRepository msmeDetailsRepository) {
        this(gstFetchService, ruleEngine, grcScoreRepository, gstDetailsRepository, config,
                panHsnConfigRepository, hsnCategoryRepository, gstr7FilingDetailRepository,
                gstr7ReviewRepository, msmeService, msmeDetailsRepository, null);
    }

    @Autowired
    public GrcCalculationService(GstFetchService gstFetchService,
            GrcRuleEngine ruleEngine,
            GrcScoreRepository grcScoreRepository,
            GstDetailsRepository gstDetailsRepository,
            GrcScoreConfig config,
            PanHsnConfigRepository panHsnConfigRepository,
            HsnCategoryRepository hsnCategoryRepository,
            Gstr7FilingDetailRepository gstr7FilingDetailRepository,
            Gstr7ReviewRepository gstr7ReviewRepository,
            MsmeService msmeService,
            MsmeDetailsRepository msmeDetailsRepository,
            @Lazy Gstr7Service gstr7Service) {
        this.gstFetchService = gstFetchService;
        this.ruleEngine = ruleEngine;
        this.grcScoreRepository = grcScoreRepository;
        this.gstDetailsRepository = gstDetailsRepository;
        this.config = config;
        this.panHsnConfigRepository = panHsnConfigRepository;
        this.hsnCategoryRepository = hsnCategoryRepository;
        this.gstr7FilingDetailRepository = gstr7FilingDetailRepository;
        this.gstr7ReviewRepository = gstr7ReviewRepository;
        this.msmeService = msmeService;
        this.msmeDetailsRepository = msmeDetailsRepository;
        this.gstr7Service = gstr7Service;
    }

    /**
     * Main entry point: get or create a GRC score for a GSTIN.
     *
     * Flow:
     * 1. If a GRC score already exists, return it immediately (with DB-first MSME auto-fetch if missing).
     * 2. If new/unscored: fetch GSTN details + GSTR-1/GSTR-3B, auto-fetch GSTR-7 if unchecked,
     *    auto-fetch MSME status, and calculate/persist GRC score.
     */
    public ApiDto.GrcResponse calculateScore(String gstin) {
        String trimmedGstin = (gstin != null) ? gstin.trim().toUpperCase(java.util.Locale.ROOT) : null;
        gstFetchService.validateGstin(trimmedGstin);

        Optional<GrcScoreEntity> existingScoreOpt = grcScoreRepository.findById(trimmedGstin);
        Optional<GstDetailsEntity> existingDetailsOpt = gstDetailsRepository.findById(trimmedGstin);

        existingDetailsOpt.ifPresent(d -> {
            if (Boolean.TRUE.equals(d.getIsTrashed())) {
                d.setIsTrashed(false);
                gstDetailsRepository.save(d);
                invalidateDetailsCache();
            }
        });

        // Return existing data without re-calling GST/GSTR-7 APIs; MSME check uses DB-first and auto-fetches only if missing locally
        if (existingScoreOpt.isPresent()) {
            GrcScoreEntity existingScore = existingScoreOpt.get();
            return buildGrcResponse(
                    trimmedGstin,
                    existingScore.getScore(),
                    existingScore.getCalculatedAt(),
                    existingScore.getUpdatedBy(),
                    existingDetailsOpt.orElse(null),
                    fetchMsmeSafely(trimmedGstin)
            );
        }

        // New or unscored GSTIN -> auto-populate GSTN/GSTR-1/GSTR-3B, GSTR-7, and MSME before scoring
        GstDetailsEntity details = gstFetchService.getGstDetails(trimmedGstin);

        if (Boolean.TRUE.equals(details.getApiError())) {
            MsmeDto.MsmeDetailsResponse msmeResponse = fetchMsmeSafely(trimmedGstin);
            GrcScoreEntity errorScore = GrcScoreEntity.builder()
                    .gstin(trimmedGstin)
                    .score(config.DUMMY_DEFAULT_SCORE)
                    .calculatedAt(LocalDateTime.now())
                    .updatedBy("Error-Default")
                    .build();
            grcScoreRepository.save(errorScore);
            invalidateDetailsCache();
            return buildGrcResponse(
                    trimmedGstin,
                    config.DUMMY_DEFAULT_SCORE,
                    errorScore.getCalculatedAt(),
                    errorScore.getUpdatedBy(),
                    details,
                    msmeResponse
            );
        }

        fetchGstr7Safely(trimmedGstin);
        MsmeDto.MsmeDetailsResponse msmeResponse = fetchMsmeSafely(trimmedGstin);

        recalculateStoredScore(trimmedGstin);
        GrcScoreEntity scoreEntity = grcScoreRepository.findById(trimmedGstin)
                .orElseThrow(() -> new RuntimeException("Score not found after recalculation for: " + trimmedGstin));
        GstDetailsEntity freshDetails = gstDetailsRepository.findById(trimmedGstin).orElse(details);

        return buildGrcResponse(
                trimmedGstin,
                scoreEntity.getScore(),
                scoreEntity.getCalculatedAt(),
                scoreEntity.getUpdatedBy(),
                freshDetails,
                msmeResponse
        );
    }

    public ApiDto.GrcResponse forceCalculateScore(String gstin) {
        String trimmedGstin = (gstin != null) ? gstin.trim().toUpperCase(java.util.Locale.ROOT) : null;
        GstDetailsEntity details = gstFetchService.getGstDetails(trimmedGstin);
        if (details != null && !Boolean.TRUE.equals(details.getApiError())) {
            fetchGstr7Safely(trimmedGstin);
        }
        MsmeDto.MsmeDetailsResponse msmeResponse = fetchMsmeSafely(trimmedGstin);
        recalculateStoredScore(trimmedGstin);

        GrcScoreEntity scoreEntity = grcScoreRepository.findById(trimmedGstin)
                .orElseThrow(() -> new RuntimeException("Score not found after recalculation for: " + trimmedGstin));
        GstDetailsEntity freshDetails = gstDetailsRepository.findById(trimmedGstin).orElse(details);

        return buildGrcResponse(
                trimmedGstin,
                scoreEntity.getScore(),
                scoreEntity.getCalculatedAt(),
                scoreEntity.getUpdatedBy(),
                freshDetails,
                msmeResponse
        );
    }

    private void fetchGstr7Safely(String gstin) {
        if (gstr7Service == null) {
            return;
        }
        try {
            gstr7Service.syncGstr7IfUnchecked(gstin, "ScrapDMS-Auto");
        } catch (Exception ex) {
            log.warn("GSTR-7 auto-sync skipped for GSTIN {} during calculation: {}", gstin, ex.getMessage());
        }
    }

    private ApiDto.GrcResponse buildGrcResponse(String gstin,
                                                Integer score,
                                                LocalDateTime calculatedAt,
                                                String scoreUpdatedBy,
                                                GstDetailsEntity details,
                                                MsmeDto.MsmeDetailsResponse msme) {
        String gstr7Status = details != null
                ? buildGstr7FilingStatus(details.getGstr7Status(), details.getGstr7DelayCount(), details.getGstr7MissedCount())
                : "NA";
        boolean isApiError = details != null && Boolean.TRUE.equals(details.getApiError());
        boolean isErrorDefault = "Error-Default".equalsIgnoreCase(scoreUpdatedBy);
        boolean scoreUnavailable = score == null || isApiError || isErrorDefault;
        return ApiDto.GrcResponse.builder()
                .gstin(gstin)
                .grcScore(scoreUnavailable ? "NA" : score)
                .calculatedAt(scoreUnavailable ? "NA" : calculatedAt)
                .gstr7FilingStatus(gstr7Status)
                .reportUrl(buildReportUrl(gstin))
                .msme(msme)
                .build();
    }

    private MsmeDto.MsmeDetailsResponse fetchMsmeSafely(String gstin) {
        try {
            return msmeService.getMsmeDetails(gstin, false, false);
        } catch (Exception ex) {
            log.warn("MSME lookup failed gracefully for GSTIN {} during GRC calculation: {}", gstin, ex.getMessage());
            String cleanGstin = gstin != null ? gstin.trim().toUpperCase(java.util.Locale.ROOT) : null;
            String pan = (cleanGstin != null && cleanGstin.length() >= 12) ? cleanGstin.substring(2, 12) : null;
            return MsmeDto.MsmeDetailsResponse.builder()
                    .gstin(cleanGstin)
                    .panNumber(pan)
                    .msmeStatus("DATA_UNAVAILABLE")
                    .fromDatabase(false)
                    .source("MSME_LOOKUP_ERROR")
                    .message("MSME details temporarily unavailable: " + ex.getMessage())
                    .build();
        }
    }

    /** Formats the human-readable GSTR-7 filing status string for API consumers. */
    private String buildGstr7FilingStatus(String status, Integer delayCount, Integer missedCount) {
        if (status == null || status.isBlank()) return "NA";
        int d = (delayCount != null) ? delayCount : 0;
        int m = (missedCount != null) ? missedCount : 0;
        return switch (status.trim()) {
            case "Regular without delay" -> "Regular with no delays";
            case "Regular with Delay" -> {
                if (m > 0) {
                    yield d + " delay" + (d == 1 ? "" : "s") + " and " + m + " missed";
                }
                yield "Regular with " + d + " delay" + (d == 1 ? "" : "s");
            }
            case "Missed" -> m + " missed";
            case "NA" -> "NA";
            default -> status;
        };
    }

    // ── Detail retrieval ──────────────────────────────────────────────────────

    private ApiDto.GstAppDetailsResponse buildResponse(GstDetailsEntity details,
                                                        boolean includeBreakdown,
                                                        boolean includePrivate) {
        String gstin = details.getGstin();
        ComplianceRetentionService.ReconciledDelay rec1 = ComplianceRetentionService.reconcileDelayAndMonths(
                details.getDelayCountGstr1(), details.getDelayedMonthsGstr1());
        ComplianceRetentionService.ReconciledDelay rec3b = ComplianceRetentionService.reconcileDelayAndMonths(
                details.getDelayCountGstr3b(), details.getDelayedMonthsGstr3b());
        ApiDto.GstAppDetailsResponse.GstAppDetailsResponseBuilder builder = ApiDto.GstAppDetailsResponse.builder()
                .gstin(gstin)
                .gstType(details.getGstType())
                .tradeName(details.getTradeName())
                .legalName(details.getLegalName())
                .registrationDate(details.getRegistrationDate())
                .gstStatus(details.getGstStatus())
                .address(details.getAddress())
                .lastApiSync(details.getLastApiSync())
                .aggregateTurnover(details.getAggregateTurnover())
                .delayCountGstr1(rec1.count())
                .delayCountGstr3b(rec3b.count())
                .delayedMonthsGstr1(rec1.months())
                .delayedMonthsGstr3b(rec3b.months())
                .source(details.getSource())
                .apiError(details.getApiError())
                .dataSource(details.getDataSource())
                .panNumber(details.getPanNumber())
                .promoters(details.getPromoters())
                .createdAt(details.getCreatedAt())
                .gstdNo(details.getGstdNo())
                .gstr7Status(details.getGstr7Status())
                .gstr7DelayCount(details.getGstr7DelayCount())
                .gstr7MissedCount(details.getGstr7MissedCount())
                .gstr7LastUpdated(details.getGstr7LastUpdated())
                .aadhaarValidation(details.getAadhaarValidation())
                .coreActivity(details.getCoreActivity())
                .reportUrl(buildReportUrl(gstin));

        gstr7FilingDetailRepository.findByGstinOrderByReturnPeriodDesc(gstin).stream().findFirst()
                .ifPresent(f -> builder.gstr7LastReturnPeriod(f.getReturnPeriod()));

        String pan = details.getPanNumber();
        if (pan != null) pan = pan.trim().toUpperCase();
        
        // Fallback to deriving PAN from GSTIN if missing or invalid
        if ((pan == null || pan.length() < 10) && gstin != null && gstin.length() >= 12) {
            pan = gstin.substring(2, 12).toUpperCase();
        }

        if (pan != null) {
            panHsnConfigRepository.findById(pan).ifPresent(config -> {
                if (config.getCategoryId() != null) {
                    hsnCategoryRepository.findById(config.getCategoryId()).ifPresent(cat -> {
                        builder.categoryName(cat.getName());
                    });
                }
                builder.tdsApplicable(config.getIsApplicable());
            });
        }

        // Database-only MSME attachment (₹0 cost, never invokes external RPACPC API here)
        String cleanGstin = gstin != null ? gstin.trim().toUpperCase() : null;
        Optional<MsmeDetailsEntity> msmeOpt = cleanGstin != null
                ? msmeDetailsRepository.findByGstinIgnoreCase(cleanGstin)
                : Optional.empty();
        if (msmeOpt.isEmpty() && pan != null && !pan.isBlank()) {
            msmeOpt = msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc(pan);
        }
        msmeOpt.ifPresent(m -> builder.msme(msmeService.toDatabaseSummary(m)));

        if (includePrivate) {
            builder.mobile(details.getMobile()).email(details.getEmail());
        }

        grcScoreRepository.findById(gstin).ifPresent(score -> {
            builder.grcScore(score.getScore())
                    .scoreCalculatedAt(score.getCalculatedAt())
                    .updatedBy(score.getUpdatedBy());
            if (includeBreakdown) {
                try {
                    builder.scoreBreakdown(ruleEngine.calculateBreakdown(details));
                } catch (Exception e) {
                    System.err.println("Error calculating breakdown for " + gstin + ": " + e.getMessage());
                }
            }
        });

        return builder.build();
    }

    @Transactional(readOnly = true)
    public ApiDto.GstAppDetailsResponse getDetailsWithScore(String gstin) {
        GstDetailsEntity details = gstDetailsRepository.findById(gstin)
                .orElseThrow(() -> new RuntimeException("GSTIN not found: " + gstin));
        return buildResponse(details, true, false);
    }

    @Transactional(readOnly = true)
    public ApiDto.GstAppDetailsResponse getDetailsWithScoreAdmin(String gstin) {
        GstDetailsEntity details = gstDetailsRepository.findById(gstin)
                .orElseThrow(() -> new RuntimeException("GSTIN not found: " + gstin));
        return buildResponse(details, true, true);
    }

    @Transactional(readOnly = true)
    public ApiDto.GstAppDetailsResponse getDetailsWithScore(GstDetailsEntity details) {
        return buildResponse(details, false, false);
    }

    @Transactional
    public void trashGstin(String gstin) {
        gstDetailsRepository.trashGstinNative(gstin);
        invalidateDetailsCache();
    }

    @Transactional
    public void restoreGstin(String gstin) {
        gstDetailsRepository.restoreGstinNative(gstin);
        invalidateDetailsCache();
    }

    @Transactional(readOnly = true)
    public List<ApiDto.GstAppDetailsResponse> getAllTrashed() {
        return gstDetailsRepository.findAllTrashedNative().stream()
                .map(d -> buildResponse(d, false, true))
                .collect(Collectors.toList());
    }

    public void invalidateDetailsCache() {
        cachedDetailsList = null;
        cachedDetailsAtMs = 0L;
    }

    @org.springframework.context.event.EventListener
    public void onDashboardCacheEvict(DashboardCacheEvictEvent event) {
        invalidateDetailsCache();
    }

    public void warmDetailsCache() {
        try {
            long start = System.currentTimeMillis();
            List<ApiDto.GstAppDetailsResponse> warmed = getAllDetailsWithScores();
            log.info("[Cache] Pre-warmed Dashboard snapshot ({} records in {} ms)",
                    warmed != null ? warmed.size() : 0,
                    System.currentTimeMillis() - start);
        } catch (Exception e) {
            log.warn("[Cache] Dashboard cache warm-up skipped: {}", e.getMessage());
        }
    }

    public List<ApiDto.GstAppDetailsResponse> getAllDetailsWithScores() {
        long now = System.currentTimeMillis();
        List<ApiDto.GstAppDetailsResponse> snapshot = cachedDetailsList;
        long ageMs = now - cachedDetailsAtMs;
        if (snapshot != null && ageMs < DETAILS_CACHE_HARD_TTL_MS) {
            if (ageMs >= DETAILS_CACHE_SOFT_TTL_MS && asyncRefreshRunning.compareAndSet(false, true)) {
                java.util.concurrent.CompletableFuture.runAsync(() -> {
                    try {
                        List<ApiDto.GstAppDetailsResponse> refreshed = computeAllDetailsWithScores();
                        cachedDetailsList = refreshed;
                        cachedDetailsAtMs = System.currentTimeMillis();
                    } catch (Exception e) {
                        log.warn("[Cache] Background Dashboard refresh skipped: {}", e.getMessage());
                    } finally {
                        asyncRefreshRunning.set(false);
                    }
                });
            }
            return snapshot;
        }
        synchronized (detailsCacheLock) {
            now = System.currentTimeMillis();
            snapshot = cachedDetailsList;
            if (snapshot != null && (now - cachedDetailsAtMs) < DETAILS_CACHE_HARD_TTL_MS) {
                return snapshot;
            }
            List<ApiDto.GstAppDetailsResponse> fresh = computeAllDetailsWithScores();
            cachedDetailsList = fresh;
            cachedDetailsAtMs = System.currentTimeMillis();
            return fresh;
        }
    }

    private List<ApiDto.GstAppDetailsResponse> computeAllDetailsWithScores() {
        List<GstDetailsEntity> allDetails = gstDetailsRepository.findAll();
        List<GrcScoreEntity> allScores = grcScoreRepository.findAll();
        log.info("[Score] grc_score rows={}, gst_details rows={}", allScores.size(), allDetails.size());
        if (!allScores.isEmpty()) {
            GrcScoreEntity sample = allScores.get(0);
            log.info("[Score] sample grc_score gstin='{}' score={}", sample.getGstin(), sample.getScore());
        }
        if (!allDetails.isEmpty()) {
            log.info("[Score] sample gst_details gstin='{}'", allDetails.get(0).getGstin());
        }
        Map<String, GrcScoreEntity> scoreMap = allScores.stream()
                .collect(Collectors.toMap(GrcScoreEntity::getGstin, s -> s));

        Map<String, PanHsnConfigEntity> panConfigMap = panHsnConfigRepository.findAll().stream()
                .collect(Collectors.toMap(
                        c -> c.getPan() != null ? c.getPan().trim().toUpperCase() : "",
                        c -> c,
                        (a, b) -> a));

        Map<Long, HsnCategoryEntity> categoryMap = hsnCategoryRepository.findAll().stream()
                .collect(Collectors.toMap(HsnCategoryEntity::getId, c -> c));

        Map<String, String> lastReturnPeriodMap = new java.util.HashMap<>();
        List<Object[]> latestPeriodRows = gstr7FilingDetailRepository.findLatestReturnPeriodsByGstin();
        if (latestPeriodRows != null && !latestPeriodRows.isEmpty()) {
            for (Object[] row : latestPeriodRows) {
                if (row != null && row.length >= 2 && row[0] != null) {
                    lastReturnPeriodMap.put(String.valueOf(row[0]), row[1] != null ? String.valueOf(row[1]) : null);
                }
            }
        } else {
            List<com.company.grc.entity.Gstr7FilingDetailEntity> fallbackFilings = gstr7FilingDetailRepository.findAll();
            if (fallbackFilings != null && !fallbackFilings.isEmpty()) {
                lastReturnPeriodMap.putAll(fallbackFilings.stream()
                        .collect(Collectors.groupingBy(
                                com.company.grc.entity.Gstr7FilingDetailEntity::getGstin,
                                Collectors.collectingAndThen(
                                        Collectors.maxBy(java.util.Comparator.comparing(com.company.grc.entity.Gstr7FilingDetailEntity::getReturnPeriod)),
                                        opt -> opt.map(com.company.grc.entity.Gstr7FilingDetailEntity::getReturnPeriod).orElse(null)
                                )
                        )));
            }
        }

        List<MsmeDetailsEntity> allMsme = loadLightMsmeEntities();
        Map<String, MsmeDetailsEntity> msmeByGstin = new java.util.HashMap<>();
        Map<String, MsmeDetailsEntity> msmeByPan = new java.util.HashMap<>();
        for (MsmeDetailsEntity m : allMsme) {
            if (m.getGstin() != null && !m.getGstin().isBlank()) {
                msmeByGstin.put(m.getGstin().trim().toUpperCase(), m);
            }
            if (m.getPanNumber() != null && !m.getPanNumber().isBlank()) {
                String pKey = m.getPanNumber().trim().toUpperCase();
                MsmeDetailsEntity existing = msmeByPan.get(pKey);
                if (existing == null || (m.getLastFetchedAt() != null
                        && (existing.getLastFetchedAt() == null || m.getLastFetchedAt().isAfter(existing.getLastFetchedAt())))) {
                    msmeByPan.put(pKey, m);
                }
            }
        }

        return allDetails.stream()
                .map(details -> {
                    ComplianceRetentionService.ReconciledDelay rec1 = ComplianceRetentionService.reconcileDelayAndMonths(
                            details.getDelayCountGstr1(), details.getDelayedMonthsGstr1());
                    ComplianceRetentionService.ReconciledDelay rec3b = ComplianceRetentionService.reconcileDelayAndMonths(
                            details.getDelayCountGstr3b(), details.getDelayedMonthsGstr3b());
                    ApiDto.GstAppDetailsResponse.GstAppDetailsResponseBuilder builder =
                            ApiDto.GstAppDetailsResponse.builder()
                                    .gstin(details.getGstin())
                                    .tradeName(details.getTradeName())
                                    .legalName(details.getLegalName())
                                    .gstStatus(details.getGstStatus())
                                    .delayCountGstr1(rec1.count())
                                    .delayCountGstr3b(rec3b.count())
                                    .delayedMonthsGstr1(rec1.months())
                                    .delayedMonthsGstr3b(rec3b.months())
                                    .lastApiSync(details.getLastApiSync())
                                    .registrationDate(details.getRegistrationDate())
                                    .aggregateTurnover(details.getAggregateTurnover())
                                    .gstType(details.getGstType())
                                    .address(details.getAddress())
                                    .source(details.getSource())
                                    .apiError(details.getApiError())
                                    .dataSource(details.getDataSource())
                                    .panNumber(details.getPanNumber())
                                    .promoters(details.getPromoters())
                                    .mobile(details.getMobile())
                                    .email(details.getEmail())
                                    .createdAt(details.getCreatedAt())
                                    .gstdNo(details.getGstdNo())
                                    .gstr7Status(details.getGstr7Status())
                                    .gstr7DelayCount(details.getGstr7DelayCount())
                                    .gstr7MissedCount(details.getGstr7MissedCount())
                                    .gstr7LastUpdated(details.getGstr7LastUpdated())
                                    .aadhaarValidation(details.getAadhaarValidation())
                                    .coreActivity(details.getCoreActivity())
                                    .gstr7LastReturnPeriod(lastReturnPeriodMap.get(details.getGstin()))
                                    .reportUrl(buildReportUrl(details.getGstin()));

                    String pan = details.getPanNumber();
                    if (pan != null) pan = pan.trim().toUpperCase();
                    
                    if ((pan == null || pan.length() < 10) && details.getGstin() != null && details.getGstin().length() >= 12) {
                        pan = details.getGstin().substring(2, 12).toUpperCase();
                    }

                    if (pan != null) {
                        PanHsnConfigEntity config = panConfigMap.get(pan);
                        if (config != null) {
                            if (config.getCategoryId() != null) {
                                HsnCategoryEntity cat = categoryMap.get(config.getCategoryId());
                                if (cat != null) {
                                    builder.categoryName(cat.getName());
                                }
                            }
                            builder.tdsApplicable(config.getIsApplicable());
                        }
                    }

                    String cleanGstinKey = details.getGstin() != null ? details.getGstin().trim().toUpperCase() : null;
                    MsmeDetailsEntity msmeEntity = cleanGstinKey != null ? msmeByGstin.get(cleanGstinKey) : null;
                    if (msmeEntity == null && pan != null) {
                        msmeEntity = msmeByPan.get(pan);
                    }
                    if (msmeEntity != null) {
                        builder.msme(msmeService.toDatabaseSummary(msmeEntity));
                    }

                    GrcScoreEntity score = scoreMap.get(details.getGstin());
                    if (score != null) {
                        builder.grcScore(score.getScore())
                                .scoreCalculatedAt(score.getCalculatedAt())
                                .updatedBy(score.getUpdatedBy());
                    }
                    return builder.build();
                })
                .collect(Collectors.toList());
    }

    private List<MsmeDetailsEntity> loadLightMsmeEntities() {
        List<MsmeDetailsRepository.MsmeLightRow> lightRows = msmeDetailsRepository.findAllLightRows();
        if (lightRows == null || lightRows.isEmpty()) {
            return msmeDetailsRepository.findAll();
        }
        List<MsmeDetailsEntity> result = new java.util.ArrayList<>(lightRows.size());
        for (MsmeDetailsRepository.MsmeLightRow row : lightRows) {
            if (row == null) continue;
            result.add(MsmeDetailsEntity.builder()
                    .gstin(row.getGstin())
                    .panNumber(row.getPanNumber())
                    .msmeStatus(row.getMsmeStatus())
                    .udyamNumber(row.getUdyamNumber())
                    .enterpriseName(row.getEnterpriseName())
                    .enterpriseType(row.getEnterpriseType())
                    .organizationType(row.getOrganizationType())
                    .majorActivity(row.getMajorActivity())
                    .dateOfIncorporation(row.getDateOfIncorporation())
                    .dateOfCommencement(row.getDateOfCommencement())
                    .dateOfUdyamRegistration(row.getDateOfUdyamRegistration())
                    .socialCategory(row.getSocialCategory())
                    .dic(row.getDic())
                    .msmeDi(row.getMsmeDi())
                    .state(row.getState())
                    .district(row.getDistrict())
                    .pincode(row.getPincode())
                    .mobile(row.getMobile())
                    .email(row.getEmail())
                    .lastFetchedAt(row.getLastFetchedAt())
                    .isManual(row.getIsManual())
                    .rawResponseJson(row.getRawResponseJsonLight())
                    .build());
        }
        return result;
    }

    // ── Update / Override ─────────────────────────────────────────────────────

    @Transactional
    public ApiDto.GstAppDetailsResponse updateGstDetails(String gstin, ApiDto.GstDetailsUpdateRequest request) {
        GstDetailsEntity details = gstDetailsRepository.findById(gstin)
                .orElseThrow(() -> new RuntimeException("GSTIN not found: " + gstin));

        if (request.getGstType() != null) details.setGstType(request.getGstType());
        if (request.getTradeName() != null) details.setTradeName(request.getTradeName());
        if (request.getLegalName() != null) details.setLegalName(request.getLegalName());
        if (request.getRegistrationDate() != null) details.setRegistrationDate(request.getRegistrationDate());
        if (request.getGstStatus() != null) details.setGstStatus(request.getGstStatus());
        if (request.getAddress() != null) details.setAddress(request.getAddress());
        if (request.getAggregateTurnover() != null) details.setAggregateTurnover(request.getAggregateTurnover());
        Integer prevGstr1 = details.getDelayCountGstr1();
        Integer prevGstr3b = details.getDelayCountGstr3b();

        if (request.getDelayCountGstr1() != null) details.setDelayCountGstr1(request.getDelayCountGstr1());
        if (request.getDelayCountGstr3b() != null) details.setDelayCountGstr3b(request.getDelayCountGstr3b());

        applyUpdatedMonthsAndCount(
                request.getDelayCountGstr1(),
                prevGstr1,
                request.getDelayedMonthsGstr1(),
                details::setDelayCountGstr1,
                details::setDelayedMonthsGstr1);
        applyUpdatedMonthsAndCount(
                request.getDelayCountGstr3b(),
                prevGstr3b,
                request.getDelayedMonthsGstr3b(),
                details::setDelayCountGstr3b,
                details::setDelayedMonthsGstr3b);
        if (request.getMobile() != null) details.setMobile(request.getMobile());
        if (request.getEmail() != null) details.setEmail(request.getEmail());
        if (request.getPanNumber() != null) details.setPanNumber(request.getPanNumber());
        if (request.getPromoters() != null) details.setPromoters(request.getPromoters());

        // Mark as manual override — apiError is intentionally NOT cleared here.
        // If the API previously failed for this GSTIN it should remain flagged permanently
        // so bulk refresh continues to skip it (no wasted API quota).
        details.setSource("Manual");
        details.setDataSource("Manual");
        details.setLastApiSync(LocalDateTime.now());
        gstDetailsRepository.save(details);

        recalculateStoredScore(gstin, request.getUpdatedBy());
        return getDetailsWithScore(gstin);
    }

    private void applyUpdatedMonthsAndCount(
            Integer newCount,
            Integer prevCount,
            String rawMonths,
            Consumer<Integer> countSetter,
            Consumer<String> monthsSetter) {
        if (newCount != null && newCount == 0) {
            monthsSetter.accept(null);
            countSetter.accept(0);
            return;
        }
        if (rawMonths != null) {
            String pruned = ComplianceRetentionService.pruneTo18MonthWindow(rawMonths);
            monthsSetter.accept(pruned);
            if (pruned != null) {
                countSetter.accept(ComplianceRetentionService.countMonthsIn18MonthWindow(pruned));
            } else if (newCount != null && !newCount.equals(prevCount)) {
                monthsSetter.accept(null);
            }
            return;
        }
        if (newCount != null && !newCount.equals(prevCount)) {
            monthsSetter.accept(null);
        }
    }

    @Transactional
    public ApiDto.GstAppDetailsResponse overrideGrcScore(String gstin, Integer newScore) {
        gstDetailsRepository.findById(gstin)
                .orElseThrow(() -> new RuntimeException("GSTIN not found. Cannot override score."));

        GrcScoreEntity scoreEntity = GrcScoreEntity.builder()
                .gstin(gstin)
                .score(newScore)
                .calculatedAt(LocalDateTime.now())
                .updatedBy("super_admin_manual")
                .build();
        grcScoreRepository.save(scoreEntity);
        invalidateDetailsCache();
        return getDetailsWithScore(gstin);
    }

    // ── Admin Refresh from API ────────────────────────────────────────────────

    /**
     * Refreshes GSTIN data from Deepvue API.
     * If gstins is null/empty: refreshes all non-error GSTINs (bulk, skips error ones).
     * If gstins is provided: refreshes exactly those GSTINs (admin explicitly chose them, even errors).
     * Returns per-GSTIN result map.
     */
    @Transactional
    public Map<String, String> refreshFromApi(List<String> gstins, String updatedBy) {
        List<String> toRefresh;
        if (gstins == null || gstins.isEmpty()) {
            toRefresh = gstDetailsRepository.findByApiErrorFalseOrApiErrorIsNull()
                    .stream().map(GstDetailsEntity::getGstin).collect(Collectors.toList());
        } else {
            toRefresh = gstins.stream().map(String::trim).collect(Collectors.toList());
        }

        Map<String, String> results = new LinkedHashMap<>();
        for (String gstin : toRefresh) {
            try {
                gstFetchService.refreshFromApi(gstin);
                recalculateStoredScore(gstin, updatedBy);
                results.put(gstin, "refreshed");
            } catch (Exception e) {
                results.put(gstin, "error: " + e.getMessage());
            }
        }
        return results;
    }

    // ── Score calculation internals ───────────────────────────────────────────

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recalculateStoredScore(String gstin, String updatedBy) {
        GstDetailsEntity details = gstDetailsRepository.findById(gstin)
                .orElseThrow(() -> new RuntimeException("GSTIN not found: " + gstin));

        BigDecimal rawScore = ruleEngine.calculateScore(details);
        Integer score = rawScore.setScale(0, java.math.RoundingMode.HALF_UP).intValue();

        GrcScoreEntity scoreEntity = GrcScoreEntity.builder()
                .gstin(gstin)
                .score(score)
                .calculatedAt(LocalDateTime.now())
                .updatedBy(updatedBy)
                .build();
        grcScoreRepository.save(scoreEntity);
        invalidateDetailsCache();
    }

    @Transactional
    public void recalculateStoredScore(String gstin) {
        recalculateStoredScore(gstin, null);
    }

    @Transactional
    public void deleteGstDetails(String gstin) {
        gstr7FilingDetailRepository.deleteByGstin(gstin);
        gstr7ReviewRepository.deleteByGstin(gstin);
        grcScoreRepository.deleteById(gstin);
        gstDetailsRepository.deleteById(gstin);
        invalidateDetailsCache();
    }

    @Transactional
    public void recalculateAll() {
        List<String> allGstins = gstDetailsRepository.findAllGstins();
        for (String gstin : allGstins) {
            recalculateStoredScore(gstin);
        }
    }

    @Transactional
    public int cleanupInvalidRecords() {
        List<String> allGstins = gstDetailsRepository.findAllGstins();
        int count = 0;
        for (String gstin : allGstins) {
            try {
                String trimmed = gstin != null ? gstin.trim() : null;
                gstFetchService.validateGstin(trimmed);
            } catch (IllegalArgumentException e) {
                deleteGstDetails(gstin);
                count++;
            }
        }
        return count;
    }

    public record NewVendorItem(
            String gstin,
            String companyName,
            String gstStatus,
            String dataSource,
            String gstdNo,
            Boolean tdsApplicable,
            String gstr7Status,
            Integer gstr7DelayCount,
            Integer gstr7MissedCount,
            String createdAt
    ) {}

    @Transactional(readOnly = true)
    public List<NewVendorItem> getNewVendors(Pageable pageable) {
        List<GstDetailsEntity> vendors = gstDetailsRepository.findNewVendors(pageable);

        Map<String, PanHsnConfigEntity> panConfigMap = panHsnConfigRepository.findAll().stream()
                .collect(Collectors.toMap(
                        c -> c.getPan() != null ? c.getPan().trim().toUpperCase() : "",
                        c -> c,
                        (a, b) -> a));

        return vendors.stream()
                .map(g -> {
                    String pan = g.getPanNumber() != null ? g.getPanNumber().trim().toUpperCase() : "";
                    PanHsnConfigEntity config = panConfigMap.get(pan);
                    return new NewVendorItem(
                            g.getGstin(),
                            g.getLegalName() != null && !g.getLegalName().isBlank() ? g.getLegalName()
                                    : g.getTradeName() != null ? g.getTradeName() : "",
                            g.getGstStatus(),
                            g.getDataSource(),
                            g.getGstdNo(),
                            config != null ? config.getIsApplicable() : null,
                            g.getGstr7Status(),
                            g.getGstr7DelayCount(),
                            g.getGstr7MissedCount(),
                            g.getCreatedAt() != null ? g.getCreatedAt().toString() : null
                    );
                })
                .toList();
    }
}
