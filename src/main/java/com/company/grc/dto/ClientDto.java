package com.company.grc.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

public class ClientDto {

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class ClientRequestDto {
        private String clientGstin;
        private String clientName;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class ClientResponseDto {
        private Long id;
        private String clientGstin;
        private String clientName;
        private String logoUrl;
        private Boolean hasLogo;
        private Long vendorCount;
        private LocalDateTime createdAt;
        private LocalDateTime updatedAt;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class VendorMappingRequestDto {
        private List<String> vendorGstins;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class MappedVendorDto {
        private String vendorGstin;
        private String tradeName;
        private String legalName;
        private String gstType;
        private LocalDate registrationDate;
        private Double ageYears;
        private String gstStatus;
        private Integer delayCountGstr1;
        private Integer delayCountGstr3b;
        private String delayedMonthsGstr1;
        private String delayedMonthsGstr3b;
        private Integer grcScore;
        private LocalDateTime mappedAt;
        private String reportUrl;

        // Compliance details matching standard template
        private String gstdNo;
        private String gstr7Status;
        private Integer gstr7DelayCount;
        private Integer gstr7MissedCount;
        private Boolean tdsApplicable;
        private String aadhaarValidation;
        private String coreActivity;
        private String aggregateTurnover;
        private String panNumber;

        // MSME registration (database-cached)
        private String msmeStatus;
        private Boolean msmeRegistered;

        // Last successful update timestamps & API health flags for staleness checks
        private LocalDateTime lastApiSync;
        private LocalDateTime gstr7LastUpdated;
        private LocalDateTime msmeLastFetchedAt;
        private Boolean apiError;
        private String dataSource;

        // Associated client information
        private Long clientId;
        private String clientName;
        private String clientGstin;

        // Multi-client support for common suppliers linked to multiple clients
        private List<ClientInfoDto> linkedClients;
        private Integer linkedClientCount;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class ClientInfoDto {
        private Long clientId;
        private String clientName;
        private String clientGstin;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class BulkImportClientItem {
        private String clientName;
        private String clientGstin;
        private List<String> vendorGstins;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class BulkImportRequestDto {
        private List<BulkImportClientItem> clients;
        @Builder.Default
        private Boolean replaceExisting = false;
        @Builder.Default
        private Boolean replaceAll = false;
        @Builder.Default
        private Boolean replaceClientVendors = true;
        private String importMode; // "CLIENT_REPLACE", "CLIENT_APPEND", "GLOBAL_REPLACE"
        private Long targetClientId;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class BulkImportResultDto {
        private int clientsCreated;
        private int clientsUpdated;
        private int vendorsMapped;
        private List<Map<String, Object>> details;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class CompanySearchResultDto {
        private String gstin;
        private String name;
        private String tradeName;
        private String legalName;
        private String address;
        private String gstType;
        private String source; // "client" or "vendor" or "gst_details"
        private Boolean hasLogo;
        private String logoUrl;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class ClientLogoInfoDto {
        private String gstin;
        private String clientName;
        private Boolean hasLogo;
        private String logoUrl;
    }
}
