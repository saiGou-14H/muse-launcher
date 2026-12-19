package com.seekstars.muselauncher;

import org.bouncycastle.crypto.agreement.X25519Agreement;
import org.bouncycastle.crypto.digests.Blake2bDigest;
import org.bouncycastle.crypto.macs.Poly1305;
import org.bouncycastle.crypto.params.KeyParameter;
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters;
import org.bouncycastle.crypto.params.X25519PublicKeyParameters;

import java.security.SecureRandom;
import java.util.Arrays;

/** libsodium crypto_box_seal / crypto_box_easy compatible implementation. */
final class MuseSealedBox {
    private static final int[] SIGMA = {
            0x61707865, 0x3320646e, 0x79622d32, 0x6b206574
    };

    private MuseSealedBox() {}

    static byte[] seal(byte[] message, byte[] recipientPk) {
        if (recipientPk == null || recipientPk.length != 32) {
            throw new IllegalArgumentException("recipient public key must be 32 bytes");
        }
        X25519PrivateKeyParameters ephemeralSk =
                new X25519PrivateKeyParameters(new SecureRandom());
        X25519PublicKeyParameters ephemeralPk = ephemeralSk.generatePublicKey();
        X25519PublicKeyParameters recipient = new X25519PublicKeyParameters(recipientPk, 0);
        byte[] shared = new byte[32];
        X25519Agreement agreement = new X25519Agreement();
        agreement.init(ephemeralSk);
        agreement.calculateAgreement(recipient, shared, 0);

        byte[] beforenm = hsalsa20(shared, new byte[16]);
        byte[] epk = ephemeralPk.getEncoded();
        Blake2bDigest blake = new Blake2bDigest(192);
        blake.update(epk, 0, epk.length);
        blake.update(recipientPk, 0, recipientPk.length);
        byte[] nonce = new byte[24];
        blake.doFinal(nonce, 0);

        byte[] box = secretbox(beforenm, nonce, message);
        byte[] out = new byte[32 + box.length];
        System.arraycopy(epk, 0, out, 0, 32);
        System.arraycopy(box, 0, out, 32, box.length);
        return out;
    }

    static byte[] secretbox(byte[] key, byte[] nonce, byte[] message) {
        // crypto_secretbox_xsalsa20poly1305: block 0 provides the MAC key,
        // ciphertext starts at counter 1.
        byte[] subkey = hsalsa20(key, Arrays.copyOfRange(nonce, 0, 16));
        byte[] block0 = salsa20Block(subkey, nonce, 16, 0L);
        byte[] macKey = Arrays.copyOf(block0, 32);

        byte[] ciphertext = new byte[message.length];
        int offset = 0;
        long counter = 0L;
        while (offset < message.length) {
            // The first 32 bytes of block 0 are the Poly1305 key; message bytes
            // begin at offset 32 of that same block, then continue with block 1.
            byte[] block = counter == 0 ? block0 : salsa20Block(subkey, nonce, 16, counter);
            int start = counter == 0 ? 32 : 0;
            int take = Math.min(64 - start, message.length - offset);
            for (int i = 0; i < take; i++) {
                ciphertext[offset + i] = (byte) (message[offset + i] ^ block[start + i]);
            }
            offset += take;
            counter++;
        }
        Poly1305 mac = new Poly1305();
        mac.init(new KeyParameter(macKey));
        mac.update(ciphertext, 0, ciphertext.length);
        byte[] tag = new byte[16];
        mac.doFinal(tag, 0);

        byte[] out = new byte[16 + ciphertext.length];
        System.arraycopy(tag, 0, out, 0, 16);
        System.arraycopy(ciphertext, 0, out, 16, ciphertext.length);
        return out;
    }

