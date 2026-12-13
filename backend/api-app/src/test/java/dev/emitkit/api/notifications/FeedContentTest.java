package dev.emitkit.api.notifications;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.common.events.ApprovalRequested;
import dev.emitkit.common.events.InviteCreated;
import dev.emitkit.common.events.PrOpened;
import dev.emitkit.common.events.PublishFinished;
import dev.emitkit.common.events.ReleaseTagged;
import dev.emitkit.common.events.RunFinished;
import dev.emitkit.common.events.TestNotification;
import dev.emitkit.common.id.Ids;
import dev.emitkit.domain.NotificationEvent;
import dev.emitkit.domain.Role;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** NTF-06: the event-to-feed mapping of v2 section 7, without a broker or a database. */
class FeedContentTest {

  private static final String ORG = Ids.newUlid();
  private static final String PROJECT = Ids.newUlid();
  private static final String RUN = Ids.newUlid();
  private static final Instant NOW = Instant.parse("2026-11-29T10:00:00Z");

  @Test
  void runFinishedSuccess_isRunSucceeded_withVersionBody() {
    FeedContent content = FeedContent.of(run("SUCCESS", "1.4.0", "MANUAL")).orElseThrow();

    assertThat(content.event()).isEqualTo(NotificationEvent.RUN_SUCCEEDED);
    assertThat(content.title()).isEqualTo("Run succeeded: acme/petstore");
    assertThat(content.body()).isEqualTo("v1.4.0");
    assertThat(content.link()).isEqualTo("/runs/" + RUN);
    assertThat(content.audience()).isEqualTo(FeedContent.Audience.RUN_VIEWERS);
  }

  @Test
  void runFinishedFailed_withoutVersion_bodyIsTrigger() {
    FeedContent content = FeedContent.of(run("FAILED", null, "SCHEDULED")).orElseThrow();

    assertThat(content.event()).isEqualTo(NotificationEvent.RUN_FAILED);
    assertThat(content.title()).isEqualTo("Run failed: acme/petstore");
    assertThat(content.body()).isEqualTo("SCHEDULED");
  }

  @Test
  void runFinishedCancelled_hasNoFeedContent() {
    assertThat(FeedContent.of(run("CANCELLED", "1.0.0", "MANUAL"))).isEmpty();
  }

  @Test
  void prOpened_isPrOpened_withPrBody() {
    FeedContent content =
        FeedContent.of(
                new PrOpened(
                    Ids.newUlid(),
                    ORG,
                    NOW,
                    RUN,
                    PROJECT,
                    "acme/petstore",
                    42,
                    "https://github.com/acme/petstore/pull/42"))
            .orElseThrow();

    assertThat(content.event()).isEqualTo(NotificationEvent.PR_OPENED);
    assertThat(content.title()).isEqualTo("Pull request opened: acme/petstore");
    assertThat(content.body()).isEqualTo("PR #42");
    assertThat(content.link()).isEqualTo("/runs/" + RUN);
    assertThat(content.audience()).isEqualTo(FeedContent.Audience.RUN_VIEWERS);
  }

  @Test
  void releaseTagged_linksToVersions_withTagBody() {
    FeedContent content =
        FeedContent.of(
                new ReleaseTagged(
                    Ids.newUlid(), ORG, NOW, PROJECT, "acme/petstore", "v2.0.0", "abc123", 7))
            .orElseThrow();

    assertThat(content.event()).isEqualTo(NotificationEvent.RELEASE_TAGGED);
    assertThat(content.title()).isEqualTo("Release tagged: acme/petstore");
    assertThat(content.body()).isEqualTo("v2.0.0");
    assertThat(content.link()).isEqualTo("/projects/" + PROJECT + "/versions");
    assertThat(content.audience()).isEqualTo(FeedContent.Audience.RUN_VIEWERS);
  }

