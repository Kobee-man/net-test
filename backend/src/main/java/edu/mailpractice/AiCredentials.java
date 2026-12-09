package edu.mailpractice;

/** Per-request credentials decrypted from one user's stored settings; never logged or persisted in this form. */
public record AiCredentials(String provider, String providerLabel, String baseUrl, String model, String apiKey) {
    @Override public String toString() { return "AiCredentials[" + provider + ", " + model + "]"; }
}
