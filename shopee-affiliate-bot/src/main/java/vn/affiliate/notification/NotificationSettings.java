package vn.affiliate.notification;

import vn.affiliate.config.Settings;

import java.util.List;
import lombok.RequiredArgsConstructor;
import vn.affiliate.persistence.entity.NotificationChannelEntity;
import vn.affiliate.persistence.repository.NotificationChannelRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class NotificationSettings {
    public enum Channel {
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

        public String label() { return label; }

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

    public record View(String id, String label, String recipientLabel, String tokenLabel, String recipient,
                String pageId, boolean enabled, boolean tokenSaved, boolean fromEnv) {
        String target() { return pageId.isEmpty() ? recipient : pageId + ":" + recipient; }
    }
    record Destination(Channel channel, String recipient, String pageId, String token) {
        String target() { return pageId.isEmpty() ? recipient : pageId + ":" + recipient; }
    }

    private final Settings settings;
    private final NotificationChannelRepository repository;
    private final NotificationTokenCipher tokens;

    public List<View> views() {
        return java.util.Arrays.stream(Channel.values()).map(this::view).toList();
    }

    private View view(Channel channel) {
        var saved = saved(channel);
        if (saved != null)
            return new View(channel.name(),channel.label,channel.recipientLabel,channel.tokenLabel,
                saved.getRecipient(),saved.getPageId(),saved.isEnabled(),saved.getEncryptedToken()!=null,false);
        var legacy = legacy(channel);
        return new View(channel.name(),channel.label,channel.recipientLabel,channel.tokenLabel,
            legacy==null ? "" : legacy.recipient(),"",legacy!=null,legacy!=null,legacy!=null);
    }

    Destination destination(Channel channel) {
        var saved = saved(channel);
        if (saved == null) return legacy(channel);
        if (!saved.isEnabled() || saved.getEncryptedToken()==null) return null;
        return new Destination(channel,saved.getRecipient(),saved.getPageId(),
            tokens.decrypt(channel, saved.getEncryptedToken()));
    }

    private NotificationChannelEntity saved(Channel channel) {
        return repository.findById(channel.name()).orElse(null);
    }

    private Destination legacy(Channel channel) {
        if (channel != Channel.telegram) return null;
        var token = settings.get("TELEGRAM_BOT_TOKEN");
        var recipient = settings.get("TELEGRAM_CHAT_ID");
        return channel.validToken(token) && channel.validDestination(recipient,"")
            ? new Destination(channel,recipient,"",token) : null;
    }

    @Transactional
    public void save(Channel channel, boolean enabled, String recipient, String page, String token) {
        recipient=recipient.strip();
        page=channel==Channel.messenger ? page.strip() : "";
        token=token.strip();
        var existing = saved(channel);
        byte[] encrypted = null;
        if (!token.isEmpty()) {
            if (!channel.validToken(token)) throw new IllegalArgumentException("Token chưa đúng định dạng.");
            encrypted=tokens.encrypt(channel, token);
        } else if (existing == null) {
            var old = legacy(channel);
            if (old != null) encrypted=tokens.encrypt(channel, old.token());
        }
        if ((enabled || !recipient.isEmpty() || !page.isEmpty()) && !channel.validDestination(recipient,page))
            throw new IllegalArgumentException("Kiểm tra ID người nhận và ID Trang.");
        if (enabled && encrypted==null && (existing==null || existing.getEncryptedToken()==null))
            throw new IllegalArgumentException("Nhập token để bật kênh.");
        repository.upsert(channel.name(), enabled, recipient, page, encrypted);
    }
}
