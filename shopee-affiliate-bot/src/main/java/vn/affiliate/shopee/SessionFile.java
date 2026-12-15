package vn.affiliate.shopee;

import vn.affiliate.config.Settings;

import java.nio.ByteBuffer;
import static java.nio.charset.StandardCharsets.UTF_8;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HexFormat;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

// Node stores the GCM tag before the ciphertext. JCE expects it at the end.
public final class SessionFile {
    private static final byte[] HEADER = "SHOPEE-SESSION-v1\n".getBytes(UTF_8);

    private static Cipher cipher(Settings config, byte[] iv, int mode) throws Exception {
        var key = config.required("SESSION_ENCRYPTION_KEY");
        if (!key.matches("[a-fA-F0-9]{64}"))
            throw new IllegalArgumentException("Khóa phiên phải gồm 64 ký tự hex.");
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(HexFormat.of().parseHex(key), "AES"), new GCMParameterSpec(128, iv));
        cipher.updateAAD(HEADER);
        return cipher;
    }

    public static void save(Settings config, String json) throws Exception {
        var iv = new byte[12];
        new SecureRandom().nextBytes(iv);
        var encrypted = cipher(config, iv, Cipher.ENCRYPT_MODE).doFinal(json.getBytes(UTF_8));
        int n = encrypted.length - 16;
        var bytes = ByteBuffer.allocate(HEADER.length + 12 + encrypted.length)
                .put(HEADER).put(iv).put(encrypted, n, 16).put(encrypted, 0, n).array();
        Files.createDirectories(config.data());
        var temp = Files.createTempFile(config.data(), "session-", ".tmp");
        try {
            if (Files.getFileStore(temp).supportsFileAttributeView("posix"))
                Files.setPosixFilePermissions(temp, PosixFilePermissions.fromString("rw-------"));
            Files.write(temp, bytes);
            Files.move(temp, config.session(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public static String read(Settings config) throws Exception {
        if (!Files.isRegularFile(config.session()))
            throw new IllegalStateException("Chưa có phiên Shopee. Chạy ./login.sh.");
        var in = ByteBuffer.wrap(Files.readAllBytes(config.session()));
        byte[] header = new byte[HEADER.length], iv = new byte[12], tag = new byte[16];
        if (in.remaining() <= HEADER.length + 28)
            throw new IllegalArgumentException("Tệp phiên quá ngắn.");
        in.get(header);
        if (!Arrays.equals(header, HEADER))
            throw new IllegalArgumentException("Sai định dạng phiên.");
        in.get(iv).get(tag);
        byte[] encrypted = ByteBuffer.allocate(in.remaining() + 16).put(in).put(tag).array();
        return new String(cipher(config, iv, Cipher.DECRYPT_MODE).doFinal(encrypted), UTF_8);
    }
}
