package com.example.updatepack.util;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Hash helpers shared by the download and comparison code. */
public final class Hashing {
    private Hashing() {}

    /**
     * Hashes a file with SHA-512, streaming so a large jar never sits in memory.
     *
     * @return lower case hex digest
     */
    public static String sha512(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            return sha512(in);
        }
    }

    /**
     * Hashes a stream with SHA-512. The stream is read to its end but <em>not</em> closed, so the
     * caller keeps control of a ZIP entry stream.
     *
     * @return lower case hex digest
     */
    public static String sha512(InputStream in) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-512");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-512 is required by the JVM spec but is missing", e);
        }

        DigestInputStream digesting = new DigestInputStream(in, digest);
        byte[] buffer = new byte[16 * 1024];
        while (digesting.read(buffer) != -1) {
            // the digest is updated as a side effect of reading
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
