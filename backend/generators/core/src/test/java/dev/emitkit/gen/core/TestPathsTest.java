package dev.emitkit.gen.core;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TestPathsTest {

  @Test
  void recognisesEachLanguagesTestLayout() {
    assertThat(TestPaths.isTestFile("sdk/typescript/test/pets.test.ts")).isTrue();
    assertThat(TestPaths.isTestFile("sdk/python/tests/test_pets.py")).isTrue();
    assertThat(TestPaths.isTestFile("sdk/java/src/test/java/a/PetsApiTest.java")).isTrue();
    assertThat(TestPaths.isTestFile("sdk/go/pets_service_test.go")).isTrue();
    assertThat(TestPaths.isTestFile("sdk/csharp/tests/Pets.Tests/PetsResourceTests.cs")).isTrue();
    assertThat(TestPaths.isTestFile("sdk/kotlin/src/test/kotlin/PetsResourceTest.kt")).isTrue();
  }

  @Test
  void sourceFilesAreNotTests() {
    assertThat(TestPaths.isTestFile("sdk/typescript/src/client.ts")).isFalse();
    assertThat(TestPaths.isTestFile("sdk/go/pets_service.go")).isFalse();
    assertThat(TestPaths.isTestFile("sdk/java/src/main/java/a/Client.java")).isFalse();
    assertThat(TestPaths.isTestFile("sdk/typescript-react-query/test/x.ts")).isFalse();
    assertThat(TestPaths.isTestFile("sdk/go/pets_test.go.bak")).isFalse();
    assertThat(TestPaths.isTestFile("cli/x_test.go")).isFalse();
  }
}
