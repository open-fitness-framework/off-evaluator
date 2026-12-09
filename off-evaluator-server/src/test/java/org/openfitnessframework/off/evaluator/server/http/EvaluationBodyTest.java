package org.openfitnessframework.off.evaluator.server.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.openfitnessframework.off.evaluator.fetch.Allowance;

/** PROJ-7, AC-12 to AC-15, AC-37, EC-10: reading evaluation bodies. */
class EvaluationBodyTest {

  private static final String TYPE = "multipart/form-data; boundary=b0";

  static final class Counting implements Allowance {
    final AtomicLong held = new AtomicLong();

    @Override
    public void take(long bytes) {
      held.addAndGet(bytes);
    }

    @Override
    public void give(long bytes) {
      held.addAndGet(-bytes);
    }
  }

  private static byte[] ascii(String text) {
    return text.getBytes(StandardCharsets.ISO_8859_1);
  }

  private static EvaluationBody.Parts multipart(String body) throws Exception {
    return read(ascii(body), true, TYPE, new Counting());
  }

  private static EvaluationBody.Parts read(
      byte[] body, boolean withLength, String type, Allowance a) throws Exception {
    InputStream in = new ByteArrayInputStream(body);
    return EvaluationBody.read(
        in,
        withLength ? body.length : -1,
        type,
        EvaluationBody.kind(type).orElseThrow(),
        1_000_000,
        a);
  }

  private static ProblemCode refusal(String body) {
    try {
      multipart(body);
    } catch (EvaluationBody.Refused e) {
      return e.code();
    } catch (Exception e) {
      throw new AssertionError(e);
    }
    throw new AssertionError("not refused");
  }

  @Test
  void kinds() {
    assertThat(EvaluationBody.kind("application/json; charset=utf-8"))
        .hasValue(EvaluationBody.Kind.JSON);
    assertThat(EvaluationBody.kind("Multipart/Form-Data; boundary=x"))
        .hasValue(EvaluationBody.Kind.MULTIPART);
    assertThat(EvaluationBody.kind("application/problem+json")).isEmpty();
    assertThat(EvaluationBody.kind(null)).isEmpty();
  }

  @Test
  void jsonBodiesAreTheExactBytes() throws Exception {
    byte[] bytes = {(byte) 0xff, 0, '{'};
    Counting counting = new Counting();
    assertThat(read(bytes, true, "application/json", counting).request()).isEqualTo(bytes);
    assertThat(counting.held).hasValue(3);
    byte[] big = new byte[300_000];
    Counting chunked = new Counting();
    assertThat(read(big, false, "application/json", chunked).request()).isEqualTo(big);
    assertThat(chunked.held).hasValue(big.length);
    assertThat(read(new byte[0], false, "application/json", new Counting()).request()).isEmpty();
  }

  @Test
  void bodiesOverTheLimit() {
    byte[] big = new byte[1_000_001];
    for (boolean withLength : new boolean[] {true, false}) {
      assertThatThrownBy(() -> read(big, withLength, "application/json", new Counting()))
          .isInstanceOf(EvaluationBody.Refused.class)
          .extracting(e -> ((EvaluationBody.Refused) e).code())
          .isEqualTo(ProblemCode.REQUEST_TOO_LARGE);
    }
  }

  @Test
  void aBodyShorterThanItsLengthFails() {
    InputStream in = new ByteArrayInputStream(new byte[10]);
    assertThatThrownBy(() ->
            EvaluationBody.read(
                in, 20, "application/json", EvaluationBody.Kind.JSON, 100, new Counting()))
        .isInstanceOf(IOException.class);
  }

  @Test
  void partsAreUsedExactly() throws Exception {
    Counting counting = new Counting();
    String body =
        "--b0  \r\ncontent-disposition: form-data; name=file\r\n\r\n\r\nA\r\n\r\n"
            + "--b0\r\nContent-Type: text/plain\r\nContent-Disposition: form-data;"
            + " name=\"request\"; filename=\"x\"\r\n\r\n{\"r\":1}\r\n"
            + "--b0\r\nContent-Disposition: form-data; name=\"file\"\r\n\r\n\r\n"
            + "--b0--";
    EvaluationBody.Parts parts = read(ascii(body), true, TYPE, counting);
    assertThat(new String(parts.request(), StandardCharsets.UTF_8)).isEqualTo("{\"r\":1}");
    assertThat(parts.files()).hasSize(2);
    assertThat(parts.files().get(0)).isEqualTo(ascii("\r\nA\r\n"));
    assertThat(parts.files().get(1)).isEmpty();
    assertThat(counting.held).hasValue(7 + 5);
  }

