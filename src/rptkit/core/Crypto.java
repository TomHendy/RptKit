package rptkit.core;

import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/**
 * The block cipher of .rpt streams: AES-128 with each 4-byte word of the key, the input block and the output
 * block byte-reversed ("rev32"), run in CFB mode with 128-bit segments. The keystream for block 0 is E(IV) and
 * for block j it is E(ciphertext block j-1); the last partial block is truncated, no padding.
 *
 * Two fixed product keys exist: {@link #MAIN} for Contents, the other salted streams, CHART and PromptManager,
 * and {@link #QE} for QESession. (Keys: ref Decryption/ContentDecryptor.cs and QeSessionDecryptor.cs; both
 * verified on every such stream of the 68-file corpus, which all inflate with a valid Adler-32.)
 */
public final class Crypto {
	public static final byte[] MAIN = hex("11DD1896BD4A15CDBFF2543503E6760F");
	public static final byte[] QE = hex("2ABCDF1FD6F8AC6C0A500C652047BADC");
	private static final SecureRandom RANDOM = new SecureRandom();

	private final Cipher ecb;

	public Crypto(byte[] key) {
		try {
			ecb = Cipher.getInstance("AES/ECB/NoPadding");
			ecb.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(rev32(key), "AES"));
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}

	/** The block function: rev32(AES_k'(rev32(x))). */
	public byte[] block(byte[] x) {
		try {
			return rev32(ecb.doFinal(rev32(x)));
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}

	public byte[] decrypt(byte[] iv, byte[] ct, int off, int len) {
		byte[] out = new byte[len];
		byte[] fb = iv.clone();
		for (int p = 0; p < len; p += 16) {
			byte[] ks = block(fb);
			int n = Math.min(16, len - p);
			for (int i = 0; i < n; i++) out[p + i] = (byte) (ct[off + p + i] ^ ks[i]);
			if (n == 16) System.arraycopy(ct, off + p, fb, 0, 16);
		}
		return out;
	}

	public byte[] decrypt(byte[] iv, byte[] ct) { return decrypt(iv, ct, 0, ct.length); }

	public byte[] encrypt(byte[] iv, byte[] pt) {
		byte[] out = new byte[pt.length];
		byte[] fb = iv.clone();
		for (int p = 0; p < pt.length; p += 16) {
			byte[] ks = block(fb);
			int n = Math.min(16, pt.length - p);
			for (int i = 0; i < n; i++) out[p + i] = (byte) (pt[p + i] ^ ks[i]);
			if (n == 16) System.arraycopy(out, p, fb, 0, 16);
		}
		return out;
	}

	static byte[] rev32(byte[] b) {
		byte[] r = b.clone();
		for (int i = 0; i + 3 < r.length; i += 4) {
			r[i] = b[i + 3]; r[i + 1] = b[i + 2]; r[i + 2] = b[i + 1]; r[i + 3] = b[i];
		}
		return r;
	}

	public static byte[] randomIv() {
		byte[] iv = new byte[16];
		synchronized (RANDOM) { RANDOM.nextBytes(iv); }
		return iv;
	}

	public static byte[] hex(String s) {
		byte[] b = new byte[s.length() / 2];
		for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
		return b;
	}

	public static String hex(byte[] b) { return hex(b, 0, b.length); }

	public static String hex(byte[] b, int off, int len) {
		StringBuilder sb = new StringBuilder(len * 2);
		for (int i = 0; i < len; i++) {
			int v = b[off + i] & 0xff;
			sb.append(Character.forDigit(v >>> 4, 16)).append(Character.forDigit(v & 15, 16));
		}
		return sb.toString();
	}
}
