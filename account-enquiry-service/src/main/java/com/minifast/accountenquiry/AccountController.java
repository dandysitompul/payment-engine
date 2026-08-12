package com.minifast.accountenquiry;

import io.jsonwebtoken.JwtException;
import org.springframework.web.bind.annotation.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;

@RestController
@RequestMapping("/accounts")
public class AccountController {

    private final Map<String, Double> balances = new ConcurrentHashMap<>();
    private final JwtUtil jwtUtil;
    private final SignatureVerificationService signatureVerificationService;

    public AccountController(JwtUtil jwtUtil, SignatureVerificationService signatureVerificationService) {
        this.jwtUtil = jwtUtil;
        this.signatureVerificationService = signatureVerificationService;
        balances.put("A001", 1000000.0);
        balances.put("A002", 500000.0);
    }

    private String checkAuthorization(String authHeader, String requiredRole) {
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return "Unauthorized: missing or malformed token";
        }
        String token = authHeader.substring(7);
        try {
            var claims = jwtUtil.validateAndGetClaims(token);
            String role = claims.get("role", String.class);
            if (!requiredRole.equals(role)) {
                return "Forbidden: role '" + role + "' is not allowed to perform this action";
            }
            return null;
        } catch (JwtException | IllegalArgumentException e) {
            return "Unauthorized: invalid or expired token";
        }
    }

    /**
     * Verifies the RS256 signature over "accountId:amount" against the shared
     * Azure Key Vault RSA key. This checks message integrity/non-repudiation,
     * separate from and in addition to JWT authentication/authorization.
     */
    private String checkSignature(String accountId, Double amount, String signature) {
        String payload = accountId + ":" + amount;
        if (!signatureVerificationService.verify(payload, signature)) {
            return "Unauthorized: invalid or missing message signature";
        }
        return null;
    }

    @GetMapping("/{accountId}/balance")
    public Map<String, Object> getBalance(@PathVariable String accountId) {
        if (!balances.containsKey(accountId)) {
            return Map.of("error", "Account not found");
        }
        return Map.of("accountId", accountId, "balance", balances.get(accountId));
    }

    @PostMapping("/{accountId}/debit")
    public Map<String, Object> debit(
            @PathVariable String accountId,
            @RequestParam Double amount,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestHeader(value = "X-Signature", required = false) String signature) {

        String authError = checkAuthorization(authHeader, "clearing-service");
        if (authError != null) {
            return Map.of("error", authError);
        }
        String signatureError = checkSignature(accountId, amount, signature);
        if (signatureError != null) {
            return Map.of("error", signatureError);
        }

        Double current = balances.get(accountId);
        if (current == null) {
            return Map.of("error", "Account not found");
        }
        if (amount <= 0) {
            return Map.of("error", "Amount must be positive");
        }
        if (current < amount) {
            return Map.of("error", "Insufficient balance");
        }
        balances.put(accountId, current - amount);
        return Map.of("accountId", accountId, "newBalance", balances.get(accountId));
    }

    @PostMapping("/{accountId}/credit")
    public Map<String, Object> credit(
            @PathVariable String accountId,
            @RequestParam Double amount,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestHeader(value = "X-Signature", required = false) String signature) {

        String authError = checkAuthorization(authHeader, "clearing-service");
        if (authError != null) {
            return Map.of("error", authError);
        }
        String signatureError = checkSignature(accountId, amount, signature);
        if (signatureError != null) {
            return Map.of("error", signatureError);
        }

        if (amount <= 0) {
            return Map.of("error", "Amount must be positive");
        }
        Double current = balances.getOrDefault(accountId, 0.0);
        balances.put(accountId, current + amount);
        return Map.of("accountId", accountId, "newBalance", balances.get(accountId));
    }
}