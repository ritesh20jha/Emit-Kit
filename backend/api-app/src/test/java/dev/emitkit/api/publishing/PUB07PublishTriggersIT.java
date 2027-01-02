package dev.emitkit.api.publishing;

import static dev.emitkit.common.flags.FeatureFlag.DIRECT_PUBLISH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import dev.emitkit.common.messaging.PublishJob;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.common.secret.SecretCipher;
import dev.emitkit.common.secret.SecretContext;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectPublishTarget;
import dev.emitkit.domain.PublishGenerator;
import dev.emitkit.domain.PublishJobRecord;
import dev.emitkit.domain.PublishJobStatus;
import dev.emitkit.domain.PublishMode;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.vcs.fake.InMemoryVcsClient;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * PUB-07 task 1: a merged pull request queues one publish job per enabled ON_MERGE target of the
 * run's spec source. A job is QUEUED in its row and sent once, after the commit. Behind {@code
 * DIRECT_PUBLISH}. Runs against Postgres, Redis and RabbitMQ; the VCS provider is an in-memory
 * fake. Each test works on a fresh project, so rows and messages are told apart by their own ids.
 */
class PUB07PublishTriggersIT extends AbstractPublishIT {

  private static final String PATH = "/webhooks/github";
  private static final String SECRET = "pub-07-webhook-secret";
  private static final String VERSION = "3.1.0";

  /** One GitHub delivery: its event, the raw JSON body, and the secret it is signed with. */
  private record Delivery(String event, String body, String signingSecret) {}

  /** The status and body the endpoint answered with. */
  private record Response(int status, String body) {}

  @Autowired private SecretCipher cipher;

  private InMemoryVcsClient vcs;

  @BeforeEach
  void useFakeVcs() {
    vcs = new InMemoryVcsClient();
    when(vcsProvider.forProject(anyString())).thenReturn(vcs);
  }

  @Test
  void duplicateOnMerge_enqueuesOneJobPerTarget() throws Exception {
    String repo = newRepo("duplicate");
    Project project = connect(repo);
    ProjectPublishTarget npm =
        target(
            project,
            defaultSourceId(project),
            PublishGenerator.TYPESCRIPT,
            PublishMode.ON_MERGE,
            true);
    GenerationRun run = webhookRun(project, defaultSourceId(project));
    String merge = commit(repo, "merged");
    Map<String, Object> payload = pullRequest(repo, "closed", true, run, merge);

    Response first = deliver(delivery("pull_request", payload));
    Response second = deliver(delivery("pull_request", payload));

    assertThat(first.body()).isEqualTo("{\"status\":\"tagged\"}");
    assertThat(second.body()).isEqualTo("{\"status\":\"ignored\",\"reason\":\"tag-exists\"}");
    List<PublishJobRecord> rows = jobsOf(run);
    assertThat(rows).hasSize(1);
    assertThat(rows.get(0).getTargetId()).isEqualTo(npm.getId());
    assertThat(rows.get(0).getStatus()).isEqualTo(PublishJobStatus.QUEUED);
    assertSent(rows.get(0).getId());
  }

