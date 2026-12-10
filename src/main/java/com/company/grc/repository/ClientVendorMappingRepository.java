package com.company.grc.repository;

import com.company.grc.entity.ClientVendorMappingEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface ClientVendorMappingRepository extends JpaRepository<ClientVendorMappingEntity, Long> {

    List<ClientVendorMappingEntity> findByClientId(Long clientId);

    @Query("SELECT m FROM ClientVendorMappingEntity m JOIN FETCH m.client ORDER BY m.mappedAt DESC")
    List<ClientVendorMappingEntity> findAllWithClient();

    List<ClientVendorMappingEntity> findByVendorGstin(String vendorGstin);

    List<ClientVendorMappingEntity> findAllByVendorGstin(String vendorGstin);

    Optional<ClientVendorMappingEntity> findByClientIdAndVendorGstin(Long clientId, String vendorGstin);

    boolean existsByVendorGstin(String vendorGstin);

    @Modifying
    @Query("DELETE FROM ClientVendorMappingEntity m WHERE m.vendorGstin = :vendorGstin")
    void deleteByVendorGstin(@Param("vendorGstin") String vendorGstin);

    @Modifying
    @Query("DELETE FROM ClientVendorMappingEntity m WHERE m.client.id = :clientId AND m.vendorGstin = :vendorGstin")
    void deleteByClientIdAndVendorGstin(@Param("clientId") Long clientId, @Param("vendorGstin") String vendorGstin);

    @Query("SELECT COUNT(m) > 0 FROM ClientVendorMappingEntity m WHERE m.client.id = :clientId AND m.vendorGstin = :vendorGstin")
    boolean existsByClientIdAndVendorGstin(@Param("clientId") Long clientId, @Param("vendorGstin") String vendorGstin);

    long countByClientId(Long clientId);

    @Modifying
    @Query("DELETE FROM ClientVendorMappingEntity m WHERE m.client.id = :clientId")
    void deleteByClientId(@Param("clientId") Long clientId);

    interface MappingSummaryProjection {
        Long getClientId();
        String getClientName();
        String getClientGstin();
        String getVendorGstin();
        java.time.LocalDateTime getMappedAt();
    }

    interface ClientVendorCountProjection {
        Long getClientId();
        Long getVendorCount();
    }

    @Query("SELECT c.id AS clientId, c.clientName AS clientName, c.clientGstin AS clientGstin, m.vendorGstin AS vendorGstin, m.mappedAt AS mappedAt " +
           "FROM ClientVendorMappingEntity m JOIN m.client c ORDER BY m.mappedAt DESC")
    List<MappingSummaryProjection> findAllMappingSummaries();

    @Query("SELECT c.id AS clientId, c.clientName AS clientName, c.clientGstin AS clientGstin, m.vendorGstin AS vendorGstin, m.mappedAt AS mappedAt " +
           "FROM ClientVendorMappingEntity m JOIN m.client c WHERE UPPER(TRIM(m.vendorGstin)) IN :vendorGstins ORDER BY m.mappedAt DESC")
    List<MappingSummaryProjection> findMappingSummariesByVendorGstinIn(@Param("vendorGstins") java.util.Collection<String> vendorGstins);

    @Query("SELECT m.client.id AS clientId, COUNT(m) AS vendorCount FROM ClientVendorMappingEntity m GROUP BY m.client.id")
    List<ClientVendorCountProjection> countVendorsGroupedByClient();
}
