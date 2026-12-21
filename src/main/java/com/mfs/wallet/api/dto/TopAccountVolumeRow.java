package com.mfs.wallet.api.dto;

public record TopAccountVolumeRow(
        long volumeRank,
        long accountId,
        String accountCode,
        String accountType,
        long currentBalanceMinor,
        long outflowMinor,
        long inflowMinor,
        long totalVolumeMinor,
        long entryCount,
        String sanctionTier
) {
}
