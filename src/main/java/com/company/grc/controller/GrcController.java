package com.company.grc.controller;

import com.company.grc.dto.ApiDto;
import com.company.grc.entity.GrcRuleConfigEntity;
import com.company.grc.service.GrcCalculationService;
import com.company.grc.service.GrcRuleConfigService;
import com.company.grc.service.DirectApiUpdateService;
import com.company.grc.service.GstFetchService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import jakarta.persistence.EntityManager;
import org.springframework.jdbc.core.JdbcTemplate;

@RestController
@RequestMapping("/api/grc")
@CrossOrigin(origins = "*")
public class GrcController {

    private final GrcCalculationService grcCalculationService;
    private final GrcRuleConfigService ruleConfigService;
    private final GstFetchService gstFetchService;
    private final DirectApiUpdateService directApiUpdateService;
    private final EntityManager entityManager;
    private final JdbcTemplate jdbcTemplate;

    @Autowired
    public GrcController(GrcCalculationService grcCalculationService,
            GrcRuleConfigService ruleConfigService,
            GstFetchService gstFetchService,
            DirectApiUpdateService directApiUpdateService,
            EntityManager entityManager,
            JdbcTemplate jdbcTemplate) {
        this.grcCalculationService = grcCalculationService;
        this.ruleConfigService = ruleConfigService;
        this.gstFetchService = gstFetchService;
        this.directApiUpdateService = directApiUpdateService;
        this.entityManager = entityManager;
        this.jdbcTemplate = jdbcTemplate;
    }

    @GetMapping("/debug-search")
    public ResponseEntity<?> debugSearch(@RequestParam String term) {
        List<?> results = entityManager.createNativeQuery("SELECT gstin FROM gst_details WHERE gstin LIKE :term")
            .setParameter("term", "%" + term + "%")
            .getResultList();
        return ResponseEntity.ok(results);
    }

    @GetMapping("/debug-db")
    public ResponseEntity<?> debugDb() {
        String dbUrl = (String) entityManager.createNativeQuery("SELECT current_database() || ' @ ' || inet_server_addr()").getSingleResult();
        return ResponseEntity.ok(dbUrl);
    }

