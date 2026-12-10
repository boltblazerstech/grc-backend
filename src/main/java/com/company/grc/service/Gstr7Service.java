package com.company.grc.service;

import com.company.grc.dto.ApiDto;
import com.company.grc.dto.DeepvueGstDto;
import com.company.grc.dto.PanGstr7DataResponse;
import com.company.grc.entity.GstDetailsEntity;
import com.company.grc.entity.PanHsnConfigEntity;
import com.company.grc.repository.GstDetailsRepository;
import com.company.grc.repository.HsnCategoryRepository;
import com.company.grc.repository.PanHsnConfigRepository;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class Gstr7Service {

    private static final Pattern VALID_GSTD_PATTERN =
            Pattern.compile("^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][0-9A-Z]D[0-9A-Z]$");

    private final PanHsnConfigRepository panHsnConfigRepository;
    private final GstDetailsRepository gstDetailsRepository;
    private final HsnCategoryRepository hsnCategoryRepository;
    private final RpacpcApiService rpacpcApiService;
    private final GstFetchService gstFetchService;
    private final Gstr7FilingService gstr7FilingService;
    private final GrcCalculationService grcCalculationService;

    @Transactional
    public PanHsnConfigEntity saveOrUpdateHsn(String pan, Long categoryId, String updatedBy) {
        pan = pan != null ? pan.trim().toUpperCase() : pan;
        PanHsnConfigEntity config = panHsnConfigRepository.findById(pan)
                .orElse(new PanHsnConfigEntity());
        config.setPan(pan);
        config.setCategoryId(categoryId);

        boolean isScrap = false;
        if (categoryId != null) {
            isScrap = hsnCategoryRepository.findById(categoryId)
                    .map(c -> "Scrap".equalsIgnoreCase(c.getName() != null ? c.getName().trim() : ""))
                    .orElse(false);
        }
        config.setIsApplicable(isScrap);

        config.setUpdatedBy(updatedBy);
        return panHsnConfigRepository.save(config);
    }

    @Transactional
    public GstDetailsEntity markGstinAsGstd(String gstin, String gstdNo) {
        GstDetailsEntity gstDetails = gstDetailsRepository.findById(gstin)
                .orElseThrow(() -> new IllegalArgumentException("GSTIN not found: " + gstin));

        if (gstdNo != null && !gstdNo.trim().isEmpty()) {
            gstDetails.setGstdNo(gstdNo.trim());
        } else {
            gstDetails.setGstdNo(null);
        }

        return gstDetailsRepository.save(gstDetails);
    }

    @Transactional
    public GstDetailsEntity updateGstr7Data(String gstin, String status, Integer delayCount, Integer missedCount) {
        GstDetailsEntity gstDetails = gstDetailsRepository.findById(gstin)
                .orElseThrow(() -> new IllegalArgumentException("GSTIN not found: " + gstin));

        gstDetails.setGstr7Status(status);
        if (delayCount != null) {
            gstDetails.setGstr7DelayCount(delayCount);
        }
        if (missedCount != null) {
            gstDetails.setGstr7MissedCount(missedCount);
        }
        gstDetails.setGstr7LastUpdated(LocalDateTime.now());

        return gstDetailsRepository.save(gstDetails);
    }

    @Transactional
    public GstDetailsEntity syncGstr7Filing(String gstin) {
        GstDetailsEntity gstDetails = gstDetailsRepository.findById(gstin)
                .orElseThrow(() -> new IllegalArgumentException("GSTIN not found: " + gstin));

        String gstdNo = gstDetails.getGstdNo();
        if (gstdNo == null || gstdNo.trim().isEmpty()) {
            throw new IllegalArgumentException("Cannot auto-fetch GSTR-7: Vendor does not have a registered TDS GSTIN.");
        }

        // Set Last Updated Timestamp
        gstDetails.setGstr7LastUpdated(LocalDateTime.now());

        // If status is null or NA, initialize it to active regular status
        if (gstDetails.getGstr7Status() == null || "NA".equalsIgnoreCase(gstDetails.getGstr7Status().trim())
                || "Not Updated".equalsIgnoreCase(gstDetails.getGstr7Status().trim())) {
            gstDetails.setGstr7Status("Regular filing without delay");
            if (gstDetails.getGstr7DelayCount() == null) gstDetails.setGstr7DelayCount(0);
            if (gstDetails.getGstr7MissedCount() == null) gstDetails.setGstr7MissedCount(0);
        }

        return gstDetailsRepository.save(gstDetails);
    }

    @Transactional
    public PanHsnConfigEntity setTdsApplicability(String pan, Boolean isApplicable, String updatedBy) {
        pan = pan != null ? pan.trim().toUpperCase() : pan;
        PanHsnConfigEntity config = panHsnConfigRepository.findById(pan)
                .orElse(new PanHsnConfigEntity());
        config.setPan(pan);
        config.setIsApplicable(Boolean.TRUE.equals(isApplicable));
        config.setUpdatedBy(updatedBy);
        return panHsnConfigRepository.save(config);
    }

    /**
     * Automatically syncs GSTR-7 details for a newly arrived vendor if GSTR-7 has not been checked yet.
     * Reuses PAN-level applicability when a sibling GSTIN was already confirmed non-TDS to avoid extra API calls.
     */
    public void syncGstr7IfUnchecked(String gstin, String updatedBy) {
        if (gstin == null || gstin.trim().isBlank()) {
            return;
        }
        String cleanGstin = gstin.trim().toUpperCase(Locale.ENGLISH);
        GstDetailsEntity details = gstDetailsRepository.findById(cleanGstin)
                .or(() -> gstDetailsRepository.findByGstinNormalized(cleanGstin))
                .orElse(null);
        if (details == null || details.getGstr7LastUpdated() != null) {
            return;
        }

        String existingGstd = normalizeValidGstdNo(details.getGstdNo());
        String pan = resolvePan(details, cleanGstin);
        if (existingGstd == null && pan != null) {
            Optional<PanHsnConfigEntity> panCfg = panHsnConfigRepository.findById(pan);
            if (panCfg.isPresent() && Boolean.FALSE.equals(panCfg.get().getIsApplicable())) {
                gstr7FilingService.clearFilingDetailsAndMarkNa(cleanGstin, null);
                return;
            }
        }

        syncGstr7DataOnly(cleanGstin, updatedBy);
    }

    /**
     * Fetches and persists GSTR-7 registration and monthly filings without triggering score recalculation.
     */
    public void syncGstr7DataOnly(String gstin, String updatedBy) {
        if (gstin == null || gstin.trim().isBlank()) {
            throw new IllegalArgumentException("GSTIN cannot be empty.");
        }
        String cleanGstin = gstin.trim().toUpperCase(Locale.ENGLISH);
        GstDetailsEntity details = gstDetailsRepository.findById(cleanGstin)
                .or(() -> gstDetailsRepository.findByGstinNormalized(cleanGstin))
                .orElseGet(() -> gstDetailsRepository.save(GstDetailsEntity.builder()
                        .gstin(cleanGstin)
                        .createdAt(LocalDateTime.now())
                        .delayCountGstr1(0)
                        .delayCountGstr3b(0)
                        .build()));

        String pan = resolvePan(details, cleanGstin);
        if (pan == null) {
            throw new IllegalArgumentException("Could not derive a valid 10-character PAN for GSTIN: " + cleanGstin);
        }

        if (details.getPanNumber() == null || details.getPanNumber().isBlank()) {
            details.setPanNumber(pan);
            gstDetailsRepository.save(details);
        }

        String actor = (updatedBy != null && !updatedBy.isBlank()) ? updatedBy.trim() : null;
        String existingGstd = normalizeValidGstdNo(details.getGstdNo());
        String tdsGstin;

        if (existingGstd != null) {
            tdsGstin = existingGstd;
            log.info("[GSTR7 Sync] Reusing stored GSTR-7 number {} for vendor {} — skipping bv012 PAN-to-GST call and calling bv010 directly",
                    tdsGstin, cleanGstin);
            if (!tdsGstin.equals(details.getGstdNo())) {
                details.setGstdNo(tdsGstin);
                gstDetailsRepository.save(details);
            }
            if (!isPanMarkedApplicable(pan)) {
                setTdsApplicability(pan, true, actor);
            }
        } else {
            log.info("[GSTR7 Sync] Calling RPACPC bv012 for PAN {} (vendor GSTIN {})", pan, cleanGstin);
            JsonNode panResponse = rpacpcApiService.fetchGstinsByPan(pan);
            ensureRpacpcSuccess(panResponse, "bv012", pan);

            Optional<String> discoveredTdsGstin = findTdsGstinFromBv012(panResponse);
            if (discoveredTdsGstin.isEmpty()) {
                log.info("[GSTR7 Sync] No 'D' TDS GSTIN found for PAN {} -> marking NA", pan);
                setTdsApplicability(pan, false, actor);
                gstr7FilingService.clearFilingDetailsAndMarkNa(cleanGstin, null);
                return;
            }

            tdsGstin = discoveredTdsGstin.get();
            log.info("[GSTR7 Sync] Found TDS GSTIN {} for PAN {} -> calling bv010", tdsGstin, pan);
            setTdsApplicability(pan, true, actor);

            // Save discovered gstdNo before calling bv010 so GSTR 7 number is retained even if bv010 fails
            details.setGstdNo(tdsGstin);
            gstDetailsRepository.save(details);
        }

        JsonNode gstResponse = rpacpcApiService.fetchGstDetails(tdsGstin);
        ensureRpacpcSuccess(gstResponse, "bv010", tdsGstin);

        List<GeminiService.ParsedRecord> gstr7Records = extractGstr7RecordsFromBv010(gstResponse);
        if (gstr7Records.isEmpty()) {
            gstr7FilingService.clearFilingDetailsAndMarkNa(cleanGstin, tdsGstin);
        } else {
            gstr7FilingService.saveFilingDetails(cleanGstin, gstr7Records);
        }
    }

    /**
     * Manually refreshes GSTR-7 compliance for a vendor GSTIN:
     * 1. If a valid GSTR-7 TDS GSTIN (gstdNo) is already saved on the vendor, skips RPACPC bv012 (PAN -> GSTINs)
     *    and directly queries RPACPC bv010 for the latest filing status.
     * 2. Otherwise extracts PAN and calls RPACPC bv012 (PAN -> GSTINs) to find any GSTIN whose 14th character is 'D'.
     * 3. If none exists: clears GSTR-7 data, marks status NA / tdsApplicable=false, skips bv010.
     * 4. If resolved: persists gstdNo & tdsApplicable=true, fetches bv010 filings, saves history, and recalculates GRC score.
     */
    public ApiDto.GstAppDetailsResponse refreshGstr7FromApi(String gstin, String updatedBy) {
        String cleanGstin = gstin != null ? gstin.trim().toUpperCase(Locale.ENGLISH) : null;
        String actor = (updatedBy != null && !updatedBy.isBlank()) ? updatedBy.trim() : null;
        syncGstr7DataOnly(cleanGstin, actor);
        grcCalculationService.recalculateStoredScore(cleanGstin, actor);
        return grcCalculationService.getDetailsWithScore(cleanGstin);
    }

    private String normalizeValidGstdNo(String rawGstd) {
        if (rawGstd == null) return null;
        String clean = rawGstd.trim().toUpperCase(Locale.ENGLISH);
        return VALID_GSTD_PATTERN.matcher(clean).matches() ? clean : null;
    }

    private boolean isPanMarkedApplicable(String pan) {
        return panHsnConfigRepository.findById(pan)
                .map(cfg -> Boolean.TRUE.equals(cfg.getIsApplicable()))
                .orElse(false);
    }

    Optional<String> findTdsGstinFromBv012(JsonNode panResponse) {
        if (panResponse == null) return Optional.empty();
        JsonNode data = panResponse.has("data") ? panResponse.get("data") : panResponse;
        JsonNode listNode = data.path("gstin_res_list");
        if (!listNode.isArray()) {
            return Optional.empty();
        }

        String firstTds = null;
        for (JsonNode item : listNode) {
            String candidate = item.path("gstin").asText("").trim().toUpperCase(Locale.ENGLISH);
            if (candidate.length() == 15 && candidate.charAt(13) == 'D') {
                String authStatus = item.path("auth_status").asText("").trim();
                if ("Active".equalsIgnoreCase(authStatus)) {
                    return Optional.of(candidate);
                }
                if (firstTds == null) {
                    firstTds = candidate;
                }
            }
        }
        return Optional.ofNullable(firstTds);
    }

    List<GeminiService.ParsedRecord> extractGstr7RecordsFromBv010(JsonNode gstResponse) {
        List<DeepvueGstDto.FilingEntry> entries = gstFetchService.extractRpacpcFilingEntries(gstResponse);
        List<GeminiService.ParsedRecord> records = new ArrayList<>();
        for (DeepvueGstDto.FilingEntry entry : entries) {
            if (entry.getReturnType() == null) continue;
            String normalizedType = entry.getReturnType()
                    .replace("-", "")
                    .replaceAll("\\s+", "")
                    .toUpperCase(Locale.ENGLISH);
            if (!"GSTR7".equals(normalizedType)) continue;

            YearMonth ym = gstFetchService.parseFilingMonth(entry.getFinancialYear(), entry.getTaxPeriod());
            if (ym == null) continue;

            LocalDate filedDate = gstFetchService.parseFlexibleDate(entry.getDateOfFiling());
            records.add(new GeminiService.ParsedRecord(
                    ym.toString(),
                    filedDate != null ? filedDate.toString() : null
            ));
        }
        return records;
    }

    private String resolvePan(GstDetailsEntity details, String gstin) {
        String pan = details.getPanNumber();
        if (pan != null) {
            pan = pan.trim().toUpperCase(Locale.ENGLISH);
            if (pan.length() == 10) return pan;
        }
        if (gstin != null && gstin.length() >= 12) {
            return gstin.substring(2, 12).toUpperCase(Locale.ENGLISH);
        }
        return null;
    }

    private void ensureRpacpcSuccess(JsonNode root, String apiLabel, String target) {
        if (root == null) {
            throw new RuntimeException("RPACPC " + apiLabel + " returned empty response for " + target);
        }
        String status = root.path("status").asText("").trim();
        JsonNode errNode = root.path("error");
        boolean hasExplicitError = !errNode.isMissingNode() && !errNode.isNull()
                && (!errNode.isTextual() || !errNode.asText("").isBlank());
        boolean failedStatus = "FAILED".equalsIgnoreCase(status) || "ERROR".equalsIgnoreCase(status)
                || "FAILURE".equalsIgnoreCase(status);
        if (failedStatus || (!root.path("data").isObject() && hasExplicitError)) {
            String msg = root.path("message").asText("").trim();
            if (msg.isBlank() && hasExplicitError) {
                msg = errNode.isTextual() ? errNode.asText() : errNode.toString();
            }
            throw new RuntimeException("RPACPC " + apiLabel + " failed for " + target + ": "
                    + (msg.isBlank() ? "Unknown error" : msg));
        }
    }

    @Transactional(readOnly = true)
    public List<PanGstr7DataResponse> fetchAllPanGstr7Data() {
        List<GstDetailsEntity> allGstDetails = gstDetailsRepository.findAll();

        Map<String, List<GstDetailsEntity>> groupedByPan = allGstDetails.stream()
                .filter(g -> g.getPanNumber() != null && !g.getPanNumber().trim().isEmpty())
                .collect(Collectors.groupingBy(GstDetailsEntity::getPanNumber));

        Map<String, PanHsnConfigEntity> allConfigs = panHsnConfigRepository.findAll().stream()
                .collect(Collectors.toMap(c -> c.getPan() != null ? c.getPan().trim().toUpperCase() : "", c -> c, (a, b) -> a));

        log.info("[GSTR7] pan_hsn_config rows: {}, applicable PANs: {}",
                allConfigs.size(),
                allConfigs.entrySet().stream()
                        .filter(e -> Boolean.TRUE.equals(e.getValue().getIsApplicable()))
                        .map(Map.Entry::getKey).collect(Collectors.toList()));
        log.info("[GSTR7] gst_details PANs sample: {}",
                groupedByPan.keySet().stream().limit(5).collect(Collectors.toList()));

        return groupedByPan.entrySet().stream()
                .map(entry -> {
                    String pan = entry.getKey() != null ? entry.getKey().trim().toUpperCase() : "";
                    PanHsnConfigEntity config = allConfigs.get(pan);

                    List<PanGstr7DataResponse.GstinData> gstinDataList = entry.getValue().stream()
                            .map(g -> PanGstr7DataResponse.GstinData.builder()
                                    .gstin(g.getGstin())
                                    .gstr7Status(g.getGstr7Status())
                                    .gstr7DelayCount(g.getGstr7DelayCount())
                                    .gstr7MissedCount(g.getGstr7MissedCount())
                                    .gstr7LastUpdated(g.getGstr7LastUpdated())
                                    .gstType(g.getGstType())
                                    .gstdNo(g.getGstdNo())
                                    .tradeName(g.getTradeName())
                                    .legalName(g.getLegalName())
                                    .createdAt(g.getCreatedAt())
                                    .build())
                            .collect(Collectors.toList());

                    String companyName = entry.getValue().stream()
                            .filter(g -> g.getLegalName() != null && !g.getLegalName().trim().isEmpty())
                            .map(GstDetailsEntity::getLegalName)
                            .findFirst()
                            .orElse(entry.getValue().stream()
                                    .filter(g -> g.getTradeName() != null && !g.getTradeName().trim().isEmpty())
                                    .map(GstDetailsEntity::getTradeName)
                                    .findFirst()
                                    .orElse(""));

                    return PanGstr7DataResponse.builder()
                            .panNumber(pan)
                            .companyName(companyName)
                            .isApplicable(config != null ? config.getIsApplicable() : null)
                            .gstins(gstinDataList)
                            .build();
                })
                .collect(Collectors.toList());
    }
}
