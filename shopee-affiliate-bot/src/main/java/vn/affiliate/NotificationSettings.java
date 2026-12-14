package vn.affiliate;

import static java.nio.charset.StandardCharsets.UTF_8;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class NotificationSettings {
    enum Channel {
        telegram("Telegram", "Chat ID", "Bot Token", true),
        zalo("Zalo", "Chat ID", "Bot Token", true),
        messenger("Messenger", "ID người nhận của Trang (PSID)", "Page Access Token", false);

        final String label, recipientLabel, tokenLabel;
        final boolean files;

        Channel(String label, String recipientLabel, String tokenLabel, boolean files) {
            this.label=label;
            this.recipientLabel=recipientLabel;
            this.tokenLabel=tokenLabel;
            this.files=files;
        }

        boolean validToken(String token) {
            return token.length()<=2048 && switch (this) {
                case telegram -> token.matches("[0-9]+:[A-Za-z0-9_-]+");
                case zalo -> token.matches("[0-9]+:[A-Za-z0-9._~-]+");
                case messenger -> token.matches("[A-Za-z0-9._-]+");
            };
        }

        boolean validDestination(String recipient, String page) {
            return recipient.length()<=128 && switch (this) {
                case telegram -> recipient.matches("-?[0-9]+|@[A-Za-z0-9_]+");
                case zalo -> recipient.matches("[A-Za-z0-9._-]+");
                case messenger -> recipient.matches("[0-9]+") && page.matches("[0-9]{1,32}");
            };
        }
    }

    record View(String id, String label, String recipientLabel, String tokenLabel, String recipient,
                String pageId, boolean enabled, boolean tokenSaved, boolean fromEnv) {
        String target() { return pageId.isEmpty() ? recipient : pageId + ":" + recipient; }
    }
    record Destination(Channel channel, String recipient, String pageId, String token) {
        String target() { return pageId.isEmpty() ? recipient : pageId + ":" + recipient; }
    }
    private record Saved(boolean enabled, String recipient, String pageId, byte[] token) {}

    private static final SecureRandom RANDOM = new SecureRandom();
    private final Settings settings;
    private final JdbcTemplate db;

    NotificationSettings(Settings settings, JdbcTemplate db) {
        this.settings=settings;
        this.db=db;
    }

    List<View> views() {
        return java.util.Arrays.stream(Channel.values()).map(this::view).toList();
    }

    private View view(Channel channel) {
        var saved = saved(channel);
        if (saved != null)
            return new View(channel.name(),channel.label,channel.recipientLabel,channel.tokenLabel,
                saved.recipient(),saved.pageId(),saved.enabled(),saved.token()!=null,false);
        var legacy = legacy(channel);
        return new View(channel.name(),channel.label,channel.recipientLabel,channel.tokenLabel,
            legacy==null ? "" : legacy.recipient(),"",legacy!=null,legacy!=null,legacy!=null);
    }

    Destination destination(Channel channel) {
        var saved = saved(channel);
        if (saved == null) return legacy(channel);
        if (!saved.enabled() || saved.token()==null) return null;
        return new Destination(channel,saved.recipient(),saved.pageId(),
            new String(crypt(channel,Cipher.DECRYPT_MODE,saved.token()),UTF_8));
    }

    private Saved saved(Channel channel) {
        return db.query("SELECT enabled,recipient,page_id,encrypted_token FROM notification_channels WHERE channel=?",
            (rs,i) -> new Saved(rs.getBoolean(1),rs.getString(2),rs.getString(3),rs.getBytes(4)),channel.name())
            .stream().findFirst().orElse(null);
    }

    private Destination legacy(Channel channel) {
        if (channel != Channel.telegram) return null;
        var token = settings.get("TELEGRAM_BOT_TOKEN");
        var recipient = settings.get("TELEGRAM_CHAT_ID");
        return channel.validToken(token) && channel.validDestination(recipient,"")
            ? new Destination(channel,recipient,"",token) : null;
    }

    @Transactional
    void save(Channel channel, boolean enabled, String recipient, String page, String token) {
        recipient=recipient.strip();
        page=channel==Channel.messenger ? page.strip() : "";
        token=token.strip();
        var existing = saved(channel);
        byte[] encrypted = null;
        if (!token.isEmpty()) {
            if (!channel.validToken(token)) throw new IllegalArgumentException("Token chưa đúng định dạng.");
            encrypted=crypt(channel,Cipher.ENCRYPT_MODE,token.getBytes(UTF_8));
        } else if (existing == null) {
            var old = legacy(channel);
            if (old != null) encrypted=crypt(channel,Cipher.ENCRYPT_MODE,old.token().getBytes(UTF_8));
        }
        if ((enabled || !recipient.isEmpty() || !page.isEmpty()) && !channel.validDestination(recipient,page))
            throw new IllegalArgumentException("Kiểm tra ID người nhận và ID Trang.");
        if (enabled && encrypted==null && (existing==null || existing.token()==null))
            throw new IllegalArgumentException("Nhập token để bật kênh.");
        db.update("""
            INSERT INTO notification_channels(channel,enabled,recipient,page_id,encrypted_token) VALUES (?,?,?,?,?)
            ON CONFLICT(channel) DO UPDATE SET enabled=excluded.enabled,recipient=excluded.recipient,page_id=excluded.page_id,
            encrypted_token=COALESCE(excluded.encrypted_token,notification_channels.encrypted_token)
            """,channel.name(),enabled,recipient,page,encrypted);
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
