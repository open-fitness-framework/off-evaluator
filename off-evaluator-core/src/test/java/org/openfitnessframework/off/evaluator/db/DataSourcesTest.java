package org.openfitnessframework.off.evaluator.db;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;

class DataSourcesTest {

  @Test
  void usesTheSettingsOfOvaMigrate() {
    PGSimpleDataSource dataSource =
        (PGSimpleDataSource)
            DataSources.unpooled(
                new DatabaseSettings("jdbc:postgresql://db:5432/ova", "ova", "test-only"));

    assertThat(dataSource.getURL()).startsWith("jdbc:postgresql://db:5432/ova");
    assertThat(dataSource.getUser()).isEqualTo("ova");
    assertThat(dataSource.getConnectTimeout()).isEqualTo(DataSources.CONNECT_TIMEOUT_SECONDS);
  }
}
