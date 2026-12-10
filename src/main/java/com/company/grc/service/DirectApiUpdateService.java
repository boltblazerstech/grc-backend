package com.company.grc.service;

import com.company.grc.dto.ApiDto;
import com.company.grc.dto.ClientDto;
import com.company.grc.dto.MsmeDto;
import com.company.grc.entity.GstDetailsEntity;
import com.company.grc.entity.MsmeDetailsEntity;
import com.company.grc.repository.GstDetailsRepository;
import com.company.grc.repository.MsmeDetailsRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Orchestrates Direct API Update for a vendor GSTIN using strict cycle-date unlock thresholds
 * measured from the last successful update:
 * - GSTN & GST Returns (GSTR-1: 10th, GSTR-3B: 21st): locked until the next 21st of the month after last update
 * - GSTR-7 (11th): locked until the next 11th of the month after last update
 * - MSME Status (1st April): locked until the next 1st April after last update
 */
@Service
public class DirectApiUpdateService {

    private static final Logger log = LoggerFactory.getLogger(DirectApiUpdateService.class);
    static final int GST_CYCLE_DAY = 21;
    static final int GSTR7_CYCLE_DAY = 11;
    private static final DateTimeFormatter DISPLAY_DATE_FMT = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH);

    private final GstDetailsRepository gstDetailsRepository;
    private final MsmeDetailsRepository msmeDetailsRepository;
    private final GstFetchService gstFetchService;
    private final GrcCalculationService grcCalculationService;
    private final Gstr7Service gstr7Service;
    private final MsmeService msmeService;
    private final ClientService clientService;
    private final ConcurrentHashMap<String, Object> panLocks = new ConcurrentHashMap<>();

    @Autowired
    public DirectApiUpdateService(
            GstDetailsRepository gstDetailsRepository,
            MsmeDetailsRepository msmeDetailsRepository,
            GstFetchService gstFetchService,
            GrcCalculationService grcCalculationService,
            Gstr7Service gstr7Service,
            MsmeService msmeService,
            ClientService clientService) {
        this.gstDetailsRepository = gstDetailsRepository;
        this.msmeDetailsRepository = msmeDetailsRepository;
        this.gstFetchService = gstFetchService;
        this.grcCalculationService = grcCalculationService;
        this.gstr7Service = gstr7Service;
        this.msmeService = msmeService;
        this.clientService = clientService;
    }

    public ApiDto.DirectApiUpdateResponse directUpdateVendor(String gstin, String updatedBy) {
        return directUpdateVendor(gstin, updatedBy, LocalDateTime.now());
    }

    ApiDto.DirectApiUpdateResponse directUpdateVendor(String gstin, String updatedBy, LocalDateTime referenceNow) {
        String cleanGstin = gstin != null ? gstin.trim().toUpperCase(Locale.ENGLISH) : null;
        gstFetchService.validateGstin(cleanGstin);

        String actor = (updatedBy != null && !updatedBy.isBlank()) ? updatedBy.trim() : "Direct API Update";
        LocalDateTime now = referenceNow != null ? referenceNow : LocalDateTime.now();

        GstDetailsEntity gstBefore = findGstEntity(cleanGstin).orElse(null);

        // 1. GSTN & GST Returns (GSTR-1: 10th, GSTR-3B: 21st): locked until next 21st after last successful update
        LocalDateTime lastSuccessfulGst = ClientService.resolveSuccessfulGstSyncTimestamp(
                gstBefore, gstBefore != null ? gstBefore.getGstStatus() : null);
        boolean gstDue = isMonthlyCycleDue(lastSuccessfulGst, GST_CYCLE_DAY, now);

        String gstOutcome;
        String gstMessage;
        if (!gstDue) {
            LocalDate nextGstDate = computeNextMonthlyCycleDate(lastSuccessfulGst, GST_CYCLE_DAY);
            gstOutcome = "skipped";
            gstMessage = "GSTN, GSTR-1 (10th) & GSTR-3B (21st) next enabled on " + nextGstDate.format(DISPLAY_DATE_FMT) + ".";
        } else {
            try {
                Map<String, String> refreshResult = grcCalculationService.refreshFromApi(List.of(cleanGstin), actor);
                String status = refreshResult != null ? refreshResult.get(cleanGstin) : null;
                if ("refreshed".equals(status)) {
                    gstOutcome = "updated";
                    gstMessage = "GSTN, GSTR-1 and GSTR-3B refreshed from API.";
                } else {
                    gstOutcome = "error";
                    gstMessage = status != null ? status : "GST refresh failed for GSTIN " + cleanGstin;
                }
            } catch (Exception ex) {
                log.warn("Direct API Update GST refresh failed for {}: {}", cleanGstin, ex.getMessage());
                gstOutcome = "error";
                gstMessage = ex.getMessage() != null ? ex.getMessage() : "GST refresh failed";
            }
        }

        // Reload GST record so newly created entities or preserved fields are visible to GSTR-7 / MSME steps
        GstDetailsEntity gstCurrent = findGstEntity(cleanGstin).orElse(gstBefore);

        // 2. GSTR-7 (11th of every month): locked until next 11th after last successful update
        LocalDateTime lastSuccessfulGstr7 = gstCurrent != null ? gstCurrent.getGstr7LastUpdated() : null;
        boolean gstr7Due = isMonthlyCycleDue(lastSuccessfulGstr7, GSTR7_CYCLE_DAY, now);

        String gstr7Outcome;
        String gstr7Message;
        if (!gstr7Due) {
            LocalDate nextGstr7Date = computeNextMonthlyCycleDate(lastSuccessfulGstr7, GSTR7_CYCLE_DAY);
            gstr7Outcome = "skipped";
            gstr7Message = "GSTR-7 next enabled on " + nextGstr7Date.format(DISPLAY_DATE_FMT) + " (11th monthly cycle).";
        } else {
            try {
                gstr7Service.refreshGstr7FromApi(cleanGstin, actor);
                gstr7Outcome = "updated";
                gstr7Message = "GSTR-7 refreshed from API.";
            } catch (Exception ex) {
                log.warn("Direct API Update GSTR-7 refresh failed for {}: {}", cleanGstin, ex.getMessage());
                gstr7Outcome = "error";
                gstr7Message = ex.getMessage() != null ? ex.getMessage() : "GSTR-7 refresh failed";
            }
        }

        // 3. MSME Status (annual 1st April cycle & > 6 months since last successful update; serialized per PAN)
        String pan = extractPan(gstCurrent, cleanGstin);
        String lockKey = pan != null ? pan : cleanGstin;
        String msmeOutcome;
        String msmeMessage;

        synchronized (panLocks.computeIfAbsent(lockKey, k -> new Object())) {
            MsmeDetailsEntity freshestMsme = findFreshestMsme(cleanGstin, pan);
            LocalDateTime lastSuccessfulMsme = ClientService.resolveSuccessfulMsmeTimestamp(freshestMsme);
            boolean msmeDue = isMsmeCycleDue(lastSuccessfulMsme, now);

            if (!msmeDue) {
                LocalDate nextMsmeDate = computeNextMsmeEligibleDate(lastSuccessfulMsme);
                msmeOutcome = "skipped";
                msmeMessage = "MSME status next enabled on " + nextMsmeDate.format(DISPLAY_DATE_FMT) + " (annual 1st April cycle).";
            } else {
                try {
                    MsmeDto.MsmeDetailsResponse msmeResp = msmeService.getMsmeDetails(cleanGstin, true, true);
                    String src = msmeResp != null ? msmeResp.getSource() : null;
                    if (msmeResp == null
                            || "API_ERROR".equalsIgnoreCase(src)
                            || "BLOCKED_LIMIT".equalsIgnoreCase(src)) {
                        msmeOutcome = "error";
                        msmeMessage = msmeResp != null && msmeResp.getMessage() != null
                                ? msmeResp.getMessage()
                                : "MSME refresh failed";
                    } else {
                        msmeOutcome = "updated";
                        msmeMessage = "MSME status refreshed from API.";
                    }
                } catch (Exception ex) {
                    log.warn("Direct API Update MSME refresh failed for {}: {}", cleanGstin, ex.getMessage());
                    msmeOutcome = "error";
                    msmeMessage = ex.getMessage() != null ? ex.getMessage() : "MSME refresh failed";
                }
            }
        }

        GstDetailsEntity gstAfter = findGstEntity(cleanGstin).orElse(gstCurrent);
        MsmeDetailsEntity msmeAfter = findFreshestMsme(cleanGstin, extractPan(gstAfter, cleanGstin));

        int updatedCount = ("updated".equals(gstOutcome) ? 1 : 0)
                + ("updated".equals(gstr7Outcome) ? 1 : 0)
                + ("updated".equals(msmeOutcome) ? 1 : 0);
        int errorCount = ("error".equals(gstOutcome) ? 1 : 0)
                + ("error".equals(gstr7Outcome) ? 1 : 0)
                + ("error".equals(msmeOutcome) ? 1 : 0);

        String overallStatus;
        if (errorCount == 0) {
            overallStatus = updatedCount > 0 ? "updated" : "up_to_date";
        } else {
            overallStatus = updatedCount > 0 ? "partial_error" : "error";
        }

        LocalDateTime finalGstTs = ClientService.resolveSuccessfulGstSyncTimestamp(
                gstAfter, gstAfter != null ? gstAfter.getGstStatus() : null);
        LocalDateTime finalGstr7Ts = gstAfter != null ? gstAfter.getGstr7LastUpdated() : null;
        LocalDateTime finalMsmeTs = ClientService.resolveSuccessfulMsmeTimestamp(msmeAfter);

        ClientDto.MappedVendorDto updatedVendor = null;
        try {
            updatedVendor = clientService.getMappedVendorByGstin(cleanGstin);
        } catch (Exception ex) {
            log.debug("Could not load MappedVendorDto after Direct API Update for {}: {}", cleanGstin, ex.getMessage());
        }

        return ApiDto.DirectApiUpdateResponse.builder()
                .gstin(cleanGstin)
                .status(overallStatus)
                .gstStatus(gstOutcome)
                .gstr7Status(gstr7Outcome)
                .msmeStatus(msmeOutcome)
                .gstMessage(gstMessage)
                .gstr7Message(gstr7Message)
                .msmeMessage(msmeMessage)
                .lastApiSync(finalGstTs)
                .gstr7LastUpdated(finalGstr7Ts)
                .msmeLastFetchedAt(finalMsmeTs)
                .vendor(updatedVendor)
                .build();
    }

    static boolean isMonthlyCycleDue(LocalDateTime lastSuccess, int cycleDay, LocalDateTime now) {
        if (lastSuccess == null) {
            return true;
        }
        LocalDate nextCycleDate = getNextMonthlyCycleDateAfter(lastSuccess.toLocalDate(), cycleDay);
        return !now.toLocalDate().isBefore(nextCycleDate);
    }

    static LocalDate computeNextMonthlyCycleDate(LocalDateTime lastSuccess, int cycleDay) {
        if (lastSuccess == null) {
            return LocalDate.now();
        }
        return getNextMonthlyCycleDateAfter(lastSuccess.toLocalDate(), cycleDay);
    }

    static LocalDate getNextMonthlyCycleDateAfter(LocalDate date, int cycleDay) {
        int clampedSame = Math.min(cycleDay, date.lengthOfMonth());
        LocalDate sameMonthCycle = date.withDayOfMonth(clampedSame);
        if (date.isBefore(sameMonthCycle)) {
            return sameMonthCycle;
        }
        LocalDate nextMonth = date.plusMonths(1);
        int clampedNext = Math.min(cycleDay, nextMonth.lengthOfMonth());
        return nextMonth.withDayOfMonth(clampedNext);
    }

    static boolean isMsmeCycleDue(LocalDateTime lastSuccess, LocalDateTime now) {
        if (lastSuccess == null) {
            return true;
        }
        LocalDate nextApril1 = getNextAprilFirstAfter(lastSuccess.toLocalDate());
        return !now.toLocalDate().isBefore(nextApril1);
    }

    static LocalDate computeNextMsmeEligibleDate(LocalDateTime lastSuccess) {
        if (lastSuccess == null) {
            return LocalDate.now();
        }
        return getNextAprilFirstAfter(lastSuccess.toLocalDate());
    }

    static LocalDate getNextAprilFirstAfter(LocalDate date) {
        LocalDate aprilSameYear = LocalDate.of(date.getYear(), 4, 1);
        return date.isBefore(aprilSameYear) ? aprilSameYear : LocalDate.of(date.getYear() + 1, 4, 1);
    }

    private Optional<GstDetailsEntity> findGstEntity(String cleanGstin) {
        Optional<GstDetailsEntity> opt = gstDetailsRepository.findById(cleanGstin);
        if (opt.isEmpty()) {
            opt = gstDetailsRepository.findByGstinNormalized(cleanGstin);
        }
        return opt;
    }

    private MsmeDetailsEntity findFreshestMsme(String cleanGstin, String cleanPan) {
        MsmeDetailsEntity byGstin = msmeDetailsRepository.findByGstinIgnoreCase(cleanGstin).orElse(null);
        MsmeDetailsEntity byPan = (cleanPan != null && !cleanPan.isBlank())
                ? msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc(cleanPan).orElse(null)
                : null;
        return ClientService.pickFreshestMsme(byGstin, byPan);
    }

    private String extractPan(GstDetailsEntity gst, String cleanGstin) {
        if (gst != null && gst.getPanNumber() != null && !gst.getPanNumber().isBlank()) {
            return gst.getPanNumber().trim().toUpperCase(Locale.ENGLISH);
        }
        if (cleanGstin != null && cleanGstin.length() >= 12) {
            return cleanGstin.substring(2, 12);
        }
        return null;
    }
}
