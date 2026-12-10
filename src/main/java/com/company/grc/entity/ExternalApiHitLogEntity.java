package com.company.grc.entity;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

@Entity
@Table(name = "external_api_hit_logs")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ExternalApiHitLogEntity {

    public static final ZoneId IST_ZONE = ZoneId.of("Asia/Kolkata");
    public static final String TYPE_MSME_UPDATE = "MSME_UPDATE";
    public static final String TYPE_GST_TO_COMPANY = "GST_TO_COMPANY";
    public static final String TYPE_PAN_TO_GST = "PAN_TO_GST";

    public static final String PROVIDER_RPACPC = "RPACPC";
    public static final String PROVIDER_DEEPVUE = "DEEPVUE";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "api_type", nullable = false, length = 40)
    private String apiType;

    @Column(name = "provider", nullable = false, length = 30)
    private String provider;

    @Column(name = "endpoint", length = 150)
    private String endpoint;

    @Column(name = "identifier", length = 30)
    private String identifier;

    @Column(name = "call_date", nullable = false)
    private LocalDate callDate;

    @Column(name = "called_at", nullable = false)
    private LocalDateTime calledAt;

    @Column(name = "http_status")
    private Integer httpStatus;

    @Column(name = "success", nullable = false)
    private boolean success;

    @Column(name = "latency_ms")
    private Long latencyMs;

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    @PrePersist
    protected void onCreate() {
        if (calledAt == null) {
            calledAt = LocalDateTime.now(IST_ZONE);
        }
        if (callDate == null) {
            callDate = calledAt.toLocalDate();
        }
        if (identifier != null) {
            identifier = identifier.trim().toUpperCase();
        }
    }
}
