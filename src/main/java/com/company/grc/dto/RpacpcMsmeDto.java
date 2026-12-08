package com.company.grc.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@JsonIgnoreProperties(ignoreUnknown = true)
public class RpacpcMsmeDto {

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class RequestPayload {
        private String request_id;
        @Builder.Default
        private String consent = "Y";
        @Builder.Default
        private String consent_text = "I hear by declare my consent agreement for fetching my information via RPACPC API";
        private String pan_number;
        @Builder.Default
        private Boolean get_all = true;
        @Builder.Default
        private Boolean is_printable = true;
    }
}
