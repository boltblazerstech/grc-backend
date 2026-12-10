package com.company.grc.repository;

import com.company.grc.entity.ExternalApiHitLogEntity;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@Repository
public interface ExternalApiHitLogRepository extends JpaRepository<ExternalApiHitLogEntity, Long> {

    @Query(value = "SELECT l.call_date AS callDate, " +
            "COUNT(CASE WHEN l.api_type = 'MSME_UPDATE' THEN 1 END) AS msmeHits, " +
            "COUNT(CASE WHEN l.api_type = 'GST_TO_COMPANY' THEN 1 END) AS gstToCompanyHits, " +
            "COUNT(CASE WHEN l.api_type = 'PAN_TO_GST' THEN 1 END) AS panToGstHits, " +
            "COUNT(1) AS totalHits, " +
            "COUNT(CASE WHEN l.success = TRUE THEN 1 END) AS successHits, " +
            "COUNT(CASE WHEN l.success = FALSE THEN 1 END) AS failedHits " +
            "FROM external_api_hit_logs l " +
            "WHERE l.call_date >= :fromDate AND l.call_date <= :toDate " +
            "GROUP BY l.call_date " +
            "ORDER BY l.call_date DESC", nativeQuery = true)
    List<Map<String, Object>> getDailyHitSummary(@Param("fromDate") LocalDate fromDate,
                                                 @Param("toDate") LocalDate toDate);

    List<ExternalApiHitLogEntity> findByCallDateBetweenOrderByCalledAtDescIdDesc(
            LocalDate fromDate, LocalDate toDate, Pageable pageable);

    List<ExternalApiHitLogEntity> findByCallDateBetweenAndApiTypeOrderByCalledAtDescIdDesc(
            LocalDate fromDate, LocalDate toDate, String apiType, Pageable pageable);

    List<ExternalApiHitLogEntity> findByOrderByCalledAtDescIdDesc(Pageable pageable);

    List<ExternalApiHitLogEntity> findByApiTypeOrderByCalledAtDescIdDesc(String apiType, Pageable pageable);
}
