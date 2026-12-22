rootProject.name = "nexabank-microservices-platform"

include(
    "backend:api-gateway",
    "backend:customer-service",
    "backend:account-service",
    "backend:transaction-service",
)
