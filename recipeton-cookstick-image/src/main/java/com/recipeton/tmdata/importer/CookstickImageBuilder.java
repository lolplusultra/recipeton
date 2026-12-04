package com.recipeton.tmdata.importer;

/*-
 * #%L
 * recipeton-cookstick-image
 * %%
 * Copyright (C) 2026 Receipton contributors
 * %%
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public
 * License along with this program.  If not, see
 * <http://www.gnu.org/licenses/gpl-3.0.html>.
 * #L%
 */

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.util.Arrays;

/**
 * Writes a SquashFS cookbook into the encrypted image format expected by a
 * TM5 Cook-Stick. This is the userspace replacement for the old cryptoloop
 * based update_images.sh workflow.
 */
public final class CookstickImageBuilder {

    static final int SECTOR_SIZE = 512;

    private CookstickImageBuilder() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 5 || !"--key-file".equals(args[0])) {
            System.err.println("Usage: CookstickImageBuilder --key-file <private-key-file> <squashfs> <base-image> <output-image>");
            System.exit(2);
        }
        Path keyFile = Path.of(args[1]);
        if (!Files.isRegularFile(keyFile) || Files.size(keyFile) > 1024) throw new IllegalArgumentException("Invalid private key file");
        build(fromHexString(Files.readString(keyFile).replaceAll("\\s", "")), Path.of(args[2]), Path.of(args[3]), Path.of(args[4]));
    }

    static void build(byte[] key, Path squashfs, Path baseImage, Path outputImage)
            throws IOException, GeneralSecurityException {
        validateKey(key);

        Path squashfsPath = squashfs.toAbsolutePath().normalize();
        Path baseImagePath = baseImage.toAbsolutePath().normalize();
        Path outputImagePath = outputImage.toAbsolutePath().normalize();
        if (outputImagePath.equals(squashfsPath) || outputImagePath.equals(baseImagePath)) {
            throw new IllegalArgumentException("Output image must be different from both input files");
        }

        long squashfsLength = Files.size(squashfsPath);
        if (squashfsLength == 0 || squashfsLength % SECTOR_SIZE != 0) {
            throw new IllegalArgumentException("SquashFS size must be a non-zero multiple of " + SECTOR_SIZE
                    + " bytes, got " + squashfsLength);
        }
        long sectorCount = squashfsLength / SECTOR_SIZE;
        if (sectorCount > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("SquashFS contains too many sectors: " + sectorCount);
        }

        Path parent = outputImagePath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.copy(baseImagePath, outputImagePath, StandardCopyOption.REPLACE_EXISTING);

        SecretKeySpec secretKey = new SecretKeySpec(Arrays.copyOf(key, key.length), "AES");
        byte[] plaintext = new byte[SECTOR_SIZE];
        try (RandomAccessFile input = new RandomAccessFile(squashfsPath.toFile(), "r");
             RandomAccessFile output = new RandomAccessFile(outputImagePath.toFile(), "rw")) {
            if (output.length() < squashfsLength) {
                output.setLength(squashfsLength);
            }

            Cipher encryptCipher = Cipher.getInstance("AES/CBC/NoPadding");
            for (int sectorId = 0; sectorId < sectorCount; sectorId++) {
                input.readFully(plaintext);
                output.write(transformSector(Cipher.ENCRYPT_MODE, sectorId, plaintext, secretKey, encryptCipher));
            }
            output.getFD().sync();

            verifyWrittenSectors(input, output, secretKey, (int) sectorCount);
        }

        System.out.printf("Built and verified %s (%d bytes, %d encrypted sectors)%n",
                outputImagePath, Files.size(outputImagePath), sectorCount);
    }

    static void decrypt(byte[] key, Path image, Path outputSquashfs)
            throws IOException, GeneralSecurityException {
        validateKey(key);

        Path imagePath = image.toAbsolutePath().normalize();
        Path outputPath = outputSquashfs.toAbsolutePath().normalize();
        if (outputPath.equals(imagePath)) {
            throw new IllegalArgumentException("Decrypted output must be different from the input image");
        }

        long sectorCount = Files.size(imagePath) / SECTOR_SIZE;
        if (sectorCount == 0 || sectorCount > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Image must contain between 1 and "
                    + Integer.MAX_VALUE + " complete sectors");
        }

        Path parent = outputPath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        SecretKeySpec secretKey = new SecretKeySpec(Arrays.copyOf(key, key.length), "AES");
        Cipher decryptCipher = Cipher.getInstance("AES/CBC/NoPadding");
        byte[] encrypted = new byte[SECTOR_SIZE];
        try (RandomAccessFile input = new RandomAccessFile(imagePath.toFile(), "r");
             RandomAccessFile output = new RandomAccessFile(outputPath.toFile(), "rw")) {
            output.setLength(0);
            for (int sectorId = 0; sectorId < sectorCount; sectorId++) {
                input.readFully(encrypted);
                output.write(transformSector(Cipher.DECRYPT_MODE, sectorId, encrypted,
                        secretKey, decryptCipher));
            }
            output.getFD().sync();
        }

        System.out.printf("Decrypted %s to %s (%d sectors)%n", imagePath, outputPath, sectorCount);
    }

    static byte[] encryptSector(int sectorId, byte[] plaintext, SecretKeySpec key)
            throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
        return transformSector(Cipher.ENCRYPT_MODE, sectorId, plaintext, key, cipher);
    }

    private static byte[] transformSector(int cipherMode, int sectorId, byte[] bytes,
                                          SecretKeySpec key, Cipher cipher)
            throws GeneralSecurityException {
        if (bytes.length != SECTOR_SIZE) {
            throw new IllegalArgumentException("A sector must contain exactly " + SECTOR_SIZE + " bytes");
        }

        byte[] iv = new byte[16];
        ByteBuffer.wrap(iv).order(ByteOrder.LITTLE_ENDIAN).putInt(sectorId);

        cipher.init(cipherMode, key, new IvParameterSpec(iv));
        return cipher.doFinal(bytes);
    }

    private static void verifyWrittenSectors(RandomAccessFile input, RandomAccessFile output,
                                             SecretKeySpec key, int sectorCount)
            throws IOException, GeneralSecurityException {
        input.seek(0);
        output.seek(0);

        Cipher decryptCipher = Cipher.getInstance("AES/CBC/NoPadding");
        byte[] expected = new byte[SECTOR_SIZE];
        byte[] encrypted = new byte[SECTOR_SIZE];
        for (int sectorId = 0; sectorId < sectorCount; sectorId++) {
            input.readFully(expected);
            output.readFully(encrypted);
            byte[] actual = transformSector(Cipher.DECRYPT_MODE, sectorId, encrypted, key, decryptCipher);
            if (!Arrays.equals(expected, actual)) {
                throw new IOException("Encrypted image verification failed at sector " + sectorId);
            }
        }
    }

    static byte[] fromHexString(String value) {
        if (value == null || value.length() % 2 != 0) {
            throw new IllegalArgumentException("Key must contain an even number of hexadecimal characters");
        }

        byte[] bytes = new byte[value.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            int high = Character.digit(value.charAt(i * 2), 16);
            int low = Character.digit(value.charAt(i * 2 + 1), 16);
            if (high < 0 || low < 0) {
                throw new IllegalArgumentException("Key contains a non-hexadecimal character");
            }
            bytes[i] = (byte) ((high << 4) | low);
        }
        validateKey(bytes);
        return bytes;
    }

    private static void validateKey(byte[] key) {
        if (key == null || (key.length != 16 && key.length != 24 && key.length != 32)) {
            throw new IllegalArgumentException("AES key must contain 16, 24, or 32 bytes");
        }
    }
}
