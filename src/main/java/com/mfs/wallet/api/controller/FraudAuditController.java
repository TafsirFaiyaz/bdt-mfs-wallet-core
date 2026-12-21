package com.mfs.wallet.api.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mfs.wallet.api.dto.AccountRiskProfileResponse;
import com.mfs.wallet.api.dto.FraudAuditEventResponse;
import com.mfs.wallet.api.dto.PagedResponse;
import com.mfs.wallet.domain.entity.AccountRiskProfile;
import com.mfs.wallet.domain.entity.FraudAuditEvent;
import com.mfs.wallet.domain.enums.FraudDecision;
import com.mfs.wallet.exception.AccountNotFoundException;
import com.mfs.wallet.repository.AccountRiskProfileRepository;
import com.mfs.wallet.repository.FraudAuditEventRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

@RestController
@RequestMapping("/api/v1/audit")
public class FraudAuditController {

    private static final int MAX_PAGE_SIZE = 200;

    private final FraudAuditEventRepository auditEventRepository;
    private final AccountRiskProfileRepository riskProfileRepository;
    private final ObjectMapper objectMapper;

    public FraudAuditController(
            FraudAuditEventRepository auditEventRepository,
            AccountRiskProfileRepository riskProfileRepository,
            ObjectMapper objectMapper
    ) {
        this.auditEventRepository = auditEventRepository;
        this.riskProfileRepository = riskProfileRepository;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/fraud-events")
    public ResponseEntity<PagedResponse<FraudAuditEventResponse>> queryFraudEvents(
            @RequestParam(name = "accountId", required = false) Long accountId,
            @RequestParam(name = "decision", required = false) FraudDecision decision,
            @RequestParam(name = "from", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(name = "to", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "50") int size
    ) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(MAX_PAGE_SIZE, Math.max(1, size));
        Page<FraudAuditEvent> result = auditEventRepository.searchEvents(
                accountId,
                decision,
                from,
                to,
                PageRequest.of(safePage, safeSize)
        );
        Page<FraudAuditEventResponse> mapped = result.map(e -> FraudAuditEventResponse.from(e, objectMapper));
        return ResponseEntity.ok(PagedResponse.from(mapped));
    }

    @GetMapping("/risk-profiles/{accountId}")
    public ResponseEntity<AccountRiskProfileResponse> getRiskProfile(@PathVariable("accountId") Long accountId) {
        AccountRiskProfile profile = riskProfileRepository.findById(accountId)
                .orElseThrow(() -> new AccountNotFoundException(accountId));
        return ResponseEntity.ok(AccountRiskProfileResponse.from(profile));
    }
}
