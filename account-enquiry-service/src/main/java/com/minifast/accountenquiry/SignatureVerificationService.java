package com.minifast.accountenquiry;

import com.azure.identity.DefaultAzureCredentialBuilder;
import com.azure.security.keyvault.keys.cryptography.CryptographyClient;
import com.azure.security.keyvault.keys.cryptography.CryptographyClientBuilder;
import com.azure.security.keyvault.keys.cryptography.models.SignatureAlgorithm;
import com.azure.security.keyvault.keys.cryptography.models.VerifyResult;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/**
 * Verifies RS256 signatures produced by clearing-service using the RSA key
 * held in Azure Key Vault (same key, verify-only operation — no private key
 * material is ever exposed to this service).
 */
@Component
public final class SignatureVerificationService {

    private final CryptographyClient cryptographyClient;

    public SignatureVerificationService(@Value("${keyvault.signing-key-id}") String keyId) {
        this.cryptographyClient = new CryptographyClientBuilder()
                .keyIdentifier(keyId)
                .credential(new DefaultAzureCredentialBuilder().build())
                .buildClient();
    }

    /**
     * Verifies that {@code signatureBase64} is a valid RS256 signature over {@code payload}.
     * Returns false (never throws) for malformed input so callers can treat it uniformly
     * as "signature invalid".
     */
    public boolean verify(String payload, String signatureBase64) {
        if (signatureBase64 == null || signatureBase64.isBlank()) {
            return false;
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(payload.getBytes(StandardCharsets.UTF_8));
            byte[] signature = Base64.getDecoder().decode(signatureBase64);
            VerifyResult result = cryptographyClient.verify(SignatureAlgorithm.RS256, digest, signature);
            return result.isValid();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
