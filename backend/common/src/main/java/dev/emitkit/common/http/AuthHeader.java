package dev.emitkit.common.http;

/** One header to send, for example name "Authorization" and value "Bearer x". */
public record AuthHeader(String name, String value) {}
