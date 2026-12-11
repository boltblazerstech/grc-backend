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

    interface MsmeLightRow {
        String getGstin();
        String getPanNumber();
        String getMsmeStatus();
        String getUdyamNumber();
        String getEnterpriseName();
        String getEnterpriseType();
        String getOrganizationType();
        String getMajorActivity();
        String getDateOfIncorporation();
        String getDateOfCommencement();
        String getDateOfUdyamRegistration();
        String getSocialCategory();
        String getDic();
        String getMsmeDi();
        String getState();
        String getDistrict();
        String getPincode();
        String getMobile();
        String getEmail();
        LocalDateTime getLastFetchedAt();
        Boolean getIsManual();
        String getRawResponseJsonLight();
    }

    /**
     * Fetches MSME dashboard fields while stripping bulky Base64 PDF blobs directly inside PostgreSQL,
     * drastically cutting network transfer and JSON parsing overhead on Dashboard loads.
     */
    @Query(value = "SELECT m.gstin AS gstin, " +
            "m.pan_number AS panNumber, " +
            "m.msme_status AS msmeStatus, " +
            "m.udyam_number AS udyamNumber, " +
            "m.enterprise_name AS enterpriseName, " +
            "m.enterprise_type AS enterpriseType, " +
            "m.organization_type AS organizationType, " +
            "m.major_activity AS majorActivity, " +
            "m.date_of_incorporation AS dateOfIncorporation, " +
            "m.date_of_commencement AS dateOfCommencement, " +
            "m.date_of_udyam_registration AS dateOfUdyamRegistration, " +
            "m.social_category AS socialCategory, " +
            "m.dic AS dic, " +
            "m.msme_di AS msmeDi, " +
            "m.state AS state, " +
            "m.district AS district, " +
            "m.pincode AS pincode, " +
            "m.mobile AS mobile, " +
            "m.email AS email, " +
            "m.last_fetched_at AS lastFetchedAt, " +
            "m.is_manual AS isManual, " +
            "CASE WHEN m.raw_response_json IS NULL OR m.raw_response_json = '' THEN NULL " +
            "ELSE regexp_replace(m.raw_response_json, '\"pdf\"\\s*:\\s*\"[^\"]+\"', '\"pdf\":\"PDF_PRESENT\"', 'g') END AS rawResponseJsonLight " +
            "FROM msme_details m", nativeQuery = true)
    List<MsmeLightRow> findAllLightRows();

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
