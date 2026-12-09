package org.openfitnessframework.off.evaluator;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Layering of the core (docs/stack.md): no HTTP framework, {@code java.net} only in the fetcher.
 */
class ArchitectureTest {

  private static JavaClasses core;

  @BeforeAll
  static void importCore() {
    core =
        new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("org.openfitnessframework.off.evaluator");
  }

  @Test
  void onlyTheFetcherUsesJavaNet() {
    noClasses()
        .that()
        .resideOutsideOfPackage("org.openfitnessframework.off.evaluator.fetch..")
        .should()
        .dependOnClassesThat()
        .resideInAPackage("java.net..")
        .check(core);
  }

  @Test
  void theCoreKnowsNoHttpFrameworkAndNoCommandLine() {
    noClasses()
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
            "io.javalin..",
            "org.eclipse.jetty..",
            "jakarta.servlet..",
            "picocli..",
            "java.net.http..")
        .check(core);
  }
}
