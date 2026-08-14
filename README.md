# Payment Engine

I've always been curious how payment systems actually work under the hood, so
I built this as a way to dig in hands-on — a microservices-based payment
processing engine to explore secure-by-design patterns for financial systems:
service-to-service authentication, dependency and static-analysis scanning,
and cryptographic message signing backed by a cloud KMS.

This is a portfolio/learning project. Business logic (balances, transfers, settlement)
is intentionally simplified — the focus is the security and platform engineering
around it.

## Architecture

Three independently deployable Spring Boot services, each owning a distinct step
in a funds-transfer flow:

| Service | Port | Responsibility |
|---|---|---|
| `account-enquiry-service` | 8080 | Account balances, debit/credit operations |
| `clearing-service` | 8081 | Orchestrates a transfer: debit → credit → settlement |
| `settlement-service` | 8082 | Records settled transfers in an append-only ledger |

```
Client
  │  POST /transfer
  ▼
clearing-service ──(JWT + RS256 signature)──▶ account-enquiry-service  (debit)
      │           ──(JWT + RS256 signature)──▶ account-enquiry-service  (credit)
      └───────────(JWT)───────────────────────▶ settlement-service      (record)
```

## Security

A summary of the controls implemented, roughly in the order they were built:

| # | Control | Tool / mechanism |
|---|---|---|
| 1 | Secrets management | Environment variables, never hardcoded |
| 2 | Authentication & authorization | JWT (HS256) + RBAC |
| 3 | Software Composition Analysis (SCA) | Trivy |
| 4 | Static Application Security Testing (SAST) | SpotBugs + FindSecBugs |
| 5 | Message integrity / non-repudiation | RSA signing via Azure Key Vault |
| 6 | Least-privilege identity in production | Managed Identity + scoped RBAC role |
| 7 | Network segmentation | Internal-only ingress for non-public services |
| 8 | Secret hygiene in source control | Env-var indirection + git history cleanup |

### 1. Secrets management
All credentials (JWT secret, Key Vault key identifier, service URLs) are
supplied through environment variables / Spring config placeholders — never
committed to source.

### 2. Authentication & authorization — JWT + RBAC
Every inter-service call carries a short-lived (5 min) HS256 JWT with a `role`
claim. `account-enquiry-service` enforces that only callers presenting the
`clearing-service` role may debit or credit an account. The signing secret is
injected via the `JWT_SECRET` environment variable.