  @Test
  void mergedEmitkitPr_enqueuesOnMergeTargetsOfThatSourceOnly() throws Exception {
    String repo = newRepo("source-only");
    Project project = connect(repo);
    String billing = billingSource(project).getId();
    ProjectPublishTarget billingNpm =
        target(project, billing, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    target(project, defaultSourceId(project), PublishGenerator.PYTHON, PublishMode.ON_MERGE, true);
    GenerationRun run = webhookRun(project, billing);
    String merge = commit(repo, "merged");

    Response response =
        deliver(delivery("pull_request", pullRequest(repo, "closed", true, run, merge)));

    assertThat(response.body()).isEqualTo("{\"status\":\"tagged\"}");
    List<PublishJobRecord> rows = jobsOf(run);
    assertThat(rows).hasSize(1);
    assertThat(rows.get(0).getTargetId()).isEqualTo(billingNpm.getId());
    assertSent(rows.get(0).getId());
  }

  @Test
  void twoEnabledOnMergeTargets_twoJobsAndTwoMessages() throws Exception {
    String repo = newRepo("two-targets");
    Project project = connect(repo);
    String source = defaultSourceId(project);
    target(project, source, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    target(project, source, PublishGenerator.PYTHON, PublishMode.ON_MERGE, true);
    GenerationRun run = webhookRun(project, source);
    String merge = commit(repo, "merged");

    deliver(delivery("pull_request", pullRequest(repo, "closed", true, run, merge)));

    List<PublishJobRecord> rows = jobsOf(run);
    assertThat(rows).hasSize(2);
    assertThat(rows.stream().map(PublishJobRecord::getTargetId).toList()).doesNotHaveDuplicates();
    assertSent(rows.get(0).getId(), rows.get(1).getId());
    assertThat(queuedJobIdsOf(List.of(rows.get(0).getId(), rows.get(1).getId())))
        .containsExactlyInAnyOrder(rows.get(0).getId(), rows.get(1).getId());
  }

  @Test
  void manualTarget_notEnqueuedOnMerge() throws Exception {
    String repo = newRepo("manual");
    Project project = connect(repo);
    target(
        project, defaultSourceId(project), PublishGenerator.TYPESCRIPT, PublishMode.MANUAL, true);
    GenerationRun run = webhookRun(project, defaultSourceId(project));
    String merge = commit(repo, "merged");

    Response response =
        deliver(delivery("pull_request", pullRequest(repo, "closed", true, run, merge)));

    assertThat(response.body()).isEqualTo("{\"status\":\"tagged\"}");
    assertThat(jobsOf(run)).isEmpty();
    assertSent();
  }

  @Test
  void disabledTarget_notEnqueued() throws Exception {
    String repo = newRepo("disabled");
    Project project = connect(repo);
    target(
        project,
        defaultSourceId(project),
        PublishGenerator.TYPESCRIPT,
        PublishMode.ON_MERGE,
        false);
    GenerationRun run = webhookRun(project, defaultSourceId(project));
    String merge = commit(repo, "merged");

    Response response =
        deliver(delivery("pull_request", pullRequest(repo, "closed", true, run, merge)));

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.body()).isEqualTo("{\"status\":\"tagged\"}");
    assertThat(jobsOf(run)).isEmpty();
    assertSent();
  }

  @Test
  void targetOfOtherSource_notEnqueued() throws Exception {
    String repo = newRepo("other-source");
    Project project = connect(repo);
    target(
        project,
        billingSource(project).getId(),
        PublishGenerator.TYPESCRIPT,
        PublishMode.ON_MERGE,
        true);
    GenerationRun run = webhookRun(project, defaultSourceId(project));
    String merge = commit(repo, "merged");

    Response response =
        deliver(delivery("pull_request", pullRequest(repo, "closed", true, run, merge)));

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.body()).isEqualTo("{\"status\":\"tagged\"}");
    assertThat(jobsOf(run)).isEmpty();
    assertSent();
  }

