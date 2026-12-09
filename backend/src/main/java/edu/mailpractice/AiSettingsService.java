package edu.mailpractice;

import edu.mailpractice.Domain.AiSetting;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

/**
 * Per-user "bring your own key" settings.
 *
 * <p>A key is verified once (a minimal provider call) before it is stored, encrypted with the project
 * AES-GCM secret. The clear text is never returned by the API: the UI only sees the platform and the last
 * four characters. Removing the row immediately disables AI analysis for that user.
 */
@Service
public class AiSettingsService {
    private final Repositories.AiSettings settings;
    private final AiChatClient client;
    private final SecretBox secretBox;
    private final boolean verifyOnSave;

    public AiSettingsService(Repositories.AiSettings settings, AiChatClient client, SecretBox secretBox,
                             @Value("${mail-system.ai.verify-on-save:true}") boolean verifyOnSave) {
        this.settings = settings;
        this.client = client;
        this.secretBox = secretBox;
        this.verifyOnSave = verifyOnSave;
    }

    /** Lightweight key status for the mail-analysis response (no provider catalog). */
    public Map<String, Object> summary(Long accountId) {
        AiSetting row = settings.findById(accountId).orElse(null);
        AiProviders.Provider provider = row == null ? null : AiProviders.byIdOrNull(row.provider);
        LinkedHashMap<String, Object> summary = new LinkedHashMap<>();
        summary.put("configured", row != null && provider != null);
        summary.put("provider", row == null ? null : row.provider);
        summary.put("providerLabel", provider == null ? null : provider.label());
        summary.put("model", row == null ? null : row.model);
        summary.put("maskedKey", row == null ? null : "••••" + row.keyHint);
        return summary;
    }

    public Map<String, Object> view(Long accountId) {
        AiSetting row = settings.findById(accountId).orElse(null);
        LinkedHashMap<String, Object> view = new LinkedHashMap<>(summary(accountId));
        view.put("updatedAt", row == null ? null : row.updatedAt);
        view.put("verifiedAt", row == null ? null : row.verifiedAt);
        view.put("verifyOnSave", verifyOnSave);
        view.put("providers", AiProviders.catalog());
        return view;
    }

    /**
     * Saves or updates the caller's key. A blank {@code apiKey} keeps the existing key so a user can change
     * the model without re-pasting the secret. With verification on, an unusable key is rejected and nothing
     * is written.
     */
    public Map<String, Object> save(Long accountId, String providerId, String model, String apiKey) {
        AiProviders.Provider provider = AiProviders.byId(providerId);
        String chosenModel = model == null || model.isBlank() ? provider.defaultModel() : model.strip();
        if (!chosenModel.matches("[A-Za-z0-9._:/-]{1,100}"))
            throw ApiError.bad("模型名只能包含字母、数字和 . _ : / -，且不超过 100 个字符");
        String key = apiKey == null ? "" : apiKey.strip();
        if (!key.isEmpty() && (key.length() < 8 || key.length() > 512 || key.matches(".*\\s.*")))
            throw ApiError.bad("API Key 格式不正确：应为 8–512 个不含空白的字符");

        AiSetting row = settings.findById(accountId).orElse(null);
        if (key.isEmpty() && row == null) throw ApiError.bad("请填写 API Key");
        String clear = key.isEmpty() ? open(row) : key;
        AiCredentials credentials = new AiCredentials(provider.id(), provider.label(), provider.baseUrl(), chosenModel, clear);
        if (verifyOnSave) {
            try {
                client.verify(credentials);
            } catch (AiChatClient.AiUnavailable unavailable) {
                throw new ApiError(400, "密钥验证未通过：" + unavailable.getMessage());
            }
        }

        boolean created = row == null;
        if (created) { row = new AiSetting(); row.accountId = accountId; row.createdAt = Instant.now(); }
        row.provider = provider.id();
        row.model = chosenModel;
        if (!key.isEmpty()) {
            row.encryptedKey = secretBox.seal(key);
            row.keyHint = key.length() <= 4 ? key : key.substring(key.length() - 4);
        }
        row.updatedAt = Instant.now();
        if (verifyOnSave) row.verifiedAt = row.updatedAt;
        settings.save(row);
        return view(accountId);
    }

    public Map<String, Object> remove(Long accountId) {
        settings.deleteById(accountId);
        return view(accountId);
    }

    public boolean configured(Long accountId) {
        return settings.findById(accountId).map(row -> AiProviders.byIdOrNull(row.provider) != null).orElse(false);
    }

    /** Decrypted credentials for one analysis call; empty when the user never configured a key. */
    public Optional<AiCredentials> credentials(Long accountId) {
        AiSetting row = settings.findById(accountId).orElse(null);
        if (row == null) return Optional.empty();
        AiProviders.Provider provider = AiProviders.byIdOrNull(row.provider);
        if (provider == null) return Optional.empty();
        return Optional.of(new AiCredentials(provider.id(), provider.label(), provider.baseUrl(), row.model, open(row)));
    }

    private String open(AiSetting row) {
        try {
            return secretBox.open(row.encryptedKey);
        } catch (RuntimeException broken) {
            throw new ApiError(500, "已保存的 AI 密钥无法解密，请重新填写密钥");
        }
    }
}
