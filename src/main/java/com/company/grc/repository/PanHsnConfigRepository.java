package com.company.grc.repository;

import com.company.grc.entity.PanHsnConfigEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

@Repository
public interface PanHsnConfigRepository extends JpaRepository<PanHsnConfigEntity, String> {

    @Query("SELECT p FROM PanHsnConfigEntity p WHERE UPPER(TRIM(p.pan)) IN :pans")
    List<PanHsnConfigEntity> findByPanUpperIn(@Param("pans") Collection<String> pans);
}