  @Test
  void quotedBoundaryAndPreamble() throws Exception {
    EvaluationBody.Parts parts =
        read(
            ascii(
                "ignored\r\n--a b\r\nContent-Disposition: form-data; name=\"request\"\r\n\r\nR\r\n--a b--"),
            false,
            "multipart/form-data; charset=x; boundary=\"a b\"",
            new Counting());
    assertThat(parts.request()).isEqualTo(ascii("R"));
  }

  @Test
  void brokenBodies() {
    String request = "--b0\r\nContent-Disposition: form-data; name=\"request\"\r\n\r\nR\r\n";
    assertThat(refusal("--b0--")).isEqualTo(ProblemCode.INVALID_BODY);
    assertThat(refusal("nothing")).isEqualTo(ProblemCode.INVALID_BODY);
    assertThat(refusal(request)).isEqualTo(ProblemCode.INVALID_BODY);
    assertThat(refusal(request + "--b0x")).isEqualTo(ProblemCode.INVALID_BODY);
    assertThat(refusal("--b0\r\n\r\nR\r\n--b0--")).isEqualTo(ProblemCode.INVALID_BODY);
    assertThat(refusal("--b0\r\nno colon\r\n\r\nR\r\n--b0--")).isEqualTo(ProblemCode.INVALID_BODY);
    assertThat(refusal("--b0\r\nX-A: 1\r\n\r\nR\r\n--b0--")).isEqualTo(ProblemCode.INVALID_BODY);
    assertThat(refusal("--b0\r\nContent-Disposition: attachment; name=request\r\n\r\nR\r\n--b0--"))
        .isEqualTo(ProblemCode.INVALID_BODY);
    assertThat(refusal("--b0\r\nContent-Disposition: form-data\r\n\r\nR\r\n--b0--"))
        .isEqualTo(ProblemCode.INVALID_BODY);
    assertThat(
            refusal(
                "--b0\r\nContent-Disposition: form-data; name=request\r\n"
                    + "Content-Disposition: form-data; name=file\r\n\r\nR\r\n--b0--"))
        .isEqualTo(ProblemCode.INVALID_BODY);
    assertThat(refusal("--b0\r\nContent-Disposition: form-data; name=request"))
        .isEqualTo(ProblemCode.INVALID_BODY);
  }

  @Test
  void boundaries() throws Exception {
    for (String type :
        new String[] {
          "multipart/form-data",
          "multipart/form-data; boundary=",
          "multipart/form-data; boundary=" + "x".repeat(71),
          "multipart/form-data; boundary=\"é\""
        }) {
      assertThatThrownBy(() -> EvaluationBody.boundary(type))
          .as(type)
          .isInstanceOf(EvaluationBody.Refused.class);
    }
    assertThat(EvaluationBody.boundary("multipart/form-data; BOUNDARY = abc"))
        .isEqualTo(ascii("--abc"));
  }

  @Test
  void tooManyFiles() throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.writeBytes(ascii("--b0\r\nContent-Disposition: form-data; name=request\r\n\r\nR\r\n"));
    for (int i = 0; i <= EvaluationBody.MAX_FILES; i++) {
      out.writeBytes(ascii("--b0\r\nContent-Disposition: form-data; name=file\r\n\r\nF\r\n"));
    }
    out.writeBytes(ascii("--b0--"));
    Counting counting = new Counting();
    assertThatThrownBy(() -> read(out.toByteArray(), true, TYPE, counting))
        .isInstanceOf(EvaluationBody.Refused.class)
        .extracting(e -> ((EvaluationBody.Refused) e).code())
        .isEqualTo(ProblemCode.REQUEST_TOO_LARGE);
    // the copy's room is given back; the body itself stays taken until the lease closes
    assertThat(counting.held).hasValue(out.size());
  }
}
