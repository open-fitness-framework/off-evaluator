package org.openfitnessframework.off.evaluator;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SpecificationTest {

  @Test
  void tracksTheDraftOfTheSpecification() {
    assertThat(Specification.version()).isEqualTo("0.3-draft");
  }
}
