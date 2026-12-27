package com.nexabank.customer.web;

import com.nexabank.customer.domain.Customer;
import com.nexabank.customer.domain.KycStatus;
import com.nexabank.customer.service.CustomerService;
import com.nexabank.customer.web.CustomerDtos.CustomerResponse;
import com.nexabank.customer.web.CustomerDtos.KycDecisionRequest;
import com.nexabank.customer.web.CustomerDtos.RegisterCustomerRequest;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

@RestController
@RequestMapping("/api/v1/customers")
public class CustomerController {

    private final CustomerService service;

    public CustomerController(CustomerService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<CustomerResponse> register(@Valid @RequestBody RegisterCustomerRequest request) {
        Customer customer = service.register(request.firstName(), request.lastName(), request.email(),
                request.phone(), request.dateOfBirth());
        URI location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{id}")
                .buildAndExpand(customer.getId())
                .toUri();
        return ResponseEntity.created(location).body(CustomerResponse.from(customer));
    }

    public record CurrentCustomer(UUID customerId, KycStatus kycStatus) {}

    @GetMapping("/me")
    public CurrentCustomer me() {
        Customer customer = service.me();
        return new CurrentCustomer(customer.getId(), customer.getKycStatus());
    }

    @GetMapping("/{id}")
    public CustomerResponse get(@PathVariable UUID id) {
        return CustomerResponse.from(service.get(id));
    }

    @PatchMapping("/{id}/kyc")
    public CustomerResponse decideKyc(@PathVariable UUID id, @Valid @RequestBody KycDecisionRequest request) {
        return CustomerResponse.from(service.decideKyc(id, request.status(), request.reason()));
    }
}
