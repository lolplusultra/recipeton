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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CookstickImageBuilderTest {

    private static final byte[] KEY = CookstickImageBuilder.fromHexString(
            "00112233445566778899aabbccddeeff");

    @TempDir
    Path temporaryDirectory;

    @Test
    void cliReadsSyntheticKeyFromFileInsteadOfProcessArguments() throws Exception {
        Path key = temporaryDirectory.resolve("synthetic.hex");
        Path source = temporaryDirectory.resolve("source.squashfs");
        Path base = temporaryDirectory.resolve("base.iso");
        Path output = temporaryDirectory.resolve("output.iso");
        Files.writeString(key, "00112233445566778899aabbccddeeff\n");
        Files.write(source, new byte[CookstickImageBuilder.SECTOR_SIZE]);
        Files.write(base, new byte[CookstickImageBuilder.SECTOR_SIZE * 2]);
        CookstickImageBuilder.main(new String[]{"--key-file", key.toString(), source.toString(), base.toString(), output.toString()});
        assertEquals(CookstickImageBuilder.SECTOR_SIZE * 2, Files.size(output));
        assertArrayEquals(Files.readAllBytes(source), decryptSectors(Arrays.copyOf(Files.readAllBytes(output), CookstickImageBuilder.SECTOR_SIZE)));
    }

    @Test
    void encryptsCookbookSectorsAndKeepsBaseImageTail() throws Exception {
        byte[] squashfs = new byte[CookstickImageBuilder.SECTOR_SIZE * 2];
        for (int i = 0; i < squashfs.length; i++) {
            squashfs[i] = (byte) (i * 31);
        }
        byte[] baseImage = new byte[CookstickImageBuilder.SECTOR_SIZE * 3];
        Arrays.fill(baseImage, (byte) 0x5a);

        Path squashfsPath = temporaryDirectory.resolve("recipes.squashfs");
        Path baseImagePath = temporaryDirectory.resolve("empty.iso");
        Path outputImagePath = temporaryDirectory.resolve("book.iso");
        Files.write(squashfsPath, squashfs);
        Files.write(baseImagePath, baseImage);

        CookstickImageBuilder.build(KEY, squashfsPath, baseImagePath, outputImagePath);

        byte[] output = Files.readAllBytes(outputImagePath);
        assertEquals(baseImage.length, output.length);
        assertArrayEquals(squashfs, decryptSectors(Arrays.copyOf(output, squashfs.length)));
        assertArrayEquals(
                Arrays.copyOfRange(baseImage, squashfs.length, baseImage.length),
                Arrays.copyOfRange(output, squashfs.length, output.length));
    }

    @Test
    void rejectsPartialSectors() throws Exception {
        Path squashfsPath = temporaryDirectory.resolve("partial.squashfs");
        Path baseImagePath = temporaryDirectory.resolve("empty.iso");
        Path outputImagePath = temporaryDirectory.resolve("book.iso");
        Files.write(squashfsPath, new byte[CookstickImageBuilder.SECTOR_SIZE + 1]);
        Files.write(baseImagePath, new byte[CookstickImageBuilder.SECTOR_SIZE * 2]);

        assertThrows(IllegalArgumentException.class,
                () -> CookstickImageBuilder.build(KEY, squashfsPath, baseImagePath, outputImagePath));
    }

    @Test
    void decryptsCompleteSectorsAndIgnoresPartialTail() throws Exception {
        byte[] plaintext = new byte[CookstickImageBuilder.SECTOR_SIZE * 2];
        for (int i = 0; i < plaintext.length; i++) {
            plaintext[i] = (byte) (i * 17);
        }
        byte[] encrypted = encryptSectors(plaintext);
        byte[] image = Arrays.copyOf(encrypted, encrypted.length + 37);
        Arrays.fill(image, encrypted.length, image.length, (byte) 0x5a);

        Path imagePath = temporaryDirectory.resolve("book.iso");
        Path outputPath = temporaryDirectory.resolve("book.squashfs");
        Files.write(imagePath, image);

        CookstickImageBuilder.decrypt(KEY, imagePath, outputPath);

        assertArrayEquals(plaintext, Files.readAllBytes(outputPath));
    }

    private byte[] decryptSectors(byte[] encrypted) throws Exception {
        byte[] result = new byte[encrypted.length];
        SecretKeySpec key = new SecretKeySpec(KEY, "AES");
        Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");

        for (int sectorId = 0; sectorId < encrypted.length / CookstickImageBuilder.SECTOR_SIZE; sectorId++) {
            byte[] iv = new byte[16];
            ByteBuffer.wrap(iv).order(ByteOrder.LITTLE_ENDIAN).putInt(sectorId);
            cipher.init(Cipher.DECRYPT_MODE, key, new IvParameterSpec(iv));
            int offset = sectorId * CookstickImageBuilder.SECTOR_SIZE;
            byte[] decrypted = cipher.doFinal(
                    encrypted, offset, CookstickImageBuilder.SECTOR_SIZE);
            System.arraycopy(decrypted, 0, result, offset, decrypted.length);
        }
        return result;
    }

    private byte[] encryptSectors(byte[] plaintext) throws Exception {
        byte[] result = new byte[plaintext.length];
        SecretKeySpec key = new SecretKeySpec(KEY, "AES");
        for (int sectorId = 0; sectorId < plaintext.length / CookstickImageBuilder.SECTOR_SIZE; sectorId++) {
            int offset = sectorId * CookstickImageBuilder.SECTOR_SIZE;
            byte[] encrypted = CookstickImageBuilder.encryptSector(
                    sectorId,
                    Arrays.copyOfRange(plaintext, offset, offset + CookstickImageBuilder.SECTOR_SIZE),
                    key);
            System.arraycopy(encrypted, 0, result, offset, encrypted.length);
        }
        return result;
    }
}
