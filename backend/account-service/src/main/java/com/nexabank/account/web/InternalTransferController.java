package com.nexabank.account.web;

import com.nexabank.account.service.AccountService;
import com.nexabank.account.service.AccountService.PostingResult;
import com.nexabank.account.web.AccountDtos.TransferPostingRequest;
import com.nexabank.account.web.AccountDtos.TransferPostingResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Service-to-service endpoint. In Phase 3 it is protected with an OAuth2 client-credentials token
 * and is never routed through the public gateway.
 */
@RestController
@RequestMapping("/internal/v1/accounts/transfers")
public class InternalTransferController {

    private final AccountService service;

    public InternalTransferController(AccountService service) {
        this.service = service;
    }

    @PostMapping
    public TransferPostingResponse post(@Valid @RequestBody TransferPostingRequest request) {
        PostingResult result = service.postTransfer(request.reference(), request.initiatingCustomerId(), request.sourceAccountId(),
                request.targetAccountId(), request.amount(), request.currency());
        return new TransferPostingResponse(result.reference(), result.replayed());
    }
}
