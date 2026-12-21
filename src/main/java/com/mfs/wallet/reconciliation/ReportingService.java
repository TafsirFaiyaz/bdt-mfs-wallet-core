package com.mfs.wallet.reconciliation;

import com.mfs.wallet.api.dto.DailySettlementReport;
import com.mfs.wallet.api.dto.TopAccountVolumeRow;
import com.mfs.wallet.api.dto.TransactionSummaryRow;
import com.mfs.wallet.exception.InvalidTransactionException;
import com.mfs.wallet.repository.ReportingRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;

@Service
public class ReportingService {

    private static final int MAX_TOP_ACCOUNTS_LIMIT = 100;

    private final ReportingRepository reportingRepository;

    public ReportingService(ReportingRepository reportingRepository) {
        this.reportingRepository = reportingRepository;
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public List<TransactionSummaryRow> getTransactionSummary(Instant from, Instant to) {
        Instant resolvedTo = to != null ? to : Instant.now();
        Instant resolvedFrom = from != null ? from : resolvedTo.minus(30, ChronoUnit.DAYS);
        validateRange(resolvedFrom, resolvedTo);
        return reportingRepository.queryTransactionSummary(resolvedFrom, resolvedTo);
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public DailySettlementReport getDailySettlement(LocalDate date) {
        LocalDate resolvedDate = date != null ? date : LocalDate.now(ZoneOffset.UTC);
        return reportingRepository.queryDailySettlement(resolvedDate);
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public List<TopAccountVolumeRow> getTopAccounts(Instant from, Instant to, int limit) {
        Instant resolvedTo = to != null ? to : Instant.now();
        Instant resolvedFrom = from != null ? from : resolvedTo.minus(30, ChronoUnit.DAYS);
        validateRange(resolvedFrom, resolvedTo);
        int safeLimit = Math.min(MAX_TOP_ACCOUNTS_LIMIT, Math.max(1, limit));
        return reportingRepository.queryTopAccounts(resolvedFrom, resolvedTo, safeLimit);
    }

    private void validateRange(Instant from, Instant to) {
        if (from.isAfter(to)) {
            throw new InvalidTransactionException(
                    "INVALID_TIME_RANGE",
                    "'from' timestamp must not be after 'to' timestamp"
            );
        }
    }
}
