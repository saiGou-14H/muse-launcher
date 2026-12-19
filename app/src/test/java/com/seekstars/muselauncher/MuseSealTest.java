package com.seekstars.muselauncher;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 验证 App 内置协议登录所需的 libsodium 兼容信封与密码加密。 */
public class MuseSealTest {

    private static final String X25519_PUBLIC_HEX =
            "8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a";

    @Test
    public void parsePublicKeySupportsHexAndBase64() {
        byte[] hex = MusePasswordSeal.parsePublicKey(X25519_PUBLIC_HEX);
        assertEquals(32, hex.length);
        byte[] base64 = MusePasswordSeal.parsePublicKey(java.util.Base64.getEncoder().encodeToString(hex));
        assertArrayEquals(hex, base64);
    }

    @Test
    public void sealedBoxHasEphemeralKeyTagAndCiphertext() {
        byte[] publicKey = MusePasswordSeal.parsePublicKey(X25519_PUBLIC_HEX);
        byte[] box = MuseSealedBox.seal(new byte[32], publicKey);
        assertEquals(80, box.length);
    }

    @Test
    public void passwordEnvelopePrefixAndStructure() throws Exception {
        byte[] publicKey = MusePasswordSeal.parsePublicKey(X25519_PUBLIC_HEX);
        String envelope = MusePasswordSeal.seal("test-password", 7, publicKey);
        assertTrue(envelope.startsWith("#PWD_BROWSER:5:"));
        String[] parts = envelope.split(":", 4);
        assertEquals(4, parts.length);
        assertEquals("#PWD_BROWSER", parts[0]);
        assertEquals("5", parts[1]);
        assertTrue(Long.parseLong(parts[2]) > 0);
        byte[] raw = java.util.Base64.getDecoder().decode(parts[3]);
        assertEquals(1, raw[0]);
        assertEquals(7, raw[1]);
        int sealedLength = (raw[2] & 0xff) | ((raw[3] & 0xff) << 8);
        assertTrue(sealedLength >= 48);
        assertTrue(raw.length > 4 + sealedLength + 16);
    }
}
