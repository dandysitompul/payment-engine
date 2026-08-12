package com.minifast.clearing;

import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import java.util.Map;

@RestController
@RequestMapping("/transfer")
public class TransferController {

    @Value("${account.service.url}")
    private String accountServiceUrl;

    @Value("${settlement.service.url}")
    private String settlementServiceUrl;

    private final RestTemplate restTemplate = new RestTemplate();
    private final JwtUtil jwtUtil;
    private final MessageSigningService signingService;

    public TransferController(JwtUtil jwtUtil, MessageSigningService signingService) {
        this.jwtUtil = jwtUtil;
        this.signingService = signingService;
    }

    private HttpEntity<Void> buildAuthenticatedRequest() {
        String token = jwtUtil.generateToken("clearing-service");
        HttpHeaders headers = new HttpHeaders();
        headers.set("Authorization", "Bearer " + token);
        return new HttpEntity<>(headers);
    }

    /**
     * Builds a request carrying both the JWT (authentication/authorization) and
     * an RS256 signature over "accountId:amount" (message integrity), signed via
     * the RSA key held in Azure Key Vault.
     */
    private HttpEntity<Void> buildSignedRequest(String accountId, Double amount) {
        String token = jwtUtil.generateToken("clearing-service");
        String payload = accountId + ":" + amount;
        String signature = signingService.sign(payload);

        HttpHeaders headers = new HttpHeaders();
        headers.set("Authorization", "Bearer " + token);
        headers.set("X-Signature", signature);
        return new HttpEntity<>(headers);
    }

    @PostMapping
    public Map<String, Object> transfer(
            @RequestParam String fromAccount,
            @RequestParam String toAccount,
            @RequestParam Double amount) {

        if (amount == null || amount <= 0) {
            return Map.of("error", "Amount must be positive");
        }
        if (fromAccount.equals(toAccount)) {
            return Map.of("error", "Cannot transfer to the same account");
        }

        String debitUrl = UriComponentsBuilder
                .fromUriString(accountServiceUrl + "/accounts/{accountId}/debit")
                .queryParam("amount", amount)
                .buildAndExpand(fromAccount)
                .toUriString();

        Map debitResult = restTemplate.postForObject(debitUrl, buildSignedRequest(fromAccount, amount), Map.class);

        if (debitResult.containsKey("error")) {
            return Map.of("status", "failed", "reason", debitResult.get("error"));
        }

        String creditUrl = UriComponentsBuilder
                .fromUriString(accountServiceUrl + "/accounts/{accountId}/credit")
                .queryParam("amount", amount)
                .buildAndExpand(toAccount)
                .toUriString();

        restTemplate.postForObject(creditUrl, buildSignedRequest(toAccount, amount), Map.class);

        String settlementUrl = UriComponentsBuilder
                .fromUriString(settlementServiceUrl + "/settlements")
                .queryParam("fromAccount", fromAccount)
                .queryParam("toAccount", toAccount)
                .queryParam("amount", amount)
                .toUriString();

        Map settlementResult = restTemplate.postForObject(settlementUrl, buildAuthenticatedRequest(), Map.class);

        return Map.of(
                "status", "success",
                "from", fromAccount,
                "to", toAccount,
                "amount", amount,
                "settlementId", settlementResult.get("settlementId")
        );
    }
}