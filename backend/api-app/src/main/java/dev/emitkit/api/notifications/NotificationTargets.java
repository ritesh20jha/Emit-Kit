package dev.emitkit.api.notifications;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.domain.NotificationChannelKind;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Validates and normalises the target of a notification channel, and masks it for responses. The
 * stored form is the normalised plaintext. A webhook URL is a secret, so no error message echoes
 * the target, and a response shows only the host of a webhook.
 */
final class NotificationTargets {

  private static final Pattern EMAIL_ADDRESS = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");
  private static final int MAX_ADDRESSES = 10;
  private static final String SLACK_HOST = "hooks.slack.com";
  private static final String SLACK_PATH = "/services/";
  private static final String DISCORD_HOST = "discord.com";
  private static final String DISCORD_PATH = "/api/webhooks/";
  private static final String ELLIPSIS = "…";

  private NotificationTargets() {}

  /**
   * Validates a raw target and returns the form to store.
   *
   * @throws AppException VALIDATION_FAILED when the target is not valid for the kind
   */
  static String normalise(NotificationChannelKind kind, String raw) {
    if (raw == null) {
      throw invalid("target is required");
    }
    return switch (kind) {
      case EMAIL -> normaliseEmails(raw);
      case SLACK -> normaliseWebhook(raw, SLACK_HOST, SLACK_PATH, "Slack");
      case DISCORD -> normaliseWebhook(raw, DISCORD_HOST, DISCORD_PATH, "Discord");
    };
  }

  /** The target as a response shows it: the full address list, or the host of a webhook. */
  static String mask(NotificationChannelKind kind, String plaintext) {
    return switch (kind) {
      case EMAIL -> plaintext;
      case SLACK, DISCORD -> URI.create(plaintext).getHost() + "/" + ELLIPSIS;
    };
  }

  private static String normaliseEmails(String raw) {
    List<String> addresses = Arrays.stream(raw.split(",", -1)).map(String::trim).toList();
    boolean valid =
        addresses.size() <= MAX_ADDRESSES
            && addresses.stream().allMatch(a -> EMAIL_ADDRESS.matcher(a).matches());
    if (!valid) {
      throw invalid("target must be 1 to 10 comma-separated email addresses");
    }
    return String.join(",", addresses);
  }

  /**
   * Stores a webhook as {@code https://host} plus its path and query. The scheme and host are
   * lowercased; the path is kept as given, because a webhook token is case-sensitive.
   */
  private static String normaliseWebhook(String raw, String host, String pathPrefix, String label) {
    String trimmed = raw.trim();
    if (!isWebhookUrl(trimmed, host, pathPrefix)) {
      throw invalid(label + " target must be an https URL on " + host + " under " + pathPrefix);
    }
    URI uri = URI.create(trimmed);
    String query = uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery();
    return "https://" + host + uri.getRawPath() + query;
  }

  /**
   * True for an https URL on the host, under the path prefix, with no userinfo, no explicit port
   * and no {@code .} or {@code ..} segment (checked after percent-decoding).
   */
  private static boolean isWebhookUrl(String value, String host, String pathPrefix) {
    try {
      URI uri = new URI(value);
      String path = uri.getPath();
      return "https".equalsIgnoreCase(uri.getScheme())
          && host.equalsIgnoreCase(uri.getHost())
          && uri.getUserInfo() == null
          && uri.getPort() == -1
          && path != null
          && path.startsWith(pathPrefix)
          && !hasDotSegment(path);
    } catch (URISyntaxException e) {
      return false;
    }
  }

  private static boolean hasDotSegment(String path) {
    return Arrays.stream(path.split("/"))
        .anyMatch(segment -> ".".equals(segment) || "..".equals(segment));
  }

  private static AppException invalid(String detail) {
    return new AppException(ErrorCode.VALIDATION_FAILED, detail);
  }
}