    /** HSalsa20(key32, input16) -> 32 bytes. */
    static byte[] hsalsa20(byte[] key, byte[] input) {
        if (key == null || key.length != 32 || input == null || input.length != 16) {
            throw new IllegalArgumentException("HSalsa20 inputs must be 32 and 16 bytes");
        }
        int[] x = {
                SIGMA[0], le32(key, 0), le32(key, 4), le32(key, 8),
                le32(key, 12), SIGMA[1], le32(input, 0), le32(input, 4),
                le32(input, 8), le32(input, 12), SIGMA[2], le32(key, 16),
                le32(key, 20), le32(key, 24), le32(key, 28), SIGMA[3]
        };
        salsa20Rounds(x);
        int[] outWords = {x[0], x[5], x[10], x[15], x[6], x[7], x[8], x[9]};
        byte[] out = new byte[32];
        for (int i = 0; i < outWords.length; i++) putLe32(out, i * 4, outWords[i]);
        return out;
    }

    static byte[] salsa20Block(byte[] key, byte[] nonce, int nonceOffset, long counter) {
        int[] initial = {
                SIGMA[0], le32(key, 0), le32(key, 4), le32(key, 8),
                le32(key, 12), SIGMA[1], le32(nonce, nonceOffset), le32(nonce, nonceOffset + 4),
                (int) counter, (int) (counter >>> 32), SIGMA[2], le32(key, 16),
                le32(key, 20), le32(key, 24), le32(key, 28), SIGMA[3]
        };
        int[] x = Arrays.copyOf(initial, initial.length);
        salsa20Rounds(x);
        byte[] out = new byte[64];
        for (int i = 0; i < 16; i++) putLe32(out, i * 4, x[i] + initial[i]);
        return out;
    }

    private static void salsa20Rounds(int[] x) {
        for (int i = 0; i < 10; i++) {
            x[4] ^= rotl(x[0] + x[12], 7);
            x[8] ^= rotl(x[4] + x[0], 9);
            x[12] ^= rotl(x[8] + x[4], 13);
            x[0] ^= rotl(x[12] + x[8], 18);
            x[9] ^= rotl(x[5] + x[1], 7);
            x[13] ^= rotl(x[9] + x[5], 9);
            x[1] ^= rotl(x[13] + x[9], 13);
            x[5] ^= rotl(x[1] + x[13], 18);
            x[14] ^= rotl(x[10] + x[6], 7);
            x[2] ^= rotl(x[14] + x[10], 9);
            x[6] ^= rotl(x[2] + x[14], 13);
            x[10] ^= rotl(x[6] + x[2], 18);
            x[3] ^= rotl(x[15] + x[11], 7);
            x[7] ^= rotl(x[3] + x[15], 9);
            x[11] ^= rotl(x[7] + x[3], 13);
            x[15] ^= rotl(x[11] + x[7], 18);

            x[1] ^= rotl(x[0] + x[3], 7);
            x[2] ^= rotl(x[1] + x[0], 9);
            x[3] ^= rotl(x[2] + x[1], 13);
            x[0] ^= rotl(x[3] + x[2], 18);
            x[6] ^= rotl(x[5] + x[4], 7);
            x[7] ^= rotl(x[6] + x[5], 9);
            x[4] ^= rotl(x[7] + x[6], 13);
            x[5] ^= rotl(x[4] + x[7], 18);
            x[11] ^= rotl(x[10] + x[9], 7);
            x[8] ^= rotl(x[11] + x[10], 9);
            x[9] ^= rotl(x[8] + x[11], 13);
            x[10] ^= rotl(x[9] + x[8], 18);
            x[12] ^= rotl(x[15] + x[14], 7);
            x[13] ^= rotl(x[12] + x[15], 9);
            x[14] ^= rotl(x[13] + x[12], 13);
            x[15] ^= rotl(x[14] + x[13], 18);
        }
    }

    private static int rotl(int value, int shift) {
        return (value << shift) | (value >>> (32 - shift));
    }

    private static int le32(byte[] data, int offset) {
        return (data[offset] & 0xff)
                | ((data[offset + 1] & 0xff) << 8)
                | ((data[offset + 2] & 0xff) << 16)
                | ((data[offset + 3] & 0xff) << 24);
    }

    private static void putLe32(byte[] out, int offset, int value) {
        out[offset] = (byte) (value & 0xff);
        out[offset + 1] = (byte) ((value >>> 8) & 0xff);
        out[offset + 2] = (byte) ((value >>> 16) & 0xff);
        out[offset + 3] = (byte) ((value >>> 24) & 0xff);
    }
}
