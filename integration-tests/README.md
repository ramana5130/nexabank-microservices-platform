# Phase 3.7.5 security regression

Run from the repository root with Java 21, Docker running Linux containers and the SQL Server 2022 Developer image available locally. The task starts SQL Server with `ACCEPT_EULA=Y`. Run it only if you accept the SQL Server license terms.

```powershell
# Only needed if the image is missing
docker pull mcr.microsoft.com/mssql/server:2022-latest

.\gradlew.bat test e2eTest
```

The regular `test` task stays Docker-free. The separate `e2eTest` task builds all six boot JARs and launches them on temporary loopback ports. It creates five databases in a disposable container, runs Flyway and removes the container after the suite. Your running services can stay up. Allow several minutes for cold startup.

The test gateway gives customer and account calls 20 seconds to accommodate six cold JVMs on one machine. The posting grant retains its three-second timeout. This suite checks behavior under a simulated grant timeout. It does not measure normal gateway latency or reproduce every cause of a 504.

## Kafka and Ledger regression

With the local `apache/kafka:4.1.1` image, run `.\gradlew.bat test e2eTest -PwithKafka`.
The suite launches its own broker, injects a one-time SQL credit failure,
and republishes the completed transfers. It waits for the Ledger group's
offsets to advance past the duplicates and checks the source debits,
destination credits, event references and absence of a failed transfer journal.
The suite waits for the Notification group's initial positions on both
topics before sending transfers. It checks both outcomes, stops Notification,
and verifies that only Ledger advances through the completed-event replays.
After restart Notification must catch up without duplicating pending email rows for completed transfers. The suite also verifies sender-only notifications for failed transfers.
The disposable stack tests malformed input on the failed topic and forces
the second recipient insert to fail on the completed topic. It checks both
Notification DLTs, four database attempts, rollback, offset advancement
and two replays after removing the fault.
The default run leaves Kafka disabled.

## Ledger scaling regression

Run `.\gradlew.bat e2eTest -PwithLedgerScaling --tests "*LedgerScalingTest"`
with both Docker images available. This opt-in test launches up to eight
application JVMs, including four Ledger instances. It checks partition
ownership at each size, kills an active consumer and sends a duplicate pair
to its partition. The survivors must catch up and post one balanced journal.

## What to look for

- Asha and Ram each register a fresh profile. A second email for the same identity fails with 409. KYC gates account opening. Only the officer verifies KYC and the teller makes the initial ₹1,000 deposit in this workflow.
- Ram cannot see Asha's profile or accounts, open an account for her, debit her account or read her outgoing transfer. Direct internal posting rejects a customer token and a service token with the wrong client.
- The test issuer delays the first posting grant past the three-second client timeout. The API reports 503 and PENDING. Both balances stay unchanged. Retrying with the same key completes the original ₹250 payment to Ram. Changing the amount returns 422.
- Ram uses the same key independently to send ₹50 back. Three simultaneous requests from Asha for ₹100 share one key. A final replay confirms completion. A frozen destination then rejects a further ₹10 payment.
- Expected balances are ₹700 and ₹300. SQL should contain four owned transfer records and three processed postings.

See [JUnit results](build/reports/tests/e2eTest/index.html) and service logs in `integration-tests/build/stack`. Search for the trace ID from a failed HTTP assertion.

## Check the real login

The automated suite signs synthetic JWTs and serves local JWKS and client credentials responses. It exercises application security with those tokens. Browser login, refresh and realm configuration still need a live Keycloak check.

Import the [gateway collection](../docs/api-documentation/nexabank-gateway.postman_collection.json). Select a linked customer, run **Keycloak UserInfo - verify login**, then **3.7.5 - Trace current customer (read only)**. Check the username and customer ID after each switch. Postman token names can be misleading. Both requests should return 200 and the second should echo the generated correlation ID.
