package org.openfitnessframework.off.evaluator.conformance;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.openfitnessframework.off.core.OffCore;
import org.openfitnessframework.off.core.canon.Jcs;
import org.openfitnessframework.off.core.json.JsonArray;
import org.openfitnessframework.off.core.json.JsonNumber;
import org.openfitnessframework.off.core.json.JsonObject;
import org.openfitnessframework.off.core.json.JsonString;
import org.openfitnessframework.off.core.json.JsonValue;
import org.openfitnessframework.off.evaluator.definition.AttributeCompletenessPlugin;

/** {@code info}: what this adapter implements (AC-16). */
final class AdapterInfo {

  /** The adapter protocol version of off-conformance this adapter implements. */
  static final int PROTOCOL_VERSION = 1;

  /** The name in {@code info}. */
  static final String NAME = "off-evaluator";

  /** The only conformance class: the OVA is an evaluator. */
  static final String CLASS = "core-evaluator";

  /** The OVA's version: the Maven project version, written into a resource at build time. */
  static final String VERSION = version();

  private AdapterInfo() {}

  static JsonObject info() {
    Map<String, JsonValue> members = new LinkedHashMap<>();
    members.put("protocolVersion", new JsonNumber(Integer.toString(PROTOCOL_VERSION)));
    members.put("name", new JsonString(NAME));
    members.put("version", new JsonString(VERSION));
    members.put("specVersion", new JsonString(OffCore.SPEC_VERSION));
    members.put("classes", new JsonArray(List.of(new JsonString(CLASS))));
    members.put(
        "supportedDefinitions",
        new JsonArray(List.of(AttributeCompletenessPlugin.DEFINITION.toJson())));
    members.put("genericSupport", new JsonString("case-declared"));
    members.put("extensions", new JsonArray(List.of()));
    return new JsonObject(members);
  }

  /** The {@code info} object as JCS bytes. */
  static byte[] json() {
    return Jcs.write(info()).value();
  }

  private static String version() {
    try (InputStream in = AdapterInfo.class.getResourceAsStream("version.properties")) {
      if (in == null) {
        throw new IllegalStateException("version.properties is missing");
      }
      Properties properties = new Properties();
      properties.load(in);
      String version = properties.getProperty("version");
      if (version == null || version.isBlank() || version.startsWith("${")) {
        throw new IllegalStateException("version.properties has no version");
      }
      return version.strip();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
