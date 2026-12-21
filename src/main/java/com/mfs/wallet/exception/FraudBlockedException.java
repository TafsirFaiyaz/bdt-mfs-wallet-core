package com.mfs.wallet.exception;

import org.springframework.http.HttpStatus;

import java.util.List;

public class FraudBlockedException extends LedgerException {

    private final Long accountId;
    private final int totalRiskScore;
    private final List<String> triggeredRuleCodes;

    public FraudBlockedException(Long accountId, int totalRiskScore, List<String> triggeredRuleCodes) {
        super(
                "FRAUD_BLOCKED",
                HttpStatus.FORBIDDEN,
                String.format(
                        "Transfer blocked by fraud risk engine for account %d (riskScore=%d, rules=%s)",
                        accountId, totalRiskScore, triggeredRuleCodes
                )
        );
        this.accountId = accountId;
        this.totalRiskScore = totalRiskScore;
        this.triggeredRuleCodes = List.copyOf(triggeredRuleCodes);
    }

    public Long getAccountId() {
        return accountId;
    }

    public int getTotalRiskScore() {
        return totalRiskScore;
    }

    public List<String> getTriggeredRuleCodes() {
        return triggeredRuleCodes;
    }
}
