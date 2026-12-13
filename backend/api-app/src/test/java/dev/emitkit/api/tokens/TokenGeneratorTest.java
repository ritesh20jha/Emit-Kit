package dev.emitkit.api.tokens;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import org.junit.jupiter.api.Test;

class TokenGeneratorTest {

  @Test
  void generatedToken_matchesFormat() {
    TokenGenerator.GeneratedToken t = TokenGenerator.generate();

    assertThat(t.plaintext()).matches("ek_[0-9A-Za-z]{8}_[0-9A-Za-z]{32}");
    assertThat(t.plaintext()).startsWith("ek_" + t.prefix() + "_");
    assertThat(t.prefix()).hasSize(8);
  }

  @Test
  void hash_isSha256LowercaseHex() {
    assertThat(TokenGenerator.hash("abc"))
        .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
  }

  @Test
  void hash_matchesStoredHash() {
    TokenGenerator.GeneratedToken t = TokenGenerator.generate();

    assertThat(TokenGenerator.hash(t.plaintext())).isEqualTo(t.hash()).hasSize(64);
  }

  @Test
  void twoGenerated_areDifferent() {
    TokenGenerator.GeneratedToken a = TokenGenerator.generate();
    TokenGenerator.GeneratedToken b = TokenGenerator.generate();

    assertThat(a.plaintext()).isNotEqualTo(b.plaintext());
    assertThat(a.hash()).isNotEqualTo(b.hash());
  }

  @Test
  void generatedToken_toStringOmitsPlaintext() {
    TokenGenerator.GeneratedToken t = TokenGenerator.generate();

    assertThat(t.toString()).doesNotContain(t.plaintext());
    assertThat(t.toString()).doesNotContain(t.hash());
  }

  @Test
  void scopeWireNames_matchSpec() {
    assertThat(TokenScope.fromWire("runs:trigger")).isEqualTo(TokenScope.RUNS_TRIGGER);
    assertThat(TokenScope.values())
        .extracting(TokenScope::wireName)
        .containsExactly("runs:trigger", "runs:read", "specs:read", "specs:write", "versions:read");
  }

  @Test
  void unknownScope_isValidationFailed() {
    assertThatThrownBy(() -> TokenScope.fromWire("admin:*"))
        .isInstanceOf(AppException.class)
        .satisfies(
            e -> assertThat(((AppException) e).code()).isEqualTo(ErrorCode.VALIDATION_FAILED));
  }
}