### 3. Software Composition Analysis (SCA) — Trivy
All three services are scanned with [Trivy](https://trivy.dev) against their
Maven dependency tree. An initial scan flagged 4 MEDIUM vulnerabilities in
`jackson-databind` (both the legacy `com.fasterxml.jackson.core` and the newer
`tools.jackson.core` coordinates). Fixed via `<dependencyManagement>` version
overrides (`2.18.9` / `3.2.1` respectively). Current state: **0 vulnerabilities**
across all three services.

### 4. Static Application Security Testing (SAST) — SpotBugs + FindSecBugs
`account-enquiry-service` is scanned with SpotBugs plus the
[FindSecBugs](https://find-sec-bugs.github.io/) security rule pack as a
proof of concept. Findings fixed:

- **High** — `DM_DEFAULT_ENCODING`: JWT signing key bytes were derived via
  `String.getBytes()` without an explicit charset. Fixed to use
  `StandardCharsets.UTF_8` explicitly.
- **Medium** — `CT_CONSTRUCTOR_THROW`: constructor could throw, leaving the
  object exposed to finalizer-based attacks. Fixed by making the class `final`.
- **Low** — `REC_CATCH_EXCEPTION`: overly broad `catch (Exception e)` around
  JWT validation. Narrowed to `JwtException | IllegalArgumentException`.
- 3 informational `SPRING_ENDPOINT` findings suppressed via an exclude filter
  (they flag standard `@RestController` classes, not actual bugs).

Result: 0 findings, clean `spotbugs:check` build. Rolling this out to
`clearing-service` and `settlement-service` is a deliberate, scoped-down
decision (time-boxed effort) rather than an oversight.

### 5. Message signing — RSA via Azure Key Vault
Beyond JWT (which proves *who* is calling), fund-moving requests are also
signed end-to-end for message integrity:

- A 2048-bit RSA key (`payment-engine-signing-key`) is generated and held in
  **Azure Key Vault**. The private key material never leaves the vault.
- `clearing-service` computes a SHA-256 digest of the canonical payload
  (`accountId:amount`) and asks Key Vault to sign it (RS256), attaching the
  result as an `X-Signature` header.
- `account-enquiry-service` independently asks Key Vault to verify that
  signature before processing a debit or credit.

This means a request must satisfy **two independent checks** — a valid JWT
*and* a valid cryptographic signature — before any balance changes.

### 6. Least-privilege identity in production
Locally, Key Vault access uses `DefaultAzureCredential` backed by an `az login`
session. In the deployed environment, each Container App instead uses a
**system-assigned managed identity** — no credentials are baked into the image
or passed as secrets. That identity is granted only the **Key Vault Crypto
User** role (sign/verify — not manage or delete) scoped to the vault, and a
separate identity is used purely to pull images from ACR
(`--registry-identity system`). `DefaultAzureCredential` resolves to the
managed identity automatically in Azure, so no code change was needed between
local and cloud.

### 7. Network segmentation
Of the three deployed services, only `clearing-service` has external ingress
(it's the public entry point, `POST /transfer`). `account-enquiry-service` and
`settlement-service` — the two that hold balance and ledger data — are
deployed with **internal-only ingress**, reachable exclusively from other apps
inside the same Container Apps environment, not from the public internet.

### 8. Secret hygiene in source control
The Key Vault key identifier URL was briefly hardcoded in `application.properties`
and pushed to the public GitHub repo. It was moved behind an environment
variable (`KEYVAULT_SIGNING_KEY_ID`), and the git history was rewritten
(orphan branch + force-push) to remove the exposed value from prior commits
rather than just fixing it going forward.

## Known limitations

Controls that a production payment platform would need but this project
doesn't implement, listed openly rather than glossed over:

- **API Gateway** — not present; `clearing-service` is directly the public
  entry point instead of sitting behind a dedicated gateway layer.
- **mTLS** — inter-service calls are authenticated via JWT + RSA signature,
  but the transport itself is not mutual TLS.
- **HSM** — the RSA signing key lives in Azure Key Vault as a
  software-protected key, not an HSM-backed one.
- **Fraud detection (FDS)** — there's no anomaly or pattern detection on
  transaction behavior.
- **Docker/Kubernetes hardening** — images run as a non-root user, but there's
  no runtime image scanning, network policies, or pod security standards
  (the project also doesn't run on Kubernetes).

## Infrastructure & deployment

Deployed on Azure (resource group `rg-minifast`, region Southeast Asia) using
Azure Container Registry, Azure Key Vault, and Azure Container Apps.

Each service runs as its own Container App, built via `az acr build` (remote
build/push, no local Docker required) from the multi-stage `Dockerfile` in
each service directory. See [Security §6](#6-least-privilege-identity-in-production)
and [§7](#7-network-segmentation) above for the identity and ingress model.

## Tech stack

Java 17, Spring Boot 4.1, `io.jsonwebtoken` (JJWT) for JWT, Azure SDK for Java
(`azure-identity`, `azure-security-keyvault-keys`), Maven, Trivy, SpotBugs +
FindSecBugs.

## Running locally

Each service needs `JWT_SECRET` set, and `clearing-service` /
`account-enquiry-service` additionally need `KEYVAULT_SIGNING_KEY_ID` set
(the full Key Vault key identifier URL) plus an authenticated `az login`
session (for Key Vault access via `DefaultAzureCredential`).

```bash
export JWT_SECRET=<shared-secret>
export KEYVAULT_SIGNING_KEY_ID=<your-key-vault-key-identifier-url>

# terminal 1
cd account-enquiry-service && ./mvnw spring-boot:run

# terminal 2
cd clearing-service && ./mvnw spring-boot:run

# terminal 3
cd settlement-service && ./mvnw spring-boot:run
```

Then trigger a transfer:

```bash
curl -X POST "http://localhost:8081/transfer?fromAccount=A001&toAccount=A002&amount=50000"
```

## Observability

Each service exposes Micrometer/Prometheus metrics via Spring Boot Actuator at
`/actuator/prometheus`. Prometheus + Grafana are available in two flavors:

**Local** (`monitoring/`) — for development, using docker-compose with volume-mounted config:

```bash
cd monitoring
docker compose up -d
```

- Prometheus: http://localhost:9090 (scrapes all three local services every 5s
  via `host.docker.internal`)
- Grafana: http://localhost:3000 (login `admin` / `admin`)

**Azure** (`monitoring/azure/`) — deployed as two more Container Apps
(`prometheus`, `grafana`) in `env-minifast`, built the same way as the three
application services (`az acr build`, since Container Apps doesn't support
mounting local config files — the scrape config and Grafana provisioning are
baked into custom images instead). Prometheus scrapes the deployed services'
public/internal FQDNs over HTTPS; Grafana has external ingress so the
dashboard is reachable from a browser, protected by an admin password stored
as a Container Apps secret (not the local `admin`/`admin` default).

Both flavors auto-provision the same "Payment Engine — Overview" dashboard:
request rate, p95 latency, JVM heap usage, and 5xx error rate per service.

## Roadmap

Nothing outstanding right now beyond the intentionally-scoped-down items
noted inline above (SAST rollout to all services, custom domain).

## Disclaimer

This is a personal portfolio project built for learning purposes — it isn't
tied to, or a copy of, any real-world payment scheme. Any credentials shown
during development are just placeholders and were never used in a live
environment.
