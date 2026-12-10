package com.company.grc.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

public class ExternalApiHitDto {

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DailySummaryRow {
        private String date;
        private long msmeHits;
        private long gstToCompanyHits;
        private long panToGstHits;
        private long totalHits;
        private long successHits;
        private long failedHits;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RecentHitRow {
        private Long id;
        private String apiType;
        private String provider;
        private String endpoint;
        private String identifier;
        private String callDate;
        private String calledAt;
        private Integer httpStatus;
        private boolean success;
        private Long latencyMs;
        private String errorMessage;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DailyHitsDashboardResponse {
        private String fromDate;
        private String toDate;
        private DailySummaryRow today;
        private DailySummaryRow periodTotals;
        private List<DailySummaryRow> dailyRows;
        private List<RecentHitRow> recentLogs;
    }
}