  @Test
  void flagOff_noJobsCreated() throws Exception {
    String repo = newRepo("flag-off");
    Project project = connect(repo);
    target(
        project, defaultSourceId(project), PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = webhookRun(project, defaultSourceId(project));
    String merge = commit(repo, "merged");
    flags.set(DIRECT_PUBLISH, false);

    Response response =
        deliver(delivery("pull_request", pullRequest(repo, "closed", true, run, merge)));

    assertThat(response.body()).isEqualTo("{\"status\":\"tagged\"}");
    assertThat(vcs.tags(repo)).containsKey("sdk/v" + VERSION);
    assertThat(jobsOf(run)).isEmpty();
    assertSent();
  }

  @Test
  void tagAlreadyExistsButNoJobYet_stillEnqueues() throws Exception {
    String repo = newRepo("tag-no-job");
    Project project = connect(repo);
    target(
        project, defaultSourceId(project), PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = webhookRun(project, defaultSourceId(project));
    String earlier = commit(repo, "earlier");
    vcs.createTag(repo, "sdk/v" + VERSION, earlier);
    String merge = commit(repo, "merged");

    Response response =
        deliver(delivery("pull_request", pullRequest(repo, "closed", true, run, merge)));

    assertThat(response.body()).isEqualTo("{\"status\":\"ignored\",\"reason\":\"tag-exists\"}");
    List<PublishJobRecord> rows = jobsOf(run);
    assertThat(rows).hasSize(1);
    assertThat(rows.get(0).getStatus()).isEqualTo(PublishJobStatus.QUEUED);
    assertSent(rows.get(0).getId());
  }

  @Test
  void redeliveryAfterJobSucceeded_enqueuesNothing() throws Exception {
    String repo = newRepo("succeeded");
    Project project = connect(repo);
    target(
        project, defaultSourceId(project), PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = webhookRun(project, defaultSourceId(project));
    String merge = commit(repo, "merged");
    Map<String, Object> payload = pullRequest(repo, "closed", true, run, merge);
    deliver(delivery("pull_request", payload));
    PublishJobRecord job = jobsOf(run).get(0);
    job.finish(PublishJobStatus.SUCCEEDED, "https://registry.example.com/pkg", null, Instant.now());
    jobs.saveAndFlush(job);

    Response again = deliver(delivery("pull_request", payload));

    assertThat(again.body()).isEqualTo("{\"status\":\"ignored\",\"reason\":\"tag-exists\"}");
    List<PublishJobRecord> rows = jobsOf(run);
    assertThat(rows).hasSize(1);
    assertThat(rows.get(0).getStatus()).isEqualTo(PublishJobStatus.SUCCEEDED);
    assertSent(job.getId());
  }

  @Test
  void failedJobBeforeMerge_mergeStillEnqueues() throws Exception {
    String repo = newRepo("failed-before-merge");
    Project project = connect(repo);
    ProjectPublishTarget npm =
        target(
            project,
            defaultSourceId(project),
            PublishGenerator.TYPESCRIPT,
            PublishMode.ON_MERGE,
            true);
    GenerationRun run = webhookRun(project, defaultSourceId(project));
    finishedJob(run, npm, PublishJobStatus.FAILED);
    String merge = commit(repo, "merged");

    Response response =
        deliver(delivery("pull_request", pullRequest(repo, "closed", true, run, merge)));

    assertThat(response.body()).isEqualTo("{\"status\":\"tagged\"}");
    List<PublishJobRecord> rows = jobsOf(run);
    assertThat(rows).hasSize(2);
    assertSent(idWithStatus(rows, PublishJobStatus.QUEUED));
  }

  @Test
  void redeliveryAfterFailedSend_enqueuesAgain() throws Exception {
    String repo = newRepo("failed-send-redelivery");
    Project project = connect(repo);
    target(
        project, defaultSourceId(project), PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = webhookRun(project, defaultSourceId(project));
    String merge = commit(repo, "merged");
    Map<String, Object> payload = pullRequest(repo, "closed", true, run, merge);
    Response first;
    brokerDown();
    try {
      first = deliver(delivery("pull_request", payload));
    } finally {
      brokerUp();
    }
    assertThat(first.status()).isEqualTo(500);
    String failedId = idWithStatus(jobsOf(run), PublishJobStatus.FAILED);
    // The first delivery's refused send is still counted by the spy; only the redelivery's sends
    // are checked below.
    clearInvocations(rabbit);

    Response again = deliver(delivery("pull_request", payload));

    assertThat(again.body()).isEqualTo("{\"status\":\"ignored\",\"reason\":\"tag-exists\"}");
    List<PublishJobRecord> rows = jobsOf(run);
    assertThat(rows).hasSize(2);
    assertThat(idWithStatus(rows, PublishJobStatus.FAILED)).isEqualTo(failedId);
    assertSent(idWithStatus(rows, PublishJobStatus.QUEUED));
  }

  @Test
  void skippedJobBeforeMerge_enqueuesNothing() throws Exception {
    String repo = newRepo("skipped-before-merge");
    Project project = connect(repo);
    ProjectPublishTarget npm =
        target(
            project,
            defaultSourceId(project),
            PublishGenerator.TYPESCRIPT,
            PublishMode.ON_MERGE,
            true);
    GenerationRun run = webhookRun(project, defaultSourceId(project));
    finishedJob(run, npm, PublishJobStatus.SKIPPED);
    String merge = commit(repo, "merged");

    Response response =
        deliver(delivery("pull_request", pullRequest(repo, "closed", true, run, merge)));

    assertThat(response.body()).isEqualTo("{\"status\":\"tagged\"}");
    List<PublishJobRecord> rows = jobsOf(run);
    assertThat(rows).hasSize(1);
    assertThat(rows.get(0).getStatus()).isEqualTo(PublishJobStatus.SKIPPED);
    assertSent();
  }

  @Test
  void firstSendFailsAfterWorkerClaimed_jobStaysRunning() throws Exception {
    String repo = newRepo("claimed-then-failed");
    Project project = connect(repo);
    target(
        project, defaultSourceId(project), PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = webhookRun(project, defaultSourceId(project));
    String merge = commit(repo, "merged");
    // The worker claims the job between its commit and the failed send. Its claim is a row update
    // on another connection, as the worker makes it.
    doAnswer(
            invocation -> {
              PublishJob message = invocation.getArgument(2);
              CompletableFuture.runAsync(() ->
                      jdbc.update(
                          "update publish_jobs set status = 'RUNNING' where id = ?",
                          message.jobId()))
                  .join();
              throw new AmqpConnectException(new IOException("broker down"));
            })
        .when(rabbit)
        .convertAndSend(
            eq(Queues.PUBLISH_EXCHANGE), eq(Queues.PUBLISH_ROUTING_KEY), any(PublishJob.class));

    Response response;
    try {
      response = deliver(delivery("pull_request", pullRequest(repo, "closed", true, run, merge)));
    } finally {
      brokerUp();
    }

    assertThat(response.status()).isEqualTo(500);
    String jobId = jobsOf(run).get(0).getId();
    Map<String, Object> row =
        jdbc.queryForMap("select status, finished_at from publish_jobs where id = ?", jobId);
    assertThat(row.get("status")).isEqualTo("RUNNING");
    assertThat(row.get("finished_at")).isNull();
    assertThat(publishFinishedFor(jobId)).isEmpty();
  }

  @Test
  void messageSentOnlyAfterCommit() throws Exception {
    String repo = newRepo("after-commit");
    Project project = connect(repo);
    target(
        project, defaultSourceId(project), PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = webhookRun(project, defaultSourceId(project));
    String merge = commit(repo, "merged");
    List<Boolean> rowVisibleAtSend = new ArrayList<>();
    doAnswer(
            invocation -> {
              PublishJob message = invocation.getArgument(2);
              rowVisibleAtSend.add(jobRowCommitted(message.jobId()));
              return invocation.callRealMethod();
            })
        .when(rabbit)
        .convertAndSend(
            eq(Queues.PUBLISH_EXCHANGE), eq(Queues.PUBLISH_ROUTING_KEY), any(PublishJob.class));

    deliver(delivery("pull_request", pullRequest(repo, "closed", true, run, merge)));

    assertThat(rowVisibleAtSend).containsExactly(true);
    assertSent(jobsOf(run).get(0).getId());
  }

  @Test
  void failedSend_marksJobFailed_andWebhookAnswers500() throws Exception {
    String repo = newRepo("failed-send");
    Project project = connect(repo);
    target(
        project, defaultSourceId(project), PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = webhookRun(project, defaultSourceId(project));
    String merge = commit(repo, "merged");
    doThrow(new AmqpConnectException(new IOException("broker down")))
        .when(rabbit)
        .convertAndSend(
            eq(Queues.PUBLISH_EXCHANGE), eq(Queues.PUBLISH_ROUTING_KEY), any(PublishJob.class));

    Response response;
    try {
      response = deliver(delivery("pull_request", pullRequest(repo, "closed", true, run, merge)));
    } finally {
      // Put the spy back so the send works for the tests after this one.
      doCallRealMethod()
          .when(rabbit)
          .convertAndSend(
              eq(Queues.PUBLISH_EXCHANGE), eq(Queues.PUBLISH_ROUTING_KEY), any(PublishJob.class));
    }

    assertThat(response.status()).isEqualTo(500);
    String jobId = jobsOf(run).get(0).getId();
    // The test thread holds no transaction once the request has returned, so these reads see
    // only what committed.
    Map<String, Object> row =
        jdbc.queryForMap("select status, finished_at from publish_jobs where id = ?", jobId);
    assertThat(row.get("status")).isEqualTo("FAILED");
    assertThat(row.get("finished_at")).isNotNull();
    List<JsonNode> events = publishFinishedFor(jobId);
    assertThat(events).hasSize(1);
    assertThat(events.get(0).get("status").asString()).isEqualTo("FAILED");
    assertThat(events.get(0).get("failureCode").asString()).isEqualTo("INTERNAL");
  }

  /**
   * A job of the run and target that already ended in {@code status}, as a past delivery left it.
   */
  private PublishJobRecord finishedJob(
      GenerationRun run, ProjectPublishTarget target, PublishJobStatus status) {
    PublishJobRecord job = newJob(run, target);
    job.finish(status, null, null, Instant.now());
    return jobs.saveAndFlush(job);
  }

  /** The id of a job in {@code status}. The test expects one such job. */
  private static String idWithStatus(List<PublishJobRecord> rows, PublishJobStatus status) {
    return rows.stream()
        .filter(job -> job.getStatus() == status)
        .map(PublishJobRecord::getId)
        .findFirst()
        .orElseThrow();
  }

  /** Makes every publish send fail, as a down broker does. */
  private void brokerDown() {
    doThrow(new AmqpConnectException(new IOException("broker down")))
        .when(rabbit)
        .convertAndSend(
            eq(Queues.PUBLISH_EXCHANGE), eq(Queues.PUBLISH_ROUTING_KEY), any(PublishJob.class));
  }

  /** Puts the real send back after {@link #brokerDown}, so the later tests can publish. */
  private void brokerUp() {
    doCallRealMethod()
        .when(rabbit)
        .convertAndSend(
            eq(Queues.PUBLISH_EXCHANGE), eq(Queues.PUBLISH_ROUTING_KEY), any(PublishJob.class));
  }

  /** A new repository in the fake VCS, named uniquely so no test sees another's data. */
  private String newRepo(String purpose) {
    String name = purpose + "-" + UUID.randomUUID();
    vcs.createRepo("acme", name, false);
    return "acme/" + name;
  }

  /** A commit on the repository's default branch, which the fake returns as its sha. */
  private String commit(String repo, String message) {
    return vcs.putFile(repo, "file-" + UUID.randomUUID() + ".txt", message, null, message, "main")
        .sha();
  }

  /** A project with a webhook secret, in a fresh organization, with an SDK output. */
  private Project connect(String repo) {
    Project project = newProject(newOrg(), repo);
    project.setWebhookSecretEnc(
        cipher.encrypt(
            SECRET, new SecretContext("projects", "webhook_secret_enc", project.getId())));
    return projects.save(project);
  }

  /** A run the worker has versioned at {@link #VERSION}, on the spec source {@code sourceId}. */
  private GenerationRun webhookRun(Project project, String sourceId) {
    GenerationRun run = newRun(project, sourceId, RunTrigger.WEBHOOK);
    run.setSdkVersion(VERSION);
    return runs.save(run);
  }

  /** A pull_request payload for a run's branch, merged or closed as told. */
  private static Map<String, Object> pullRequest(
      String repo, String action, boolean merged, GenerationRun run, String sha) {
    return Map.of(
        "action", action,
        "repository", Map.of("full_name", repo),
        "pull_request",
            Map.of(
                "merged", merged,
                "merge_commit_sha", sha,
                "head", Map.of("ref", "emitkit/run-" + run.getId())));
  }

  private static Delivery delivery(String event, Map<String, Object> payload) {
    return new Delivery(event, JSON.writeValueAsString(payload), SECRET);
  }

  /** Sends a delivery as GitHub would, with a fresh delivery id and no session. */
  private Response deliver(Delivery delivery) throws Exception {
    byte[] body = delivery.body().getBytes(StandardCharsets.UTF_8);
    MvcResult result =
        mvc.perform(
                post(PATH)
                    .header("X-GitHub-Event", delivery.event())
                    .header("X-GitHub-Delivery", UUID.randomUUID().toString())
                    .header("X-Hub-Signature-256", sign(delivery.signingSecret(), body))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
            .andReturn();
    return new Response(
        result.getResponse().getStatus(), result.getResponse().getContentAsString());
  }

  /** GitHub's X-Hub-Signature-256: {@code sha256=} and the hex HMAC-SHA256 of the raw body. */
  private static String sign(String secret, byte[] body) throws Exception {
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body));
  }
}
