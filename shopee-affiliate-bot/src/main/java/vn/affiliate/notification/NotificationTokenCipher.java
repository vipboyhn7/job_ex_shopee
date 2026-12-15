package vn.affiliate.notification;

import vn.affiliate.config.Settings;

import lombok.RequiredArgsConstructor;
import static java.nio.charset.StandardCharsets.UTF_8;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;
import vn.affiliate.notification.NotificationSettings.Channel;

@Component
@RequiredArgsConstructor
class NotificationTokenCipher {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final Settings settings;


    byte[] encrypt(Channel channel, String token) {
        return crypt(channel, Cipher.ENCRYPT_MODE, token.getBytes(UTF_8));
    }

    String decrypt(Channel channel, byte[] token) {
        return new String(crypt(channel, Cipher.DECRYPT_MODE, token), UTF_8);
    }

    private byte[] crypt(Channel channel, int mode, byte[] data) {
        String key = settings.get("SESSION_ENCRYPTION_KEY");
        if (!key.matches("(?i)[0-9a-f]{64}"))
            throw new IllegalStateException("Máy chủ cần khóa mã hóa phiên hợp lệ để lưu token.");
        try {
            var derive = Mac.getInstance("HmacSHA256");
            derive.init(new SecretKeySpec(HexFormat.of().parseHex(key),"HmacSHA256"));
            var secret = new SecretKeySpec(derive.doFinal("bot-notification-token-v1".getBytes(UTF_8)),"AES");
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            var nonce = new byte[12];
            ByteBuffer input = ByteBuffer.wrap(data);
            if (mode==Cipher.ENCRYPT_MODE) RANDOM.nextBytes(nonce);
            else input.get(nonce);
            cipher.init(mode,secret,new GCMParameterSpec(128,nonce));
            cipher.updateAAD(channel.name().getBytes(UTF_8));
            if (mode==Cipher.DECRYPT_MODE) return cipher.doFinal(data,nonce.length,input.remaining());
            var encrypted = cipher.doFinal(data);
            return ByteBuffer.allocate(nonce.length+encrypted.length).put(nonce).put(encrypted).array();
        } catch (GeneralSecurityException | java.nio.BufferUnderflowException e) {
            throw new IllegalStateException("Không đọc được token đã lưu. Kiểm tra khóa mã hóa hoặc nhập lại token.");
        }
    }
}
