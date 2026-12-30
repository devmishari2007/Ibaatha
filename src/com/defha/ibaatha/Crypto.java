package com.defha.ibaatha;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Session encryption for app-to-app transfer: ECDH P-256 + AES-256-GCM.
 * The pairing code binds the handshake via HMAC so a LAN man-in-the-middle
 * without the code cannot substitute keys unnoticed.
 */
public final class Crypto {
    private Crypto() {}

    private static final SecureRandom RNG = new SecureRandom();

    public static final class Session {
        public KeyPair keyPair;
        public byte[] publicKeyBytes;
        private byte[] aesKey;

        public boolean ready() { return aesKey != null; }

        public byte[] encrypt(byte[] plain) throws Exception {
            byte[] nonce = new byte[12];
            RNG.nextBytes(nonce);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(aesKey, "AES"),
                    new GCMParameterSpec(128, nonce));
            byte[] ct = c.doFinal(plain);
            byte[] out = new byte[nonce.length + ct.length];
            System.arraycopy(nonce, 0, out, 0, nonce.length);
            System.arraycopy(ct, 0, out, nonce.length, ct.length);
            return out;
        }

        public byte[] decrypt(byte[] data) throws Exception {
            byte[] nonce = new byte[12];
            System.arraycopy(data, 0, nonce, 0, 12);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(aesKey, "AES"),
                    new GCMParameterSpec(128, nonce));
            return c.doFinal(data, 12, data.length - 12);
        }
    }

    /** Returns null when EC is unavailable on this device (caller falls back, labelled). */
    public static Session newSession() {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec("secp256r1"), RNG);
            Session s = new Session();
            s.keyPair = g.generateKeyPair();
            s.publicKeyBytes = s.keyPair.getPublic().getEncoded();
            return s;
        } catch (Exception e) {
            return null;
        }
    }

    /** Derive the AES key from the peer public key. Both sides feed pubkeys in sender,receiver order. */
    public static boolean derive(Session s, byte[] peerPublic, byte[] senderPub, byte[] receiverPub) {
        try {
            PublicKey peer = KeyFactory.getInstance("EC")
                    .generatePublic(new X509EncodedKeySpec(peerPublic));
            KeyAgreement ka = KeyAgreement.getInstance("ECDH");
            ka.init(s.keyPair.getPrivate());
            ka.doPhase(peer, true);
            byte[] shared = ka.generateSecret();
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(shared);
            md.update(senderPub);
            md.update(receiverPub);
            md.update("ibaatha-v1".getBytes(StandardCharsets.UTF_8));
            s.aesKey = md.digest();
            return true;
        } catch (Exception e) {
            s.aesKey = null;
            return false;
        }
    }

    public static byte[] hmac(String code, byte[]... parts) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(("ibaatha-code:" + code).getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            for (byte[] p : parts) if (p != null) mac.update(p);
            return mac.doFinal();
        } catch (Exception e) {
            return new byte[0];
        }
    }

    public static boolean hmacEquals(byte[] a, byte[] b) {
        if (a == null || b == null || a.length != b.length) return false;
        int diff = 0;
        for (int i = 0; i < a.length; i++) diff |= a[i] ^ b[i];
        return diff == 0;
    }

    public static String sha256Hex(byte[] data) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) { return ""; }
    }
}