  @Test
  void approvalRequested_isAdminsOnly_withBreakingChangeBody() {
    FeedContent content =
        FeedContent.of(
                new ApprovalRequested(Ids.newUlid(), ORG, NOW, RUN, PROJECT, "acme/petstore", 3))
            .orElseThrow();

    assertThat(content.event()).isEqualTo(NotificationEvent.APPROVAL_REQUIRED);
    assertThat(content.title()).isEqualTo("Approval required: acme/petstore");
    assertThat(content.body()).isEqualTo("3 breaking changes");
    assertThat(content.link()).isEqualTo("/runs/" + RUN);
    assertThat(content.audience()).isEqualTo(FeedContent.Audience.ADMINS);
  }

  @Test
  void publishFinished_mapsStatusToEvent_andUsesRegistryNotRepo() {
    FeedContent ok = FeedContent.of(publish("SUCCEEDED", null)).orElseThrow();
    FeedContent failed = FeedContent.of(publish("FAILED", "AUTH")).orElseThrow();

    assertThat(ok.event()).isEqualTo(NotificationEvent.PUBLISH_SUCCEEDED);
    assertThat(ok.title()).isEqualTo("Publish succeeded: npm");
    assertThat(ok.body()).isEqualTo("npm SUCCEEDED");
    assertThat(ok.link()).isEqualTo("/projects/" + PROJECT + "/versions");
    assertThat(failed.event()).isEqualTo(NotificationEvent.PUBLISH_FAILED);
    assertThat(failed.title()).isEqualTo("Publish failed: npm");
    assertThat(failed.body()).isEqualTo("npm FAILED");
    assertThat(failed.audience()).isEqualTo(FeedContent.Audience.RUN_VIEWERS);
  }

  @Test
  void invitesAndTestNotifications_haveNoFeedContent() {
    assertThat(
            FeedContent.of(
                new InviteCreated(
                    Ids.newUlid(), ORG, NOW, Ids.newUlid(), "a@example.com", "VIEWER", RUN, NOW)))
        .isEmpty();
    assertThat(FeedContent.of(new TestNotification(Ids.newUlid(), ORG, NOW, Ids.newUlid(), RUN)))
        .isEmpty();
  }

  @Test
  void audience_runViewersAreRolesWithRunView_adminsAreAdminOnly() {
    assertThat(FeedContent.Audience.RUN_VIEWERS.admits(Role.ADMIN)).isTrue();
    assertThat(FeedContent.Audience.RUN_VIEWERS.admits(Role.EDITOR)).isTrue();
    assertThat(FeedContent.Audience.RUN_VIEWERS.admits(Role.VIEWER)).isTrue();
    assertThat(FeedContent.Audience.ADMINS.admits(Role.ADMIN)).isTrue();
    assertThat(FeedContent.Audience.ADMINS.admits(Role.EDITOR)).isFalse();
    assertThat(FeedContent.Audience.ADMINS.admits(Role.VIEWER)).isFalse();
  }

  @Test
  void titleAndBody_areCutToColumnLimits_inCodePoints() {
    String longRegistry = "r".repeat(1_100);
    FeedContent content = FeedContent.of(publish("SUCCEEDED", null, longRegistry)).orElseThrow();

    assertThat(content.body().codePointCount(0, content.body().length()))
        .isEqualTo(FeedContent.BODY_MAX);
    assertThat(content.title().codePointCount(0, content.title().length()))
        .isEqualTo(FeedContent.TITLE_MAX);
    // A surrogate pair counts as one code point, so it is never split.
    String emoji = "😀".repeat(3);
    assertThat(FeedContent.cut(emoji, 2)).isEqualTo("😀😀");
    assertThat(FeedContent.cut("short", 200)).isEqualTo("short");
  }

  private static RunFinished run(String status, String version, String trigger) {
    return new RunFinished(
        Ids.newUlid(),
        ORG,
        NOW,
        RUN,
        PROJECT,
        "acme/petstore",
        null,
        status,
        trigger,
        version,
        900L,
        null);
  }

  private static PublishFinished publish(String status, String failureCode) {
    return publish(status, failureCode, "npm");
  }

  private static PublishFinished publish(String status, String failureCode, String registry) {
    return new PublishFinished(
        Ids.newUlid(),
        ORG,
        NOW,
        Ids.newUlid(),
        PROJECT,
        Ids.newUlid(),
        registry,
        status,
        null,
        failureCode);
  }
}
