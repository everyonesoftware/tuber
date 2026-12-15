package com.everyonesoftware.yourtube;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** One authenticated snapshot; only the last published file is ever read. */
final class TvAccountStore {
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final byte VERSION = 1;
    private static final int IV_BYTES = 12;
    private static final int TAG_BYTES = 16;
    private static final int MAX_PLAINTEXT_BYTES = 512 * 1024;
    static final String KEY_SUFFIX = ".directory.v1";
    private final String alias;
    private final Path file;
    private final Path temporary;

    TvAccountStore(File root, String aliasPrefix) {
        this(root, aliasPrefix, "accounts.enc");
    }

    TvAccountStore(File root, String aliasPrefix, String name) {
        alias = aliasPrefix + KEY_SUFFIX;
        file = root.toPath().resolve(name);
        temporary = file.resolveSibling(name + ".new");
    }

    void erase() throws IOException {
        Files.deleteIfExists(temporary);
        Files.deleteIfExists(file);
    }

    byte[] load() throws IOException, GeneralSecurityException {
        var stream = openIfPresent();
        if (stream == null) return null;
        try (var input = new DataInputStream(stream)) {
            if (input.readByte() != VERSION) throw new IOException();
            byte[] iv = new byte[IV_BYTES];
            input.readFully(iv);
            int size = input.readInt();
            if (size <= TAG_BYTES || size > MAX_PLAINTEXT_BYTES + TAG_BYTES) throw new IOException();
            byte[] ciphertext = new byte[size];
            input.readFully(ciphertext);
            if (input.read() != -1) throw new IOException();
            SecretKey key = (SecretKey) keyStore().getKey(alias, null);
            if (key == null) throw new GeneralSecurityException();
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BYTES * Byte.SIZE, iv));
            cipher.updateAAD(new byte[]{VERSION});
            return cipher.doFinal(ciphertext);
        }
    }

    void save(byte[] plaintext) throws IOException, GeneralSecurityException {
        if (plaintext.length > MAX_PLAINTEXT_BYTES) throw new IOException();
        Files.createDirectories(file.getParent());
        // Discard an unpublished stage left by process death; never fall back to it on reads.
        Files.deleteIfExists(temporary);
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, writeKey());
        cipher.updateAAD(new byte[]{VERSION});
        byte[] iv = cipher.getIV();
        if (iv == null || iv.length != IV_BYTES) throw new GeneralSecurityException();
        byte[] ciphertext = cipher.doFinal(plaintext);
        var output = ByteBuffer.allocate(1 + IV_BYTES + Integer.BYTES + ciphertext.length)
                .put(VERSION).put(iv).putInt(ciphertext.length).put(ciphertext);
        output.flip();
        try {
            try (var channel = FileChannel.open(temporary, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                while (output.hasRemaining()) channel.write(output);
                channel.force(true);
            }
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            syncDirectory(file.getParent());
            // The directory itself may have been created for the first snapshot.
            syncDirectory(file.getParent().getParent());
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private java.io.InputStream openIfPresent() throws IOException {
        try { return Files.newInputStream(file); }
        catch (NoSuchFileException absent) { return null; }
    }

    private SecretKey writeKey() throws IOException, GeneralSecurityException {
        SecretKey existing = (SecretKey) keyStore().getKey(alias, null);
        if (existing != null) return existing;
        if (Files.exists(file)) throw new GeneralSecurityException();
        // Directory-scoped, not grant-scoped. Even the empty signed-out snapshot uses this key.
        var generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        generator.init(new KeyGenParameterSpec.Builder(alias,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build());
        return generator.generateKey();
    }

    static KeyStore keyStore() throws IOException, GeneralSecurityException {
        var keys = KeyStore.getInstance(KEYSTORE);
        keys.load(null);
        return keys;
    }

    static void syncDirectory(Path path) throws IOException {
        try {
            var descriptor = Os.open(path.toString(), OsConstants.O_RDONLY, 0);
            try {
                if (!OsConstants.S_ISDIR(Os.fstat(descriptor).st_mode)) throw new IOException();
                Os.fsync(descriptor);
            }
            finally { Os.close(descriptor); }
        } catch (ErrnoException failure) { throw new IOException(); }
    }
}
