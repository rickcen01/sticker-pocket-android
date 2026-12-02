// SPDX-License-Identifier: GPL-3.0-or-later OR Apache-2.0
// Adapted from libadb-android's encoder for Sticker Pocket's pairing client.
package com.stickerpocket.pairing;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.Base64;

/** Serializes our generated public RSA key in Android's pairing record format. */
final class AndroidPubkey {
    private static final int RSA_BYTES = 256;
    private AndroidPubkey() {}

    static byte[] encodeWithName(RSAPublicKey key, String deviceName) throws InvalidKeyException {
        BigInteger modulus = key.getModulus();
        if (modulus.bitLength() != RSA_BYTES * 8) throw new InvalidKeyException("Invalid pairing key size");
        BigInteger word = BigInteger.ONE.shiftLeft(32);
        BigInteger inverse = word.subtract(modulus.modInverse(word));
        BigInteger squared = BigInteger.ONE.shiftLeft(RSA_BYTES * 16).mod(modulus);
        ByteBuffer record = ByteBuffer.allocate(3 * Integer.BYTES + 2 * RSA_BYTES)
                .order(ByteOrder.LITTLE_ENDIAN);
        record.putInt(RSA_BYTES / Integer.BYTES).putInt(inverse.intValue());
        putLittleEndianInteger(record, modulus);
        putLittleEndianInteger(record, squared);
        record.putInt(key.getPublicExponent().intValue());
        byte[] encoded = Base64.getEncoder().encode(record.array());
        byte[] label = (" " + deviceName + "\0").getBytes(StandardCharsets.UTF_8);
        byte[] result = Arrays.copyOf(encoded, encoded.length + label.length);
        System.arraycopy(label, 0, result, encoded.length, label.length);
        return result;
    }

    private static void putLittleEndianInteger(ByteBuffer record, BigInteger number) {
        byte[] bytes = number.toByteArray();
        for (int index = 0; index < RSA_BYTES; index++) {
            int source = bytes.length - 1 - index;
            record.put(source >= 0 ? bytes[source] : 0);
        }
    }
}
