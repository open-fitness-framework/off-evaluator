package org.openfitnessframework.off.evaluator.evaluate;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.MessageDigestSpi;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.PublicKey;
import java.security.Security;
import java.security.Signature;
import java.security.SignatureException;
import java.security.SignatureSpi;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.openfitnessframework.off.core.canon.Digests;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.OffJson;

/**
 * Counts the work off-core's evaluation does per report (PROJ-17, AC-1), without a hook in the
 * product: while it is open, a cryptography provider counts what is hashed and verified and passes
 * it on to the JDK. For each report off-core hashes the resolved bytes (resolve), checks the
 * signature over the signing input (verify) and hashes the JCS form of the parsed payload (parse).
 * Hashing counts only when called from off-core's evaluation, so matching supplied files and
 * upstream resolution are not part of it.
 */
public final class PreparationCounter implements AutoCloseable {

  private static final String NAME = "PreparationCounter";
  private static final String EVALUATION = "org.openfitnessframework.off.core.eval.";
  private static final String P1363 = "SHA256withECDSAinP1363Format";

  private final Map<String, Integer> hashed = new ConcurrentHashMap<>();
  private final Map<String, Integer> verified = new ConcurrentHashMap<>();

  /** How often one report was resolved, verified and parsed. */
  public record Work(int resolved, int verified, int parsed) {}

  /** Starts counting, for the whole JVM, until {@link #close()}. */
  public PreparationCounter() {
    Provider sun = provider(() -> MessageDigest.getInstance("SHA-256").getProvider());
    Provider ec = provider(() -> Signature.getInstance(P1363).getProvider());
    if (Security.insertProviderAt(new CountingProvider(sun, ec), 1) != 1) {
      throw new IllegalStateException("another counter is open");
    }
  }

  /**
   * The work done for a report since the counter was opened. Two reports with the same payload
   * share the {@code parsed} count.
   *
   * @param jws the report's bytes
   * @return the counts
   */
  public Work work(byte[] jws) {
    String text = new String(jws, StandardCharsets.US_ASCII);
    int second = text.lastIndexOf('.');
    byte[] payload = Base64.getUrlDecoder().decode(text.substring(text.indexOf('.') + 1, second));
    ByteArrayOutputStream signed = new ByteArrayOutputStream();
    signed.write(jws, 0, second);
    signed.writeBytes(Base64.getUrlDecoder().decode(text.substring(second + 1)));
    return new Work(
        hashed.getOrDefault(key(jws), 0),
        verified.getOrDefault(key(signed.toByteArray()), 0),
        hashed.getOrDefault(key(Jcs.write(OffJson.parse(payload).value()).value()), 0));
  }

  @Override
  public void close() {
    Security.removeProvider(NAME);
  }

  private static String key(byte[] bytes) {
    // not called from off-core's evaluation, so it does not count itself
    return Digests.sha256(bytes).value();
  }

  private interface Lookup {
    Provider get() throws NoSuchAlgorithmException;
  }

  private static Provider provider(Lookup lookup) {
    try {
      return lookup.get();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static boolean inEvaluation() {
    return StackWalker.getInstance()
        .walk(frames -> frames.anyMatch(f -> f.getClassName().startsWith(EVALUATION)));
  }

  private final class CountingProvider extends Provider {
    private static final long serialVersionUID = 1L;

    CountingProvider(Provider sun, Provider ec) {
      super(NAME, "1", "counts report preparation in tests");
      putService(service("MessageDigest", "SHA-256", () -> new CountingDigest(sun)));
      putService(service("Signature", P1363, () -> new CountingSignature(ec)));
    }

    private Service service(String type, String algorithm, Supplier<Object> spi) {
      return new Service(this, type, algorithm, spi.getClass().getName(), List.of(), Map.of()) {
        @Override
        public Object newInstance(Object parameter) {
          return spi.get();
        }

        @Override
        public boolean supportsParameter(Object parameter) {
          return true;
        }
      };
    }
  }

  private final class CountingDigest extends MessageDigestSpi {
    private final MessageDigest digest;

    CountingDigest(Provider provider) {
      try {
        digest = MessageDigest.getInstance("SHA-256", provider);
      } catch (NoSuchAlgorithmException e) {
        throw new IllegalStateException(e);
      }
    }

    @Override
    protected int engineGetDigestLength() {
      return digest.getDigestLength();
    }

    @Override
    protected void engineUpdate(byte input) {
      digest.update(input);
    }

    @Override
    protected void engineUpdate(byte[] input, int offset, int len) {
      digest.update(input, offset, len);
    }

    @Override
    protected byte[] engineDigest() {
      byte[] value = digest.digest();
      if (inEvaluation()) {
        hashed.merge(HexFormat.of().formatHex(value), 1, Integer::sum);
      }
      return value;
    }

    @Override
    protected void engineReset() {
      digest.reset();
    }
  }

  private final class CountingSignature extends SignatureSpi {
    private final Signature signature;
    private final ByteArrayOutputStream message = new ByteArrayOutputStream();

    CountingSignature(Provider provider) {
      try {
        signature = Signature.getInstance(P1363, provider);
      } catch (NoSuchAlgorithmException e) {
        throw new IllegalStateException(e);
      }
    }

    @Override
    protected void engineInitVerify(PublicKey key) throws InvalidKeyException {
      signature.initVerify(key);
    }

    @Override
    protected void engineInitSign(PrivateKey key) throws InvalidKeyException {
      signature.initSign(key);
    }

    @Override
    protected void engineUpdate(byte b) throws SignatureException {
      message.write(b);
      signature.update(b);
    }

    @Override
    protected void engineUpdate(byte[] b, int off, int len) throws SignatureException {
      message.write(b, off, len);
      signature.update(b, off, len);
    }

    @Override
    protected byte[] engineSign() throws SignatureException {
      return signature.sign();
    }

    @Override
    protected boolean engineVerify(byte[] value) throws SignatureException {
      message.writeBytes(value);
      verified.merge(key(message.toByteArray()), 1, Integer::sum);
      return signature.verify(value);
    }

    @Override
    @Deprecated
    protected void engineSetParameter(String param, Object value) {
      throw new UnsupportedOperationException();
    }

    @Override
    @Deprecated
    protected Object engineGetParameter(String param) {
      throw new UnsupportedOperationException();
    }
  }
}
