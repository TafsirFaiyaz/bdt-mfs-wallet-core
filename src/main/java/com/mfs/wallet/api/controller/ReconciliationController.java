package com.mfs.wallet.api.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mfs.wallet.api.dto.PagedResponse;
import com.mfs.wallet.api.dto.ReconciliationRunResponse;
import com.mfs.wallet.domain.entity.ReconciliationRun;
import com.mfs.wallet.reconciliation.ReconciliationService;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/reconciliation")
public class ReconciliationController {

    private final ReconciliationService reconciliationService;
    private final ObjectMapper objectMapper;

    public ReconciliationController(ReconciliationService reconciliationService, ObjectMapper objectMapper) {
        this.reconciliationService = reconciliationService;
        this.objectMapper = objectMapper;
    }

    @PostMapping("/run")
    public ResponseEntity<ReconciliationRunResponse> triggerReconciliation() {
        ReconciliationRun run = reconciliationService.runReconciliation();
        return ResponseEntity.ok(ReconciliationRunResponse.from(run, objectMapper));
    }

    @GetMapping("/runs")
    public ResponseEntity<PagedResponse<ReconciliationRunResponse>> listRuns(
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size
    ) {
        Page<ReconciliationRunResponse> mapped = reconciliationService.getRuns(page, size)
                .map(run -> ReconciliationRunResponse.from(run, objectMapper));
        return ResponseEntity.ok(PagedResponse.from(mapped));
    }
}
