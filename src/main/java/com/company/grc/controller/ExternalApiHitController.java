package com.company.grc.controller;

import com.company.grc.dto.ExternalApiHitDto;
import com.company.grc.service.ExternalApiHitLogService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/admin/api-hits")
@CrossOrigin(origins = "*")
@RequiredArgsConstructor
public class ExternalApiHitController {

    private final ExternalApiHitLogService externalApiHitLogService;

    @GetMapping("/daily")
    public ResponseEntity<ExternalApiHitDto.DailyHitsDashboardResponse> getDailyApiHits(
            @RequestParam(required = false) Integer days,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
            @RequestParam(required = false) String apiType,
            @RequestParam(defaultValue = "50") int recentLimit) {
        return ResponseEntity.ok(
                externalApiHitLogService.getDailyStats(fromDate, toDate, days, apiType, recentLimit));
    }

    @GetMapping("/recent")
    public ResponseEntity<List<ExternalApiHitDto.RecentHitRow>> getRecentApiHits(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) String apiType,
            @RequestParam(defaultValue = "100") int limit) {
        return ResponseEntity.ok(externalApiHitLogService.getRecentLogs(date, apiType, limit));
    }
}
