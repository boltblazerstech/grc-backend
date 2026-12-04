package com.company.grc.controller;

import com.company.grc.dto.PanGstr7DataResponse;
import com.company.grc.entity.PanHsnConfigEntity;
import com.company.grc.entity.GstDetailsEntity;
import com.company.grc.service.Gstr7Service;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/grc/admin/gstr7")
@CrossOrigin(origins = "*")
@RequiredArgsConstructor
public class Gstr7AdminController {

    private final Gstr7Service gstr7Service;

    private boolean isNotAdmin(String role) {
        return !"super_admin".equals(role);
    }

    @GetMapping("/pans")
    public ResponseEntity<?> getAllPanGstr7Data(
            @RequestHeader(value = "Role", required = false) String role) {
        if (isNotAdmin(role)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Access denied. super_admin role required.");
        }
        List<PanGstr7DataResponse> data = gstr7Service.fetchAllPanGstr7Data();
        return ResponseEntity.ok(data);
    }

    @PostMapping("/hsn")
    public ResponseEntity<?> saveOrUpdateHsn(
            @RequestHeader(value = "Role", required = false) String role,
            @RequestBody HsnRequest request) {
        if (isNotAdmin(role)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Access denied. super_admin role required.");
        }
        PanHsnConfigEntity config = gstr7Service.saveOrUpdateHsn(
                request.getPan(), request.getCategoryId(), request.getUpdatedBy());
        return ResponseEntity.ok(config);
    }

    @PutMapping("/tds-applicable/{pan}")
    public ResponseEntity<?> setTdsApplicable(
            @PathVariable String pan,
            @RequestBody TdsApplicableRequest request,
            @RequestHeader(value = "Role", required = false) String role) {
        if (isNotAdmin(role)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Access denied. super_admin role required.");
        }
        PanHsnConfigEntity config = gstr7Service.setTdsApplicability(pan, request.getIsApplicable(), request.getUpdatedBy());
        return ResponseEntity.ok(config);
    }

    @PostMapping("/tds/{pan}")
    public ResponseEntity<?> setTdsApplicablePost(
            @PathVariable String pan,
            @RequestBody TdsApplicableRequest request,
            @RequestHeader(value = "Role", required = false) String role) {
        if (isNotAdmin(role)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Access denied. super_admin role required.");
        }
        PanHsnConfigEntity config = gstr7Service.setTdsApplicability(pan, request.getIsApplicable(), request.getUpdatedBy());
        return ResponseEntity.ok(config);
    }

    @PutMapping("/gstd/{gstin}")
    public ResponseEntity<?> markUnmarkGstd(
            @PathVariable String gstin,
            @RequestParam(required = false) String gstdNo,
            @RequestHeader(value = "Role", required = false) String role) {
        if (isNotAdmin(role)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Access denied. super_admin role required.");
        }
        GstDetailsEntity updated = gstr7Service.markGstinAsGstd(gstin, gstdNo);
        return ResponseEntity.ok(updated);
    }

    @PutMapping("/status/{gstin}")
    public ResponseEntity<?> updateGstr7Status(
            @PathVariable String gstin,
            @RequestBody Gstr7StatusRequest request,
            @RequestHeader(value = "Role", required = false) String role) {
        if (isNotAdmin(role)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Access denied. super_admin role required.");
        }
        GstDetailsEntity updated = gstr7Service.updateGstr7Data(
                gstin, request.getStatus(), request.getDelayCount(), request.getMissedCount());
        return ResponseEntity.ok(updated);
    }

    @PostMapping("/sync/{gstin}")
    public ResponseEntity<?> syncGstr7Filing(
            @PathVariable String gstin,
            @RequestHeader(value = "Role", required = false) String role) {
        if (isNotAdmin(role)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Access denied. super_admin role required.");
        }
        try {
            GstDetailsEntity updated = gstr7Service.syncGstr7Filing(gstin);
            return ResponseEntity.ok(updated);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(e.getMessage());
        }
    }

    /**
     * Manual trigger for GSTR-7 compliance refresh via RPACPC bv012 (PAN -> GSTs) + bv010 (GSTR-7 filings).
     */
    @PostMapping("/refresh/{gstin}")
    public ResponseEntity<?> refreshGstr7FromApi(
            @PathVariable String gstin,
            @RequestParam(required = false) String updatedBy,
            @RequestHeader(value = "Role", required = false) String role) {
        if (isNotAdmin(role)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(java.util.Map.of("message", "Access denied. super_admin role required."));
        }
        try {
            return ResponseEntity.ok(gstr7Service.refreshGstr7FromApi(gstin, updatedBy));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(java.util.Map.of("message", e.getMessage()));
        } catch (IllegalStateException e) {
            String msg = e.getMessage() != null ? e.getMessage() : "RPACPC service unavailable";
            HttpStatus status = msg.toLowerCase().contains("cap reached")
                    ? HttpStatus.TOO_MANY_REQUESTS
                    : HttpStatus.BAD_GATEWAY;
            return ResponseEntity.status(status).body(java.util.Map.of("message", msg));
        } catch (RuntimeException e) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(java.util.Map.of("message", e.getMessage() != null ? e.getMessage() : "RPACPC GSTR-7 lookup failed"));
        }
    }

    @Data
    public static class HsnRequest {
        private String pan;
        private Long categoryId;
        private String updatedBy;
    }

    @Data
    public static class Gstr7StatusRequest {
        private String status;
        private Integer delayCount;
        private Integer missedCount;
    }

    @Data
    public static class TdsApplicableRequest {
        @com.fasterxml.jackson.annotation.JsonProperty("isApplicable")
        private Boolean isApplicable;
        private String updatedBy;
    }
}
