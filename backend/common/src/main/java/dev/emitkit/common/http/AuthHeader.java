package dev.emitkit.common.http;

/** One header to send, for example name "Authorization" and value "Bearer x". */
public record AuthHeader(String name, String value) {

  /** Hides the value, so a logged or printed header never shows the secret. */
  @Override
  public String toString() {
    return "AuthHeader[name=" + name + ", value=***]";
  }
}
