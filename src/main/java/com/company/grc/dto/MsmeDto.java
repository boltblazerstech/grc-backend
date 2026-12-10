package com.company.grc.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

public class MsmeDto {

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class PanLookupRequest {
        @JsonProperty("pan_number")
        @JsonAlias({"panNumber", "pan", "panNo"})
        private String panNumber;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class MsmeDetailsResponse {
        private String gstin;
        private String panNumber;
        private String msmeStatus; // 'YES', 'NO', 'DATA_UNAVAILABLE', 'VERIFIED'
        private String udyamNumber;
        private String enterpriseName;
        private String enterpriseType; // Micro, Small, Medium
        private String classificationYear;
        private String lastYearEnterpriseType;
        private String lastYearClassificationYear;
        private String lastYearDataYear;
        private List<String> enterpriseClassificationHistory;
        private List<String> nicBusinessActivityCodes;
        private String organizationType;
        private String majorActivity; // Services, Manufacturing
        private String dateOfIncorporation;
        private String dateOfCommencement;
        private String dateOfUdyamRegistration;
        private String socialCategory;
        private String dic;
        private String msmeDi;
        private String state;
        private String district;
        private String pincode;
        private String mobile;
        private String email;
        private LocalDateTime lastFetchedAt;
        private String source; // 'DATABASE', 'RPACPC_BV008', 'BLOCKED_LIMIT', 'API_ERROR'
        private boolean fromDatabase;
        private boolean hasCertificatePdf;
        private long dailyAutoQuotaRemaining;
        private String message;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class DailyUsageStatsResponse {
        private LocalDate todayDate;
        private long dailyAutoLimit; // 50
        private long todayAutoCalls;
        private long todayRemainingAutoQuota;
        private long todayManualCalls;
        private long todayTotalCalls;
        private List<String> todayRecentFailures;
        private List<Map<String, Object>> last60DaysUsage;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class SeedMsmeRequest {
        private String gstin;
        private String udyamNumber;
        private String enterpriseName;
        private String enterpriseType; // Micro, Small, Medium
        private String majorActivity;  // Services, Manufacturing
        private String msmeStatus;     // YES, NO, VERIFIED
        private String state;
        private String pincode;
    }
}
