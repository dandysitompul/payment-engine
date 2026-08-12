package com.minifast.clearing;

import com.azure.identity.DefaultAzureCredentialBuilder;
import com.azure.security.keyvault.keys.cryptography.CryptographyClient;
import com.azure.security.keyvault.keys.cryptography.CryptographyClientBuilder;
import com.azure.security.keyvault.keys.cryptography.models.SignResult;
import com.azure.security.keyvault.keys.cryptography.models.SignatureAlgorithm;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/**
 * Signs outgoing clearing messages using an RSA key held in Azure Key Vault.
 * The private key material never leaves Key Vault; only a SHA-256 digest of
 * the payload is sent for signing, and Key Vault returns the RS256 signature.
 */
@Component
public final class MessageSigningService {

    private final CryptographyClient cryptographyClient;

    public MessageSigningService(@Value("${keyvault.signing-key-id}") String keyId) {
        this.cryptographyClient = new CryptographyClientBuilder()
                .keyIdentifier(keyId)
                .credential(new DefaultAzureCredentialBuilder().build())
                .buildClient();
    }

    /**
     * Signs the canonical payload string and returns a Base64-encoded RS256 signature.
     */
    public String sign(String payload) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(payload.getBytes(StandardCharsets.UTF_8));
            SignResult result = cryptographyClient.sign(SignatureAlgorithm.RS256, digest);
            return Base64.getEncoder().encodeToString(result.getSignature());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }
}
