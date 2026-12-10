package com.company.grc.repository;

import com.company.grc.entity.MsmeDetailsEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface MsmeDetailsRepository extends JpaRepository<MsmeDetailsEntity, Long> {

    interface MsmeSummaryProjection {
        String getGstin();
        String getPanNumber();
        String getMsmeStatus();
        LocalDateTime getLastFetchedAt();
    }

    @Query("SELECT m.gstin AS gstin, m.panNumber AS panNumber, m.msmeStatus AS msmeStatus, m.lastFetchedAt AS lastFetchedAt FROM MsmeDetailsEntity m")
    List<MsmeSummaryProjection> findAllSummaries();

    @Query("SELECT m.gstin AS gstin, m.panNumber AS panNumber, m.msmeStatus AS msmeStatus, m.lastFetchedAt AS lastFetchedAt " +
           "FROM MsmeDetailsEntity m WHERE UPPER(TRIM(m.gstin)) IN :gstins")
    List<MsmeSummaryProjection> findSummariesByGstinIn(@Param("gstins") Collection<String> gstins);

    @Query("SELECT m.gstin AS gstin, m.panNumber AS panNumber, m.msmeStatus AS msmeStatus, m.lastFetchedAt AS lastFetchedAt " +
           "FROM MsmeDetailsEntity m WHERE UPPER(TRIM(m.gstin)) IN :gstins OR UPPER(TRIM(m.panNumber)) IN :pans")
    List<MsmeSummaryProjection> findSummariesByGstinOrPanIn(@Param("gstins") Collection<String> gstins, @Param("pans") Collection<String> pans);

    Optional<MsmeDetailsEntity> findByGstinIgnoreCase(String gstin);

    Optional<MsmeDetailsEntity> findByPanNumberIgnoreCase(String panNumber);

    Optional<MsmeDetailsEntity> findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc(String panNumber);

    boolean existsByGstinIgnoreCase(String gstin);
}
