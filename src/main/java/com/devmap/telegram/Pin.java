package com.devmap.telegram;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** FR-191: the remote PIN is kept only as "pbkdf2$iterations$salt$hash" (PBKDF2-HMAC-SHA256, 16-byte random salt). */
public final class Pin {

  private static final int ITERATIONS = 120_000;
  private static final SecureRandom RANDOM = new SecureRandom();

  private Pin() {
  }

  public static void check(String pin, String again) {
    if (pin == null || !pin.matches("\\d{6,8}")) {
      throw new IllegalArgumentException("PIN gồm 6–8 chữ số");
    }
    if (!pin.equals(again)) {
      throw new IllegalArgumentException("Hai lần nhập PIN không khớp");
    }
  }

  public static String hash(String pin) {
    byte[] salt = new byte[16];
    RANDOM.nextBytes(salt);
    return "pbkdf2$" + ITERATIONS + "$" + Base64.getEncoder().encodeToString(salt) + "$"
        + Base64.getEncoder().encodeToString(derive(pin, salt, ITERATIONS));
  }

  public static boolean matches(String pin, String stored) {
    if (pin == null || stored == null) {
      return false;
    }
    String[] p = stored.split("\\$");
    if (p.length != 4 || !p[0].equals("pbkdf2")) {
      return false;
    }
    byte[] want = Base64.getDecoder().decode(p[3]);
    return MessageDigest.isEqual(want, derive(pin, Base64.getDecoder().decode(p[2]), Integer.parseInt(p[1])));
  }

  /** A fresh 6-digit pairing code (FR-199), from a secure random source. */
  public static String code() {
    return String.format("%06d", RANDOM.nextInt(1_000_000));
  }

  private static byte[] derive(String pin, byte[] salt, int iterations) {
    try {
      PBEKeySpec spec = new PBEKeySpec(pin.toCharArray(), salt, iterations, 256);
      return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
