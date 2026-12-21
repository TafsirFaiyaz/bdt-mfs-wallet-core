package com.mfs.wallet.repository;

import com.mfs.wallet.domain.entity.FraudRuleConfig;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface FraudRuleConfigRepository extends JpaRepository<FraudRuleConfig, String> {

    List<FraudRuleConfig> findAllByEnabledTrue();
}
