package edu.mailpractice;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import javax.crypto.*;
import javax.crypto.spec.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.*;
import java.util.*;

@Service
public class SecretBox {
    private final SecretKey key;
    public SecretBox(@Value("${MAIL_SECRET_KEY:}") String configured,
                     @Value("${mail-system.secret-key-file:./data/mail-secret.key}") String location) throws Exception {
        byte[] bytes;
        if (configured != null && !configured.isBlank()) bytes = Base64.getDecoder().decode(configured.strip());
        else {
            Path path = Path.of(location).toAbsolutePath(); Files.createDirectories(path.getParent());
            if (!Files.exists(path)) {
                byte[] generated = new byte[32]; new SecureRandom().nextBytes(generated);
                try {
                    Files.writeString(path, Base64.getEncoder().encodeToString(generated), StandardOpenOption.CREATE_NEW);
                    AclFileAttributeView acl = Files.getFileAttributeView(path, AclFileAttributeView.class);
                    if (acl != null) acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW)
                        .setPrincipal(Files.getOwner(path)).setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
                    else Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
                } catch (FileAlreadyExistsException ignored) { }
            }
            bytes = Base64.getDecoder().decode(Files.readString(path).strip());
        }
        if (bytes.length != 32) throw new IllegalStateException("MAIL_SECRET_KEY must encode 32 random bytes in Base64");
        key = new SecretKeySpec(bytes, "AES");
    }
    public String seal(String plaintext) {
        try {
            byte[] iv = new byte[12]; new SecureRandom().nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(iv) + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException error) { throw new IllegalStateException(error); }
    }
    public String open(String value) {
        try {
            String[] parts = value.split("\\.", 2); Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, Base64.getUrlDecoder().decode(parts[0])));
            return new String(cipher.doFinal(Base64.getUrlDecoder().decode(parts[1])), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | RuntimeException error) { throw new ApiError(500, "邮箱绑定密钥不可用，请恢复密钥备份"); }
    }
}
