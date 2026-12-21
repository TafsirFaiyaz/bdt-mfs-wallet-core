package com.mfs.wallet.api.dto;

import java.time.LocalDate;

public record DailySettlementReport(
        LocalDate valueDate,
        long netCashInMinor,
        long netP2pVolumeMinor,
        long netMerchantSettlementMinor,
        long netFeeRevenueMinor,
        long totalSettledTxnCount,
        long reversalTxnCount
) {
}
