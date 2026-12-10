package com.company.grc.service;

import com.company.grc.dto.ExternalApiHitDto;
import com.company.grc.entity.ExternalApiHitLogEntity;
import com.company.grc.repository.ExternalApiHitLogRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class ExternalApiHitLogService {

    private static final int DEFAULT_DAYS = 30;
    private static final int MAX_ERROR_LENGTH = 1000;
    private static final ZoneId IST_ZONE = ExternalApiHitLogEntity.IST_ZONE;

    private final ExternalApiHitLogRepository repository;
    private final TransactionTemplate requiresNewTx;

    public ExternalApiHitLogService(ExternalApiHitLogRepository repository) {
        this(repository, null);
    }

    @Autowired
    public ExternalApiHitLogService(ExternalApiHitLogRepository repository,
                                    PlatformTransactionManager transactionManager) {
        this.repository = repository;
        if (transactionManager != null) {
            TransactionTemplate template = new TransactionTemplate(transactionManager);
            template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            this.requiresNewTx = template;
        } else {
            this.requiresNewTx = null;
        }
    }

    /**
     * Persists a single outbound external API hit in an isolated transaction so
     * caller failures never drop audit logs and logging errors never abort API calls.
     */
    public void recordHit(String apiType,
                          String provider,
                          String endpoint,
                          String identifier,
                          Integer httpStatus,
                          boolean success,
                          Long latencyMs,
                          String errorMessage) {
        try {
            LocalDateTime now = LocalDateTime.now(IST_ZONE);
            String safeError = errorMessage;
            if (safeError != null && safeError.length() > MAX_ERROR_LENGTH) {
                safeError = safeError.substring(0, MAX_ERROR_LENGTH);
            }

            ExternalApiHitLogEntity entry = ExternalApiHitLogEntity.builder()
                    .apiType(normalizeUpper(apiType, "UNKNOWN"))
                    .provider(normalizeUpper(provider, "RPACPC"))
                    .endpoint(endpoint)
                    .identifier(normalizeUpper(identifier, null))
                    .callDate(now.toLocalDate())
                    .calledAt(now)
                    .httpStatus(httpStatus)
                    .success(success)
                    .latencyMs(latencyMs)
                    .errorMessage(safeError)
                    .build();

            if (requiresNewTx != null) {
                requiresNewTx.executeWithoutResult(status -> repository.save(entry));
            } else {
                repository.save(entry);
            }
        } catch (Exception e) {
            System.err.println("[ExternalApiHitLogService] Failed to persist API hit log ("
                    + apiType + " / " + identifier + "): " + e.getMessage());
        }
    }

    public ExternalApiHitDto.DailyHitsDashboardResponse getDailyStats(LocalDate fromDate,
                                                                      LocalDate toDate,
                                                                      Integer days,
                                                                      String apiTypeFilter,
                                                                      int recentLimit) {
        LocalDate today = LocalDate.now(IST_ZONE);
        LocalDate resolvedTo = toDate != null ? toDate : today;
        int resolvedDays = (days != null && days > 0) ? Math.min(days, 3650) : DEFAULT_DAYS;
        LocalDate resolvedFrom = fromDate != null ? fromDate : resolvedTo.minusDays(resolvedDays - 1L);
        if (resolvedFrom.isAfter(resolvedTo)) {
            resolvedFrom = resolvedTo;
        }

        List<Map<String, Object>> rawSummary = repository.getDailyHitSummary(resolvedFrom, resolvedTo);
        List<ExternalApiHitDto.DailySummaryRow> dailyRows = new ArrayList<>();
        ExternalApiHitDto.DailySummaryRow todayRow = ExternalApiHitDto.DailySummaryRow.builder()
                .date(today.toString())
                .build();

        long sumMsme = 0;
        long sumGstToCompany = 0;
        long sumPanToGst = 0;
        long sumTotal = 0;
        long sumSuccess = 0;
        long sumFailed = 0;

        if (rawSummary != null) {
            for (Map<String, Object> row : rawSummary) {
                String dateStr = extractDateString(row);
                long msme = extractLong(row, "msmeHits");
                long gst = extractLong(row, "gstToCompanyHits");
                long pan = extractLong(row, "panToGstHits");
                long total = extractLong(row, "totalHits");
                long ok = extractLong(row, "successHits");
                long fail = extractLong(row, "failedHits");

                ExternalApiHitDto.DailySummaryRow item = ExternalApiHitDto.DailySummaryRow.builder()
                        .date(dateStr)
                        .msmeHits(msme)
                        .gstToCompanyHits(gst)
                        .panToGstHits(pan)
                        .totalHits(total)
                        .successHits(ok)
                        .failedHits(fail)
                        .build();
                dailyRows.add(item);

                if (today.toString().equals(dateStr)) {
                    todayRow = item;
                }

                sumMsme += msme;
                sumGstToCompany += gst;
                sumPanToGst += pan;
                sumTotal += total;
                sumSuccess += ok;
                sumFailed += fail;
            }
        }

        // Ensure today row still reflects live today metrics even if filter is narrower
        if (!todayRow.getDate().equals(today.toString()) || todayRow.getTotalHits() == 0) {
            List<Map<String, Object>> todayRaw = repository.getDailyHitSummary(today, today);
            if (todayRaw != null && !todayRaw.isEmpty()) {
                Map<String, Object> r = todayRaw.get(0);
                todayRow = ExternalApiHitDto.DailySummaryRow.builder()
                        .date(today.toString())
                        .msmeHits(extractLong(r, "msmeHits"))
                        .gstToCompanyHits(extractLong(r, "gstToCompanyHits"))
                        .panToGstHits(extractLong(r, "panToGstHits"))
                        .totalHits(extractLong(r, "totalHits"))
                        .successHits(extractLong(r, "successHits"))
                        .failedHits(extractLong(r, "failedHits"))
                        .build();
            }
        }

        ExternalApiHitDto.DailySummaryRow periodTotals = ExternalApiHitDto.DailySummaryRow.builder()
                .date(resolvedFrom + " to " + resolvedTo)
                .msmeHits(sumMsme)
                .gstToCompanyHits(sumGstToCompany)
                .panToGstHits(sumPanToGst)
                .totalHits(sumTotal)
                .successHits(sumSuccess)
                .failedHits(sumFailed)
                .build();

        String normalizedType = normalizeFilterType(apiTypeFilter);
        int boundedLimit = Math.max(1, Math.min(recentLimit, 200));
        PageRequest page = PageRequest.of(0, boundedLimit);
        List<ExternalApiHitLogEntity> recentEntities = normalizedType == null
                ? repository.findByCallDateBetweenOrderByCalledAtDescIdDesc(resolvedFrom, resolvedTo, page)
                : repository.findByCallDateBetweenAndApiTypeOrderByCalledAtDescIdDesc(resolvedFrom, resolvedTo, normalizedType, page);

        return ExternalApiHitDto.DailyHitsDashboardResponse.builder()
                .fromDate(resolvedFrom.toString())
                .toDate(resolvedTo.toString())
                .today(todayRow)
                .periodTotals(periodTotals)
                .dailyRows(dailyRows)
                .recentLogs(toRecentRows(recentEntities))
                .build();
    }

    public List<ExternalApiHitDto.RecentHitRow> getRecentLogs(LocalDate date, String apiTypeFilter, int limit) {
        String normalizedType = normalizeFilterType(apiTypeFilter);
        int boundedLimit = Math.max(1, Math.min(limit, 300));
        PageRequest page = PageRequest.of(0, boundedLimit);
        List<ExternalApiHitLogEntity> entities;
        if (date != null) {
            entities = normalizedType == null
                    ? repository.findByCallDateBetweenOrderByCalledAtDescIdDesc(date, date, page)
                    : repository.findByCallDateBetweenAndApiTypeOrderByCalledAtDescIdDesc(date, date, normalizedType, page);
        } else {
            entities = normalizedType == null
                    ? repository.findByOrderByCalledAtDescIdDesc(page)
                    : repository.findByApiTypeOrderByCalledAtDescIdDesc(normalizedType, page);
        }
        return toRecentRows(entities);
    }

    private List<ExternalApiHitDto.RecentHitRow> toRecentRows(List<ExternalApiHitLogEntity> entities) {
        List<ExternalApiHitDto.RecentHitRow> result = new ArrayList<>();
        if (entities == null) {
            return result;
        }
        for (ExternalApiHitLogEntity e : entities) {
            result.add(ExternalApiHitDto.RecentHitRow.builder()
                    .id(e.getId())
                    .apiType(e.getApiType())
                    .provider(e.getProvider())
                    .endpoint(e.getEndpoint())
                    .identifier(e.getIdentifier())
                    .callDate(e.getCallDate() != null ? e.getCallDate().toString() : null)
                    .calledAt(e.getCalledAt() != null
                            ? e.getCalledAt().atZone(IST_ZONE).toOffsetDateTime().toString()
                            : null)
                    .httpStatus(e.getHttpStatus())
                    .success(e.isSuccess())
                    .latencyMs(e.getLatencyMs())
                    .errorMessage(e.getErrorMessage())
                    .build());
        }
        return result;
    }

    private String normalizeFilterType(String apiType) {
        if (apiType == null || apiType.isBlank() || "ALL".equalsIgnoreCase(apiType.trim())) {
            return null;
        }
        return apiType.trim().toUpperCase(Locale.ROOT);
    }

    private String normalizeUpper(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return value.trim().toUpperCase(Locale.ROOT);
    }

    private String extractDateString(Map<String, Object> row) {
        Object val = getIgnoreCase(row, "callDate");
        return val != null ? val.toString() : "";
    }

    private long extractLong(Map<String, Object> row, String key) {
        Object val = getIgnoreCase(row, key);
        if (val instanceof Number) {
            return ((Number) val).longValue();
        }
        if (val != null) {
            try {
                return Long.parseLong(val.toString());
            } catch (NumberFormatException ignored) {}
        }
        return 0L;
    }

    private Object getIgnoreCase(Map<String, Object> map, String key) {
        if (map == null || key == null) return null;
        if (map.containsKey(key)) return map.get(key);
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(key)) {
                return entry.getValue();
            }
        }
        return null;
    }
}
