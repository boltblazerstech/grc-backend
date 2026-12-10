package com.company.grc.controller;

import com.company.grc.dto.MsmeDto;
import com.company.grc.service.MsmeService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.Optional;

@RestController
@RequestMapping("/api/v1/msme")
@CrossOrigin(origins = "*")
@RequiredArgsConstructor
public class MsmeController {

    private final MsmeService msmeService;

    /**
     * Database-First MSME lookup by 10-character PAN.
     * Checks local database first (0 cost). If missing, runs RPACPC PAN-to-MSME (bv008) subject to 50 hits/day cap
     * unless manual=true.
     */
    @GetMapping("/pan/{pan}")
    public ResponseEntity<MsmeDto.MsmeDetailsResponse> getMsmeDetailsByPan(
            @PathVariable String pan,
            @RequestParam(defaultValue = "false") boolean forceRefresh,
            @RequestParam(defaultValue = "false") boolean manual) {

        MsmeDto.MsmeDetailsResponse response = msmeService.getMsmeDetailsByPan(pan, manual, forceRefresh);
        return toHttpResponse(response);
    }

    /**
     * Database-First MSME lookup via JSON body: {"pan_number": "ABCDE1234F"}.
     */
    @PostMapping("/pan")
    public ResponseEntity<MsmeDto.MsmeDetailsResponse> lookupMsmeByPanBody(
            @RequestBody(required = false) MsmeDto.PanLookupRequest request,
            @RequestParam(defaultValue = "false") boolean forceRefresh,
            @RequestParam(defaultValue = "false") boolean manual) {

        String pan = request != null ? request.getPanNumber() : null;
        MsmeDto.MsmeDetailsResponse response = msmeService.getMsmeDetailsByPan(pan, manual, forceRefresh);
        return toHttpResponse(response);
    }

    /**
     * Manual "Refresh MSME" trigger for a PAN.
     * Bypasses the 50 hits/day automated limit and uses DB-first when forceRefresh=false.
     */
    @PostMapping("/refresh/pan/{pan}")
    public ResponseEntity<MsmeDto.MsmeDetailsResponse> manualRefreshMsmeByPan(
            @PathVariable String pan,
            @RequestParam(defaultValue = "true") boolean forceRefresh) {

        MsmeDto.MsmeDetailsResponse response = msmeService.getMsmeDetailsByPan(pan, true, forceRefresh);
        return toHttpResponse(response);
    }

    /**
     * Returns daily API usage statistics and the 60-day audit log summary.
     */
    @GetMapping("/usage-stats")
    public ResponseEntity<MsmeDto.DailyUsageStatsResponse> getDailyUsageStats() {
        MsmeDto.DailyUsageStatsResponse stats = msmeService.getDailyUsageStats();
        return ResponseEntity.ok(stats);
    }

    /**
     * Resets today's automated MSME quota count back to the daily limit while preserving audit history.
     */
    @PostMapping("/quota/reset")
    public ResponseEntity<MsmeDto.DailyUsageStatsResponse> resetTodayAutoQuota() {
        MsmeDto.DailyUsageStatsResponse stats = msmeService.resetTodayAutoQuota();
        return ResponseEntity.ok(stats);
    }

    /**
     * Database-First MSME lookup for a vendor GSTIN.
     * Checks local database first (0 cost). If missing, runs automated fetch subject to 50 hits/day cap
     * unless manual=true.
     */
    @GetMapping("/{gstin}")
    public ResponseEntity<MsmeDto.MsmeDetailsResponse> getMsmeDetails(
            @PathVariable String gstin,
            @RequestParam(defaultValue = "false") boolean forceRefresh,
            @RequestParam(defaultValue = "false") boolean manual) {

        MsmeDto.MsmeDetailsResponse response = msmeService.getMsmeDetails(gstin, manual, forceRefresh);
        return toHttpResponse(response);
    }

    /**
     * Streams the stored MSME / Udyam Certificate PDF directly from the database (zero external API calls).
     */
    @GetMapping("/{gstin}/certificate-pdf")
    public ResponseEntity<?> getCertificatePdf(@PathVariable String gstin) {
        Optional<byte[]> pdfOpt = msmeService.getCertificatePdfBytes(gstin);
        if (pdfOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                    "error", "Not Found",
                    "message", "MSME Udyam PDF is not available in stored records."
            ));
        }
        String cleanGstin = gstin.trim().toUpperCase();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_PDF);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename("MSME-Certificate-" + cleanGstin + ".pdf")
                .build());
        return ResponseEntity.ok().headers(headers).body(pdfOpt.get());
    }

    /**
     * Manual "Refresh MSME" trigger for a vendor GSTIN.
     * Bypasses the 50 hits/day automated limit and uses DB-first when forceRefresh=false.
     */
    @PostMapping("/refresh/{gstin}")
    public ResponseEntity<MsmeDto.MsmeDetailsResponse> manualRefreshMsme(
            @PathVariable String gstin,
            @RequestParam(defaultValue = "true") boolean forceRefresh) {

        MsmeDto.MsmeDetailsResponse response = msmeService.getMsmeDetails(gstin, true, forceRefresh);
        return toHttpResponse(response);
    }

    /**
     * Seeds or updates a local test MSME record directly in the database.
     * Useful for testing the Database-First architecture and UI without calling external APIs.
     */
    @PostMapping("/test-seed")
    public ResponseEntity<MsmeDto.MsmeDetailsResponse> seedTestMsmeRecord(
            @RequestBody MsmeDto.SeedMsmeRequest request) {

        MsmeDto.MsmeDetailsResponse response = msmeService.seedTestMsmeRecord(request);
        return ResponseEntity.ok(response);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> handleIllegalArgument(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(Map.of(
                "error", "Bad Request",
                "message", ex.getMessage() != null ? ex.getMessage() : "Invalid MSME lookup request."
        ));
    }

    private ResponseEntity<MsmeDto.MsmeDetailsResponse> toHttpResponse(MsmeDto.MsmeDetailsResponse response) {
        if (response != null && "BLOCKED_LIMIT".equals(response.getSource())) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(response);
        }
        if (response != null && "API_ERROR".equals(response.getSource())) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(response);
        }
        return ResponseEntity.ok(response);
    }
}
