package com.mfs.wallet.repository;

import com.mfs.wallet.domain.entity.ReconciliationRun;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ReconciliationRunRepository extends JpaRepository<ReconciliationRun, Long> {

    Page<ReconciliationRun> findAllByOrderByIdDesc(Pageable pageable);
}
