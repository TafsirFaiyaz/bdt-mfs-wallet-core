package com.mfs.wallet.repository;

import com.mfs.wallet.domain.entity.AccountRiskProfile;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface AccountRiskProfileRepository extends JpaRepository<AccountRiskProfile, Long> {

    /**
     * Idempotently seeds the initial Subjective Logic profile (b=0.1000, d=0.0000, u=0.9000)
     * BEFORE the outer ledger transaction acquires FOR UPDATE locks on {@code accounts},
     * avoiding MySQL InnoDB FK parent shared-lock deadlocks inside REQUIRES_NEW.
     */
    @Modifying
    @Query(
            value = """
                    INSERT IGNORE INTO account_risk_profiles
                        (account_id, belief, disbelief, uncertainty, sanction_tier, sanction_until, updated_at)
                    VALUES
                        (:accountId, 0.1000, 0.0000, 0.9000, 'NONE', NULL, UTC_TIMESTAMP(6))
                    """,
            nativeQuery = true
    )
    int insertDefaultProfileIfAbsent(@Param("accountId") Long accountId);

    @Query(
            value = """
                    SELECT p.*
                    FROM account_risk_profiles p
                    WHERE p.account_id = :accountId
                    FOR UPDATE
                    """,
            nativeQuery = true
    )
    Optional<AccountRiskProfile> findByAccountIdForUpdate(@Param("accountId") Long accountId);
}
