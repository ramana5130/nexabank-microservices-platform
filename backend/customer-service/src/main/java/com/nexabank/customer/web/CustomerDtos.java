package com.nexabank.customer.web;

import com.nexabank.customer.domain.Customer;
import com.nexabank.customer.domain.KycStatus;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Past;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public final class CustomerDtos {

    private CustomerDtos() {
    }

    public record RegisterCustomerRequest(
            @NotBlank @Size(max = 100) String firstName,
            @NotBlank @Size(max = 100) String lastName,
            @NotBlank @Email @Size(max = 255) String email,
            @Size(max = 30) String phone,
            @NotNull @Past LocalDate dateOfBirth) {
    }

    public record KycDecisionRequest(
            @NotNull KycStatus status,
            @Size(max = 255) String reason) {
    }

    public record CustomerResponse(
            UUID id,
            String firstName,
            String lastName,
            String email,
            String phone,
            LocalDate dateOfBirth,
            KycStatus kycStatus,
            String kycReason,
            Instant createdAt,
            Instant updatedAt) {

        public static CustomerResponse from(Customer c) {
            return new CustomerResponse(c.getId(), c.getFirstName(), c.getLastName(), c.getEmail(), c.getPhone(),
                    c.getDateOfBirth(), c.getKycStatus(), c.getKycReason(), c.getCreatedAt(), c.getUpdatedAt());
        }
    }
}
