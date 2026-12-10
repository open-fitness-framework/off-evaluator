package org.openfitnessframework.off.evaluator.conformance;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** AC-23: the adapter uses no fetcher, no {@code java.net} and no database class. */
class ArchitectureTest {

  private static JavaClasses adapter;

  @BeforeAll
  static void importAdapter() {
    adapter =
        new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("org.openfitnessframework.off.evaluator.conformance");
  }

  @Test
  void noFetcherNoNetworkNoDatabase() {
    noClasses()
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "org.openfitnessframework.off.evaluator.fetch..",
            "org.openfitnessframework.off.evaluator.db..",
            "org.openfitnessframework.off.evaluator.policy..",
            "java.net..",
            "java.sql..",
            "javax.sql..",
            "javax.net..",
            "org.jdbi..",
            "org.postgresql..",
            "org.flywaydb..",
            "com.zaxxer..")
        .check(adapter);
  }

  @Test
  void theAdapterReadsNoSettings() {
    noClasses()
        .should()
        .callMethod(System.class, "getenv")
        .orShould()
        .callMethod(System.class, "getenv", String.class)
        .check(adapter);
  }
}
