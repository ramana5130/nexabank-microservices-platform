package com.nexabank.customer.domain;

import com.nexabank.security.AuthenticatedIdentity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "customers")
public class Customer {

    @Id
    private UUID id;

    @Version
    private Long version;

    @Column(name = "identity_issuer", length = 512, updatable = false)
    private String identityIssuer;

    @Column(name = "identity_subject", length = 255, updatable = false)
    private String identitySubject;

    @Column(name = "first_name", nullable = false, length = 100)
    private String firstName;

    @Column(name = "last_name", nullable = false, length = 100)
    private String lastName;

    @Column(nullable = false, length = 255)
    private String email;

    @Column(length = 30)
    private String phone;

    @Column(name = "date_of_birth", nullable = false)
    private LocalDate dateOfBirth;

    @Enumerated(EnumType.STRING)
    @Column(name = "kyc_status", nullable = false, length = 20)
    private KycStatus kycStatus;

    @Column(name = "kyc_reason", length = 255)
    private String kycReason;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Customer() {
        // for JPA
    }

    public Customer(String firstName, String lastName, String email, String phone, LocalDate dateOfBirth) {
        this(firstName, lastName, email, phone, dateOfBirth, null);
    }

    public Customer(String firstName, String lastName, String email, String phone, LocalDate dateOfBirth,
            AuthenticatedIdentity identity) {
        if (identity != null) {
            this.identityIssuer = identity.issuer();
            this.identitySubject = identity.subject();
        }
        this.id = UUID.randomUUID();
        this.firstName = firstName;
        this.lastName = lastName;
        this.email = email;
        this.phone = phone;
        this.dateOfBirth = dateOfBirth;
        this.kycStatus = KycStatus.PENDING;
        this.createdAt = Instant.now();
        this.updatedAt = this.createdAt;
    }

    public boolean belongsTo(AuthenticatedIdentity identity) {
        // SQL Server string equality can ignore trailing spaces even with a binary collation.
        return identity.issuer().equals(identityIssuer) && identity.subject().equals(identitySubject);
    }

    public void applyKycDecision(KycStatus decision, String reason) {
        this.kycStatus = decision;
        this.kycReason = reason;
        this.updatedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public String getFirstName() {
        return firstName;
    }

    public String getLastName() {
        return lastName;
    }

    public String getEmail() {
        return email;
    }

    public String getPhone() {
        return phone;
    }

    public LocalDate getDateOfBirth() {
        return dateOfBirth;
    }

    public KycStatus getKycStatus() {
        return kycStatus;
    }

    public String getKycReason() {
        return kycReason;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