    @PostMapping("/calculate")
    public ResponseEntity<ApiDto.GrcResponse> calculateScore(@RequestBody ApiDto.GrcRequest request) {
        // Validation moved to service, but we trim here for consistency
        String gstin = request.getGstin() != null ? request.getGstin().trim() : null;
        gstFetchService.validateGstin(gstin);
        ApiDto.GrcResponse response = grcCalculationService.calculateScore(gstin);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/recalculate/{gstin}")
    public ResponseEntity<ApiDto.GrcResponse> recalculateScore(@PathVariable String gstin) {
        ApiDto.GrcResponse response = grcCalculationService.forceCalculateScore(gstin);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/recalculate-all")
    public ResponseEntity<String> recalculateAll() {
        grcCalculationService.recalculateAll();
        return ResponseEntity.ok("Recalculation triggered for all GST records.");
    }

    @GetMapping("/details/{gstin}")
    public ResponseEntity<ApiDto.GstAppDetailsResponse> getGstDetailsWithScore(@PathVariable String gstin) {
        // Mobile and email are stripped — use /admin endpoint for those
        return ResponseEntity.ok(grcCalculationService.getDetailsWithScore(gstin));
    }

    @GetMapping("/details/{gstin}/admin")
    public ResponseEntity<?> getGstDetailsWithScoreAdmin(
            @PathVariable String gstin,
            @RequestHeader(value = "Role", required = false) String role) {
        if (!"super_admin".equals(role)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Access denied. super_admin role required.");
        }
        return ResponseEntity.ok(grcCalculationService.getDetailsWithScoreAdmin(gstin));
    }

    @GetMapping("/details")
    public ResponseEntity<List<ApiDto.GstAppDetailsResponse>> getAllGstDetailsWithScores() {
        return ResponseEntity.ok(grcCalculationService.getAllDetailsWithScores());
    }

    @PutMapping("/details/{gstin}")
    public ResponseEntity<ApiDto.GstAppDetailsResponse> updateGstDetails(@PathVariable String gstin,
            @RequestBody ApiDto.GstDetailsUpdateRequest request) {
        return ResponseEntity.ok(grcCalculationService.updateGstDetails(gstin, request));
    }

    @PutMapping("/score/{gstin}")
    public ResponseEntity<ApiDto.GstAppDetailsResponse> overrideGrcScore(@PathVariable String gstin,
            @RequestBody ApiDto.GrcScoreOverrideRequest request) {
        return ResponseEntity.ok(grcCalculationService.overrideGrcScore(gstin, request.getNewScore()));
    }

    @PostMapping("/fetch")
    public ResponseEntity<String> fetchGstDetails(@RequestBody ApiDto.GstFetchRequest request) {
        if (request.getGstins() == null || request.getGstins().isEmpty()) {
            return ResponseEntity.badRequest().body("Must provide at least one GSTIN in the 'gstins' array.");
        }

        for (String gstin : request.getGstins()) {
            if (gstin != null)
                gstin = gstin.trim();
            // Validate GSTIN using central service logic
            try {
                gstFetchService.validateGstin(gstin);
            } catch (IllegalArgumentException e) {
                return ResponseEntity.badRequest().body(e.getMessage());
            }

            // Creates a stub entry with default score if GSTIN is new,
            // or recalculates score from existing DB values if GSTIN already exists.
            grcCalculationService.calculateScore(gstin);
        }

        return ResponseEntity.ok("Processed " + request.getGstins().size()
                + " GSTIN(s): returned stored database records where available, and fetched/stored GST, GSTR-1, GSTR-3B, GSTR-7 & MSME details for new GSTINs.");
    }

    @DeleteMapping("/details/{gstin}")
    public ResponseEntity<String> deleteGstDetails(@PathVariable String gstin) {
        grcCalculationService.deleteGstDetails(gstin);
        return ResponseEntity.ok("Successfully deleted details for GSTIN: " + gstin);
    }

    @GetMapping("/admin/new-vendors")
    public ResponseEntity<?> getNewVendors(
            @RequestHeader(value = "Role", required = false) String role,
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "50") int limit) {
        if (!"super_admin".equals(role)) return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Access denied.");
        var pageable = org.springframework.data.domain.PageRequest.of(0, Math.min(limit, 200));
        var vendors = grcCalculationService.getNewVendors(pageable);
        return ResponseEntity.ok(vendors);
    }

    @PostMapping("/admin/trash/{gstin}")
    public ResponseEntity<?> trashGstin(
            @PathVariable String gstin,
            @RequestHeader(value = "Role", required = false) String role) {
        if (!"super_admin".equals(role)) return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Access denied.");
        grcCalculationService.trashGstin(gstin);
        return ResponseEntity.ok("Successfully moved GSTIN to trash.");
    }

    @PostMapping("/admin/trash/{gstin}/restore")
    public ResponseEntity<?> restoreGstin(
            @PathVariable String gstin,
            @RequestHeader(value = "Role", required = false) String role) {
        if (!"super_admin".equals(role)) return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Access denied.");
        grcCalculationService.restoreGstin(gstin);
        return ResponseEntity.ok("Successfully restored GSTIN from trash.");
    }

    @GetMapping("/admin/trash")
    public ResponseEntity<?> getTrashedGstins(
            @RequestHeader(value = "Role", required = false) String role) {
        if (!"super_admin".equals(role)) return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Access denied.");
        return ResponseEntity.ok(grcCalculationService.getAllTrashed());
    }

    /**
     * Permanent cleanup of "garbage" records.
     * Deletes records where GSTIN is clearly invalid.
     */
    @DeleteMapping("/cleanup-garbage")
    public ResponseEntity<String> cleanupGarbageRecords() {
        int count = grcCalculationService.cleanupInvalidRecords();
        return ResponseEntity.ok("Successfully removed " + count + " invalid/garbage records.");
    }

    @GetMapping("/admin/diag/gstr7/{gstin}")
    public ResponseEntity<?> diagnosticGstr7(@PathVariable String gstin) {
        try {
            Map<String, Object> diag = new java.util.HashMap<>();
            
            // 1. Constraints
            List<Map<String, Object>> constraints = jdbcTemplate.queryForList(
                "SELECT tc.constraint_name, tc.constraint_type, kcu.column_name " +
                "FROM information_schema.table_constraints tc " +
                "JOIN information_schema.key_column_usage kcu " +
                "ON tc.constraint_name = kcu.constraint_name " +
                "WHERE tc.table_name = 'gstr7_filing_details'"
            );
            diag.put("constraints", constraints);

            // 2. Sequence info
            String seqName = jdbcTemplate.queryForObject(
                "SELECT pg_get_serial_sequence('gstr7_filing_details', 'id')", String.class);
            diag.put("sequenceName", seqName);

            if (seqName != null) {
                Long seqVal = jdbcTemplate.queryForObject("SELECT last_value FROM " + seqName, Long.class);
                diag.put("sequenceValue", seqVal);
            } else {
                // Try guessing the default name
                try {
                    Long seqVal = jdbcTemplate.queryForObject("SELECT last_value FROM gstr7_filing_details_id_seq", Long.class);
                    diag.put("sequenceValueGuess", seqVal);
                } catch (Exception e) {
                    diag.put("sequenceValueGuess", "Error: " + e.getMessage());
                }
            }

            // 3. Max ID
            Long maxId = jdbcTemplate.queryForObject("SELECT MAX(id) FROM gstr7_filing_details", Long.class);
            diag.put("maxId", maxId);

            // 4. Rows for GSTIN
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, return_period FROM gstr7_filing_details WHERE gstin = ? ORDER BY return_period DESC", gstin);
            diag.put("rows", rows);

            return ResponseEntity.ok(diag);
        } catch (Exception e) {
            return ResponseEntity.status(500).body(java.util.Map.of("error", e.getMessage()));
        }
    }

    /**
     * Refreshes a single GSTIN from the Deepvue API and recalculates its score.
     * Reuses GstFetchService.refreshFromApi via GrcCalculationService.refreshFromApi.
     * Returns the updated record on success; failures propagate to
     * GlobalExceptionHandler, which reports them as a structured error response.
     */
    @PostMapping("/gstin/{gstin}/refresh")
    public ResponseEntity<ApiDto.GstAppDetailsResponse> refreshSingleGstin(
            @PathVariable String gstin,
            @RequestParam(required = false) String updatedBy) {
        String trimmed = gstin != null ? gstin.trim().toUpperCase(java.util.Locale.ENGLISH) : null;
        gstFetchService.validateGstin(trimmed);

        Map<String, String> result = grcCalculationService.refreshFromApi(List.of(trimmed), updatedBy);
        String status = result.get(trimmed);
        if (!"refreshed".equals(status)) {
            throw new RuntimeException(status != null ? status : "Refresh failed for GSTIN " + trimmed);
        }
        return ResponseEntity.ok(grcCalculationService.getDetailsWithScore(trimmed));
    }

    // ── Admin API Refresh Endpoints ───────────────────────────────────────────

    @PostMapping("/admin/refresh")
    public ResponseEntity<?> adminRefreshFromApi(
            @RequestBody(required = false) ApiDto.AdminRefreshRequest request,
            @RequestHeader(value = "Role", required = false) String role) {
        if (!"super_admin".equals(role)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Access denied. super_admin role required.");
        }
        Map<String, String> results = grcCalculationService.refreshFromApi(
                request != null ? request.getGstins() : null,
                request != null ? request.getUpdatedBy() : null);
        return ResponseEntity.ok(results);
    }

    /**
     * Selective Direct API Update for a vendor across GSTN/GSTR-1/GSTR-3B (> 1 month),
     * GSTR-7 (> 1 month), and MSME status (> 12 months).
     */
    @PostMapping("/admin/direct-update/{gstin}")
    public ResponseEntity<?> directApiUpdateVendor(
            @PathVariable String gstin,
            @RequestParam(required = false) String updatedBy,
            @RequestHeader(value = "Role", required = false) String role) {
        if (!"super_admin".equals(role)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Access denied. super_admin role required.");
        }
        return ResponseEntity.ok(directApiUpdateService.directUpdateVendor(gstin, updatedBy));
    }

    // ── Rule Config Endpoints ─────────────────────────────────────────────

    /** Returns all configurable rule parameters with their current values. */
    @GetMapping("/rule-config")
    public ResponseEntity<List<GrcRuleConfigEntity>> getRuleConfig() {
        return ResponseEntity.ok(ruleConfigService.getAllConfig());
    }

    /**
     * Updates rule config values. Body: { "TYPE_MAX": 10.0, "TYPE_PROPR_MULT": 1.0,
     * ... }
     */
    @PutMapping("/rule-config")
    public ResponseEntity<List<GrcRuleConfigEntity>> updateRuleConfig(@RequestBody Map<String, Double> updates) {
        return ResponseEntity.ok(ruleConfigService.saveConfig(updates));
    }
}
