package com.mfs.wallet.api.controller;

import com.mfs.wallet.api.dto.CashInRequest;
import com.mfs.wallet.api.dto.MerchantPaymentRequest;
import com.mfs.wallet.api.dto.ReverseTransactionRequest;
import com.mfs.wallet.api.dto.TransactionResponse;
import com.mfs.wallet.api.dto.TransferRequest;
import com.mfs.wallet.idempotency.IdempotencyHeaders;
import com.mfs.wallet.idempotency.IdempotencyService;
import com.mfs.wallet.idempotency.Idempotent;
import com.mfs.wallet.idempotency.IdempotentExecutionResult;
import com.mfs.wallet.service.AccountService;
import com.mfs.wallet.service.LedgerTransferService;
import com.mfs.wallet.service.PostedTransactionResult;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class LedgerTransferController {

    private final LedgerTransferService ledgerTransferService;
    private final IdempotencyService idempotencyService;
    private final AccountService accountService;

    public LedgerTransferController(
            LedgerTransferService ledgerTransferService,
            IdempotencyService idempotencyService,
            AccountService accountService
    ) {
        this.ledgerTransferService = ledgerTransferService;
        this.idempotencyService = idempotencyService;
        this.accountService = accountService;
    }

    @Idempotent
    @PostMapping("/transfers")
    public ResponseEntity<String> executeTransfer(
            @RequestHeader(value = IdempotencyHeaders.IDEMPOTENCY_KEY, required = false) String idempotencyKey,
            @Valid @RequestBody TransferRequest request,
            HttpServletRequest httpRequest
    ) {
        IdempotentExecutionResult result = idempotencyService.execute(
                idempotencyKey,
                request.fromAccountId(),
                httpRequest.getMethod(),
                httpRequest.getRequestURI(),
                request,
                () -> ledgerTransferService.executeTransfer(
                        request.fromAccountId(),
                        request.toAccountId(),
                        request.amountMinor(),
                        request.referenceId(),
                        request.description()
                )
        );
        return result.toResponseEntity();
    }

    @Idempotent
    @PostMapping("/cash-in")
    public ResponseEntity<String> executeCashIn(
            @RequestHeader(value = IdempotencyHeaders.IDEMPOTENCY_KEY, required = false) String idempotencyKey,
            @Valid @RequestBody CashInRequest request,
            HttpServletRequest httpRequest
    ) {
        IdempotentExecutionResult result = idempotencyService.execute(
                idempotencyKey,
                request.targetAccountId(),
                httpRequest.getMethod(),
                httpRequest.getRequestURI(),
                request,
                () -> ledgerTransferService.executeCashIn(
                        request.targetAccountId(),
                        request.amountMinor(),
                        request.referenceId(),
                        request.description()
                )
        );
        return result.toResponseEntity();
    }

    @Idempotent
    @PostMapping("/merchant-payments")
    public ResponseEntity<String> executeMerchantPayment(
            @RequestHeader(value = IdempotencyHeaders.IDEMPOTENCY_KEY, required = false) String idempotencyKey,
            @Valid @RequestBody MerchantPaymentRequest request,
            HttpServletRequest httpRequest
    ) {
        IdempotentExecutionResult result = idempotencyService.execute(
                idempotencyKey,
                request.payerAccountId(),
                httpRequest.getMethod(),
                httpRequest.getRequestURI(),
                request,
                () -> ledgerTransferService.executeMerchantPayment(
                        request.payerAccountId(),
                        request.merchantAccountId(),
                        request.amountMinor(),
                        request.resolvedFeeMinor(),
                        request.referenceId(),
                        request.description()
                )
        );
        return result.toResponseEntity();
    }

    @PostMapping("/transactions/{id}/reverse")
    public ResponseEntity<TransactionResponse> reverseTransaction(
            @PathVariable("id") Long transactionId,
            @Valid @RequestBody(required = false) ReverseTransactionRequest request
    ) {
        String reason = request != null ? request.reason() : null;
        PostedTransactionResult result = ledgerTransferService.reverseTransaction(transactionId, reason);
        return ResponseEntity.status(HttpStatus.CREATED).body(TransactionResponse.from(result));
    }

    @GetMapping("/transactions/{id}")
    public ResponseEntity<TransactionResponse> getTransaction(@PathVariable("id") Long transactionId) {
        return ResponseEntity.ok(TransactionResponse.from(accountService.getTransaction(transactionId)));
    }
}
