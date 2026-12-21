package com.mfs.wallet.api.controller;

import com.mfs.wallet.api.dto.DailySettlementReport;
import com.mfs.wallet.api.dto.TopAccountVolumeRow;
import com.mfs.wallet.api.dto.TransactionSummaryRow;
import com.mfs.wallet.reconciliation.ReportingService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/v1/reports")
public class ReportingController {

    private final ReportingService reportingService;

    public ReportingController(ReportingService reportingService) {
        this.reportingService = reportingService;
    }

    @GetMapping("/transactions/summary")
    public ResponseEntity<List<TransactionSummaryRow>> getTransactionSummary(
            @RequestParam(name = "from", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(name = "to", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to
    ) {
        return ResponseEntity.ok(reportingService.getTransactionSummary(from, to));
    }

    @GetMapping("/daily-settlement")
    public ResponseEntity<DailySettlementReport> getDailySettlement(
            @RequestParam(name = "date", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date
    ) {
        return ResponseEntity.ok(reportingService.getDailySettlement(date));
    }

    @GetMapping("/top-accounts")
    public ResponseEntity<List<TopAccountVolumeRow>> getTopAccounts(
            @RequestParam(name = "from", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(name = "to", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(name = "limit", defaultValue = "10") int limit
    ) {
        return ResponseEntity.ok(reportingService.getTopAccounts(from, to, limit));
    }
}
