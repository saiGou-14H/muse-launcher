package com.seekstars.muselauncher;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Muse 原生密码信封 `#PWD_BROWSER:5:<ts>:<base64>`。 */
final class MusePasswordSeal {
    private static final String PREFIX = "#PWD_BROWSER:5:";

    private MusePasswordSeal() {}

    static String seal(String password, int keyId, byte[] publicKey) throws Exception {
        if (password == null || password.isEmpty()) throw new IllegalArgumentException("密码为空");
        if (publicKey == null || publicKey.length != 32) throw new IllegalArgumentException("公钥长度错误");
        if (keyId < 0 || keyId > 255) throw new IllegalArgumentException("key_id 越界");

        byte[] aesKey = new byte[32];
        new SecureRandom().nextBytes(aesKey);
        long stamp = System.currentTimeMillis() / 1000L;
        byte[] aad = Long.toString(stamp).getBytes(StandardCharsets.UTF_8);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(aesKey, "AES"),
                new GCMParameterSpec(128, new byte[12]));
        cipher.updateAAD(aad);
        byte[] c = cipher.doFinal(password.getBytes(StandardCharsets.UTF_8));
        byte[] tag = new byte[16];
        byte[] ciphertext = new byte[c.length - 16];
        System.arraycopy(c, c.length - 16, tag, 0, 16);
        System.arraycopy(c, 0, ciphertext, 0, ciphertext.length);

        byte[] sealedKey = MuseSealedBox.seal(aesKey, publicKey);
        ByteArrayOutputStream envelope = new ByteArrayOutputStream();
        envelope.write(1);
        envelope.write(keyId);
        envelope.write(sealedKey.length & 0xff);
        envelope.write((sealedKey.length >>> 8) & 0xff);
        envelope.write(sealedKey);
        envelope.write(tag);
        envelope.write(ciphertext);
        String encoded = Base64.getEncoder().encodeToString(envelope.toByteArray());
        return PREFIX + stamp + ":" + encoded;
    }

    static byte[] parsePublicKey(String raw) {
        String value = raw == null ? "" : raw.trim();
        byte[] decoded = null;
        if (value.length() == 64) {
            try {
                decoded = hex(value);
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (decoded == null) {
            try {
                decoded = Base64.getDecoder().decode(value);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("password_encryption.public_key 非法");
            }
        }
        if (decoded.length != 32) {
            throw new IllegalArgumentException("password_encryption.public_key 长度错误");
        }
        return decoded;
    }

    private static byte[] hex(String value) {
        byte[] out = new byte[value.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(value.charAt(i * 2), 16);
            int lo = Character.digit(value.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) throw new IllegalArgumentException("hex");
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }
}
