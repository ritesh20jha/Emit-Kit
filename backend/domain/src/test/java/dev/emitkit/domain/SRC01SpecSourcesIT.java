package dev.emitkit.domain;

import org.junit.jupiter.api.Test;

/** Schema and mapping tests for V11 spec_sources (SRC-01). */
class SRC01SpecSourcesIT extends PostgresIT {

  @Test
  void slugUniquePerProject() {}

  @Test
  void kindFieldsCheck_rejectsUrlWithSpecPath() {}

  @Test
  void slugFormat_rejectsUppercaseAndLeadingHyphen() {}

  @Test
  void newProject_getsDefaultSourceFromTrigger() {}

  @Test
  void runWithoutSourceId_getsProjectDefaultFromTrigger() {}
}
