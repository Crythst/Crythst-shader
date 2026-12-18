package io.mikaple.crythst.shader.cache;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Small SHA-256 helper used for content-addressed cache keys. */
public final class HashUtil {
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private HashUtil() {
    }

    /** SHA-256 of a single UTF-8 string, lower-case hex. */
    public static String sha256Hex(String text) {
        return sha256Hex(text == null ? new byte[0] : text.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * SHA-256 over an ordered list of byte arrays with unambiguous framing:
     * every part is prefixed with its 4-byte big-endian length (a {@code null}
     * part is encoded as length {@code -1} with no payload).
     */
    public static String sha256Hex(byte[]... parts) {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 not available", impossible);
        }
        if (parts != null) {
            for (byte[] part : parts) {
                int length = part == null ? -1 : part.length;
                digest.update((byte) (length >>> 24));
                digest.update((byte) (length >>> 16));
                digest.update((byte) (length >>> 8));
                digest.update((byte) length);
                if (part != null && part.length > 0) {
                    digest.update(part);
                }
            }
        }
        return hex(digest.digest());
    }

    public static String hex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 0xff;
            out[i * 2] = HEX[value >>> 4];
            out[i * 2 + 1] = HEX[value & 0x0f];
        }
        return new String(out);
    }

    /** True when {@code key} is a non-empty lower-case hex string. */
    public static boolean isValidCacheKey(String key) {
        if (key == null || key.isEmpty()) {
            return false;
        }
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
                return false;
            }
        }
        return true;
    }
}
