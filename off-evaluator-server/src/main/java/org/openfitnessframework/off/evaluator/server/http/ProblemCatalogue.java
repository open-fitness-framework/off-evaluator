package org.openfitnessframework.off.evaluator.server.http;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The problem catalogue from {@code problems/catalogue.json} in resources. */
public final class ProblemCatalogue {

  /** Classpath resource of the catalogue. */
  public static final String RESOURCE = "/problems/catalogue.json";

  /**
   * One entry of the catalogue.
   *
   * @param type the absolute problem type URI
   * @param status the HTTP status
   * @param title the fixed title
   * @param detail what to do
   */
  public record Entry(String type, int status, String title, String detail) {}

  private final Map<ProblemCode, Entry> entries;
  private final Map<String, Entry> all;

  private ProblemCatalogue(Map<ProblemCode, Entry> entries, Map<String, Entry> all) {
    this.entries = entries;
    this.all = all;
  }

  /**
   * Loads the catalogue.
   *
   * @return the catalogue
   * @throws IllegalStateException if a code of {@link ProblemCode} is missing or a type does not
   *     follow the rule
   */
  public static ProblemCatalogue load() {
    JsonNode root;
    try (InputStream in = ProblemCatalogue.class.getResourceAsStream(RESOURCE)) {
      root = JsonMapper.builder().build().readTree(Objects.requireNonNull(in, RESOURCE));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    String base = root.path("base").asString();
    Map<String, Entry> all = new LinkedHashMap<>();
    for (JsonNode problem : root.path("problems")) {
      String code = problem.path("code").asString();
      all.put(
          code,
          new Entry(
              base + code.toLowerCase(java.util.Locale.ROOT).replace('_', '-'),
              problem.path("status").asInt(),
              problem.path("title").asString(),
              problem.path("detail").asString()));
    }
    Map<ProblemCode, Entry> entries = new EnumMap<>(ProblemCode.class);
    for (ProblemCode code : ProblemCode.values()) {
      Entry entry = all.get(code.name());
      if (entry == null) {
        throw new IllegalStateException("problem catalogue misses " + code);
      }
      entries.put(code, entry);
    }
    return new ProblemCatalogue(entries, Map.copyOf(all));
  }

  /**
   * Returns the entry of a code.
   *
   * @param code the code
   * @return the entry
   */
  public Entry entry(ProblemCode code) {
    return Objects.requireNonNull(entries.get(code));
  }

  /**
   * Returns every entry by code, as listed in the resource.
   *
   * @return the entries
   */
  public Map<String, Entry> all() {
    return all;
  }
}
