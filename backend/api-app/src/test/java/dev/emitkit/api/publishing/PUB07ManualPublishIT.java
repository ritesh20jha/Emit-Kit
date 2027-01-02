package dev.emitkit.api.publishing;

import static dev.emitkit.common.flags.FeatureFlag.API_TOKENS;
import static dev.emitkit.common.flags.FeatureFlag.DIRECT_PUBLISH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.emitkit.common.id.Ids;
import dev.emitkit.common.messaging.PublishJob;
import dev.emitkit.common.messaging.Queues;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectPublishTarget;
import dev.emitkit.domain.PublishGenerator;
import dev.emitkit.domain.PublishJobRecord;
import dev.emitkit.domain.PublishJobStatus;
import dev.emitkit.domain.PublishMode;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.domain.SdkVersion;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.node.ObjectNode;

/**
 * PUB-07 task 2: a user queues a manual publish of a version, or reads a publish job and its log. A
 * job that is already active for its run and target is returned, not queued again. Behind {@code
 * DIRECT_PUBLISH}: every endpoint answers 404 when the flag is off. API tokens may read but not
 * publish.
 */
class PUB07ManualPublishIT extends AbstractPublishIT {

  @Autowired private PlatformTransactionManager transactions;

  private static final String PUBLISH = "/api/v1/versions/{vid}/publish";
  private static final String JOB = "/api/v1/publish-jobs/{jid}";
  private static final String LOG = "/api/v1/publish-jobs/{jid}/log";
  private static final String VERSION_NOT_FOUND = "version not found";
  private static final String JOB_NOT_FOUND = "publish job not found";
  private static final String LOG_NOT_FOUND = "publish log not found";
  private static final String TOKEN_CANNOT_PUBLISH = "API tokens cannot publish packages";

  // ---- publish a version -------------------------------------------------------------------

  @Test
  void manualPublish_withoutTargetIds_queuesEveryEnabledTargetOfSource() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    ProjectPublishTarget npm =
        target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    ProjectPublishTarget pypi = target(p, src, PublishGenerator.PYTHON, PublishMode.MANUAL, true);
    target(p, src, PublishGenerator.JAVA, PublishMode.MANUAL, false);
    target(p, billingSource(p).getId(), PublishGenerator.KOTLIN, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    SdkVersion version = newVersion(run, "1.0.0");

    MvcResult result =
        publish(version.getId(), signedInAs(f.admin()), "{}")
            .andExpect(status().isAccepted())
            .andReturn();

    List<String> expected = List.of(npm.getId(), pypi.getId()).stream().sorted().toList();
    assertThat(targetIdsOf(result)).containsExactlyElementsOf(expected);
    assertThat(jobsOf(run))
        .extracting(PublishJobRecord::getTargetId)
        .containsExactlyInAnyOrder(npm.getId(), pypi.getId());
    assertSent(jobIdsOf(result).toArray(String[]::new));
  }

  @Test
  void noBody_queuesEveryEnabledTarget() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    ProjectPublishTarget npm =
        target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    ProjectPublishTarget pypi = target(p, src, PublishGenerator.PYTHON, PublishMode.MANUAL, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    SdkVersion version = newVersion(run, "1.0.0");

    MvcResult result =
        publish(version.getId(), signedInAs(f.admin()), null)
            .andExpect(status().isAccepted())
            .andReturn();

    assertThat(jobsOf(run))
        .extracting(PublishJobRecord::getTargetId)
        .containsExactlyInAnyOrder(npm.getId(), pypi.getId());
    assertSent(jobIdsOf(result).toArray(String[]::new));
  }

  @Test
  void manualPublish_targetOfOtherSource_400AndNothingWritten() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    target(p, src, PublishGenerator.PYTHON, PublishMode.ON_MERGE, true);
    ProjectPublishTarget billing =
        target(
            p, billingSource(p).getId(), PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    SdkVersion version = newVersion(run, "1.0.0");

    publish(version.getId(), signedInAs(f.admin()), targetIdsBody(billing.getId()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

    assertThat(jobsOf(run)).isEmpty();
    assertSent();
  }

  @Test
  void disabledTargetId_400AndNothingWritten() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    target(p, src, PublishGenerator.PYTHON, PublishMode.ON_MERGE, true);
    ProjectPublishTarget disabled =
        target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.MANUAL, false);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    SdkVersion version = newVersion(run, "1.0.0");

    publish(version.getId(), signedInAs(f.admin()), targetIdsBody(disabled.getId()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

    assertThat(jobsOf(run)).isEmpty();
    assertSent();
  }

  @Test
  void emptyTargetIds_400AndNothingWritten() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    SdkVersion version = newVersion(run, "1.0.0");

    publish(version.getId(), signedInAs(f.admin()), "{\"targetIds\":[]}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

    assertThat(jobsOf(run)).isEmpty();
    assertSent();
  }

  @Test
  void duplicateTargetIds_oneJob() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    ProjectPublishTarget npm =
        target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    SdkVersion version = newVersion(run, "1.0.0");

    MvcResult result =
        publish(version.getId(), signedInAs(f.admin()), targetIdsBody(npm.getId(), npm.getId()))
            .andExpect(status().isAccepted())
            .andReturn();

    assertThat(jobIdsOf(result)).hasSize(1);
    assertThat(jobsOf(run)).hasSize(1);
    assertSent(jobsOf(run).get(0).getId());
  }

  @Test
  void manualPublish_jobAlreadyQueued_returnsExistingJob() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    ProjectPublishTarget npm =
        target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    SdkVersion version = newVersion(run, "1.0.0");
    PublishJobRecord existing = newJob(run, npm);

    MvcResult result =
        publish(version.getId(), signedInAs(f.admin()), targetIdsBody(npm.getId()))
            .andExpect(status().isAccepted())
            .andReturn();

    assertThat(jobIdsOf(result)).containsExactly(existing.getId());
    assertThat(jobsOf(run)).hasSize(1);
  }

  @Test
  void republish_afterSucceeded_queuesNewJob() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    ProjectPublishTarget npm =
        target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    SdkVersion version = newVersion(run, "1.0.0");
    PublishJobRecord earlier = newJob(run, npm);
    earlier.finish(
        PublishJobStatus.SUCCEEDED, "https://registry.example.com/pkg", null, Instant.now());
    jobs.saveAndFlush(earlier);

    MvcResult result =
        publish(version.getId(), signedInAs(f.admin()), targetIdsBody(npm.getId()))
            .andExpect(status().isAccepted())
            .andReturn();

    String created = jobIdsOf(result).get(0);
    assertThat(created).isNotEqualTo(earlier.getId());
    assertThat(jobsOf(run))
        .filteredOn(job -> job.getId().equals(created))
        .singleElement()
        .satisfies(job -> assertThat(job.getStatus()).isEqualTo(PublishJobStatus.QUEUED));
    assertThat(jobs.findById(earlier.getId()).orElseThrow().getStatus())
        .isEqualTo(PublishJobStatus.SUCCEEDED);
    assertSent(created);
  }

  @Test
  void queuedJob_messageSentAgain() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    ProjectPublishTarget npm =
        target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    SdkVersion version = newVersion(run, "1.0.0");
    PublishJobRecord queued = newJob(run, npm);

    MvcResult result =
        publish(version.getId(), signedInAs(f.admin()), targetIdsBody(npm.getId()))
            .andExpect(status().isAccepted())
            .andReturn();

    assertThat(jobIdsOf(result)).containsExactly(queued.getId());
    assertSent(queued.getId());
  }

  @Test
  void runningJob_returnedWithoutMessage() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    ProjectPublishTarget npm =
        target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    SdkVersion version = newVersion(run, "1.0.0");
    PublishJobRecord running = newJob(run, npm);
    running.markRunning();
    jobs.saveAndFlush(running);

    MvcResult result =
        publish(version.getId(), signedInAs(f.admin()), targetIdsBody(npm.getId()))
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.jobs[0].status").value("RUNNING"))
            .andReturn();

    assertThat(jobIdsOf(result)).containsExactly(running.getId());
    assertThat(jobsOf(run)).hasSize(1);
    assertSent();
  }

  @Test
  void concurrentManualPublish_insertsOneJob() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    ProjectPublishTarget npm =
        target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    SdkVersion version = newVersion(run, "1.0.0");
    CountDownLatch locked = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(3);
    try {
      // A transaction holds the run row lock, so both publishes must queue behind it. They
      // start only after the holder has the lock, and the holder commits only once both are
      // blocked on it. Without the run lock they would not block, and the test would time out.
      Future<?> holder =
          pool.submit(() ->
              new TransactionTemplate(transactions)
                  .executeWithoutResult(status -> {
                    runs.findByIdForUpdate(run.getId());
                    locked.countDown();
                    await(release);
                  }));
      await(locked);
      List<Future<String>> answers = new ArrayList<>();
      for (int i = 0; i < 2; i++) {
        Callable<String> publishOnce =
            () -> {
              MvcResult result =
                  publish(version.getId(), signedInAs(f.admin()), targetIdsBody(npm.getId()))
                      .andExpect(status().isAccepted())
                      .andReturn();
              return jobIdsOf(result).get(0);
            };
        answers.add(pool.submit(publishOnce));
      }
      awaitWaitingOn("generation_runs", 2);
      release.countDown();
      holder.get(WAIT_SECONDS, TimeUnit.SECONDS);

      List<String> ids = new ArrayList<>();
      for (Future<String> answer : answers) {
        ids.add(answer.get(WAIT_SECONDS, TimeUnit.SECONDS));
      }
      List<PublishJobRecord> rows = jobsOf(run);
      assertThat(rows).hasSize(1);
      assertThat(rows.get(0).getStatus()).isEqualTo(PublishJobStatus.QUEUED);
      assertThat(ids).containsExactly(rows.get(0).getId(), rows.get(0).getId());
    } finally {
      release.countDown();
      shutdown(pool);
    }
  }

  @Test
  void queuedJob_resendFails_answers500AndLeavesJobQueued() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    ProjectPublishTarget npm =
        target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    SdkVersion version = newVersion(run, "1.0.0");
    PublishJobRecord queued = newJob(run, npm);
    doThrow(new AmqpConnectException(new IOException("broker down")))
        .when(rabbit)
        .convertAndSend(
            eq(Queues.PUBLISH_EXCHANGE), eq(Queues.PUBLISH_ROUTING_KEY), any(PublishJob.class));

    try {
      publish(version.getId(), signedInAs(f.admin()), targetIdsBody(npm.getId()))
          .andExpect(status().isInternalServerError())
          .andExpect(jsonPath("$.code").value("INTERNAL"));
    } finally {
      // Put the spy back so the send works for the tests after this one.
      doCallRealMethod()
          .when(rabbit)
          .convertAndSend(
              eq(Queues.PUBLISH_EXCHANGE), eq(Queues.PUBLISH_ROUTING_KEY), any(PublishJob.class));
    }

    // The test thread holds no transaction once the request has returned, so these reads see
    // only what committed. The failed re-send must not have touched the job.
    Map<String, Object> row =
        jdbc.queryForMap(
            "select status, finished_at from publish_jobs where id = ?", queued.getId());
    assertThat(row.get("status")).isEqualTo("QUEUED");
    assertThat(row.get("finished_at")).isNull();
    assertThat(publishFinishedFor(queued.getId())).isEmpty();
    assertSent(queued.getId());
  }

  @Test
  void viewerRole_returns403AndNothingWritten() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    SdkVersion version = newVersion(run, "1.0.0");

    publish(version.getId(), signedInAs(f.viewer()), null)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("FORBIDDEN"));

    assertThat(jobsOf(run)).isEmpty();
    assertSent();
  }

  @Test
  void versionOfOtherOrg_returns404AndNothingWritten() throws Exception {
    Fixture mine = newOrg();
    Fixture other = newOrg();
    Project theirs = project(other);
    String src = defaultSourceId(theirs);
    target(theirs, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(theirs, src, RunTrigger.MANUAL);
    SdkVersion version = newVersion(run, "1.0.0");

    publish(version.getId(), signedInAs(mine.admin()), null)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value(VERSION_NOT_FOUND));

    assertThat(jobsOf(run)).isEmpty();
    assertSent();
  }

  // ---- API tokens --------------------------------------------------------------------------

  @Test
  void apiToken_cannotPublish_403() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    SdkVersion version = newVersion(run, "1.0.0");
    flags.set(API_TOKENS, true);
    String bearer = apiToken(f.org(), f.admin(), "runs:trigger");

    publishWithToken(version.getId(), bearer, null)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("FORBIDDEN"))
        .andExpect(jsonPath("$.detail").value(TOKEN_CANNOT_PUBLISH));

    assertThat(jobsOf(run)).isEmpty();
    assertSent();
  }

  @Test
  void apiToken_foreignVersion_404() throws Exception {
    Fixture owner = newOrg();
    Fixture caller = newOrg();
    Project p = project(owner);
    String src = defaultSourceId(p);
    target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    SdkVersion version = newVersion(run, "1.0.0");
    flags.set(API_TOKENS, true);
    String bearer = apiToken(caller.org(), caller.admin(), "runs:trigger");

    publishWithToken(version.getId(), bearer, null)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value(VERSION_NOT_FOUND));

    assertThat(jobsOf(run)).isEmpty();
    assertSent();
  }

  // ---- read a job and its log --------------------------------------------------------------

  @Test
  void jobGet_returnsStatusAndRegistryUrl() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    ProjectPublishTarget npm =
        target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    PublishJobRecord job = newJob(run, npm);
    job.finish(PublishJobStatus.SUCCEEDED, "https://registry.example.com/pkg", null, Instant.now());
    jobs.saveAndFlush(job);

    mvc.perform(get(JOB, job.getId()).with(signedInAs(f.editor())))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(job.getId()))
        .andExpect(jsonPath("$.runId").value(run.getId()))
        .andExpect(jsonPath("$.targetId").value(npm.getId()))
        .andExpect(jsonPath("$.generator").value("TYPESCRIPT"))
        .andExpect(jsonPath("$.registry").value("NPM"))
        .andExpect(jsonPath("$.status").value("SUCCEEDED"))
        .andExpect(jsonPath("$.registryUrl").value("https://registry.example.com/pkg"))
        .andExpect(jsonPath("$.createdAt").isNotEmpty())
        .andExpect(jsonPath("$.finishedAt").isNotEmpty());
  }

  @Test
  void runsReadToken_canReadJobAndLog() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    ProjectPublishTarget npm =
        target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    PublishJobRecord job = newJob(run, npm);
    job.finish(PublishJobStatus.FAILED, null, "logs/token.txt", Instant.now());
    jobs.saveAndFlush(job);
    String text = "read with a runs:read token\n";
    storage.objects.put("logs/token.txt", text.getBytes(StandardCharsets.UTF_8));
    flags.set(API_TOKENS, true);
    String bearer = apiToken(f.org(), f.admin(), "runs:read");

    mvc.perform(get(JOB, job.getId()).header(HttpHeaders.AUTHORIZATION, bearer))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(job.getId()))
        .andExpect(jsonPath("$.status").value("FAILED"));
    MvcResult started =
        mvc.perform(get(LOG, job.getId()).header(HttpHeaders.AUTHORIZATION, bearer))
            .andExpect(request().asyncStarted())
            .andReturn();
    mvc.perform(asyncDispatch(started))
        .andExpect(status().isOk())
        .andExpect(content().string(text));
  }

  @Test
  void jobOfOtherOrg_returns404() throws Exception {
    Fixture mine = newOrg();
    Fixture other = newOrg();
    Project theirs = project(other);
    String src = defaultSourceId(theirs);
    ProjectPublishTarget npm =
        target(theirs, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(theirs, src, RunTrigger.MANUAL);
    PublishJobRecord job = newJob(run, npm);
    job.finish(PublishJobStatus.FAILED, null, "logs/theirs.txt", Instant.now());
    jobs.saveAndFlush(job);
    storage.objects.put("logs/theirs.txt", "secret".getBytes(StandardCharsets.UTF_8));

    getJob(job.getId(), signedInAs(mine.admin()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value(JOB_NOT_FOUND));
    getLog(job.getId(), signedInAs(mine.admin()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value(JOB_NOT_FOUND));
  }

  @Test
  void jobLog_returnsStoredText() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    ProjectPublishTarget npm =
        target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    PublishJobRecord job = newJob(run, npm);
    job.finish(PublishJobStatus.FAILED, null, "logs/pub.txt", Instant.now());
    jobs.saveAndFlush(job);
    String text = "first line\nsecond line, caf\u00e9\n";
    storage.objects.put("logs/pub.txt", text.getBytes(StandardCharsets.UTF_8));

    MvcResult started =
        getLog(job.getId(), signedInAs(f.admin())).andExpect(request().asyncStarted()).andReturn();
    mvc.perform(asyncDispatch(started))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "text/plain;charset=UTF-8"))
        .andExpect(content().string(text));
  }

  @Test
  void jobLog_streamIsClosedAfterTheResponse() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    ProjectPublishTarget npm =
        target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    PublishJobRecord job = newJob(run, npm);
    job.finish(PublishJobStatus.FAILED, null, "logs/closed.txt", Instant.now());
    jobs.saveAndFlush(job);
    storage.objects.put("logs/closed.txt", "text".getBytes(StandardCharsets.UTF_8));
    int openBefore = storage.openStreams.get();

    MvcResult started =
        getLog(job.getId(), signedInAs(f.admin())).andExpect(request().asyncStarted()).andReturn();
    mvc.perform(asyncDispatch(started)).andExpect(content().string("text"));

    assertThat(storage.openStreams.get()).isEqualTo(openBefore);
  }

  @Test
  void jobLog_missingLogRef_returns404() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    ProjectPublishTarget npm =
        target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    PublishJobRecord job = newJob(run, npm);

    getLog(job.getId(), signedInAs(f.admin()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value(LOG_NOT_FOUND));
  }

  @Test
  void jobLog_missingObject_returns404() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    ProjectPublishTarget npm =
        target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    PublishJobRecord job = newJob(run, npm);
    job.finish(PublishJobStatus.FAILED, null, "logs/gone.txt", Instant.now());
    jobs.saveAndFlush(job);

    getLog(job.getId(), signedInAs(f.admin()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value(LOG_NOT_FOUND));
  }

  // ---- flag, and the shape of a not-found answer -------------------------------------------

  @Test
  void flagOff_returns404OnEveryEndpoint() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    ProjectPublishTarget npm =
        target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    SdkVersion version = newVersion(run, "1.0.0");
    PublishJobRecord job = newJob(run, npm);
    job.finish(PublishJobStatus.FAILED, null, "logs/off.txt", Instant.now());
    jobs.saveAndFlush(job);
    flags.set(DIRECT_PUBLISH, false);

    publish(version.getId(), signedInAs(f.admin()), null)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value(VERSION_NOT_FOUND));
    getJob(job.getId(), signedInAs(f.admin()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value(JOB_NOT_FOUND));
    getLog(job.getId(), signedInAs(f.admin()))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value(JOB_NOT_FOUND));
    assertThat(jobsOf(run)).extracting(PublishJobRecord::getId).containsExactly(job.getId());
    assertSent();
  }

  @Test
  void notFoundAnswers_areIdenticalForMissingForeignAndFlagOff() throws Exception {
    Fixture mine = newOrg();
    Fixture other = newOrg();
    Project p = project(mine);
    String src = defaultSourceId(p);
    ProjectPublishTarget npm =
        target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    SdkVersion version = newVersion(run, "1.0.0");
    PublishJobRecord job = newJob(run, npm);
    job.finish(PublishJobStatus.FAILED, null, "logs/same.txt", Instant.now());
    jobs.saveAndFlush(job);

    Project theirs = project(other);
    String theirSrc = defaultSourceId(theirs);
    ProjectPublishTarget theirTarget =
        target(theirs, theirSrc, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun theirRun = newRun(theirs, theirSrc, RunTrigger.MANUAL);
    SdkVersion theirVersion = newVersion(theirRun, "1.0.0");
    PublishJobRecord theirJob = newJob(theirRun, theirTarget);

    String missingJob = Ids.newUlid();
    String missingVersion = Ids.newUlid();
    RequestPostProcessor admin = signedInAs(mine.admin());

    String jobMissing = bodyOf(getJob(missingJob, admin), 404);
    String jobForeign = bodyOf(getJob(theirJob.getId(), admin), 404);
    String versionMissing = bodyOf(publish(missingVersion, admin, null), 404);
    String versionForeign = bodyOf(publish(theirVersion.getId(), admin, null), 404);
    String logMissing = bodyOf(getLog(missingJob, admin), 404);
    String logForeign = bodyOf(getLog(theirJob.getId(), admin), 404);

    flags.set(DIRECT_PUBLISH, false);
    String jobFlagOff = bodyOf(getJob(job.getId(), admin), 404);
    String versionFlagOff = bodyOf(publish(version.getId(), admin, null), 404);
    String logFlagOff = bodyOf(getLog(job.getId(), admin), 404);

    assertThat(jobForeign).isEqualTo(jobMissing);
    assertThat(jobFlagOff).isEqualTo(jobMissing);
    assertThat(versionForeign).isEqualTo(versionMissing);
    assertThat(versionFlagOff).isEqualTo(versionMissing);
    assertThat(logForeign).isEqualTo(logMissing);
    assertThat(logFlagOff).isEqualTo(logMissing);
  }

  // ---- helpers -----------------------------------------------------------------------------

  /** A project of a fresh organization, with a repository name nobody else uses. */
  private Project project(Fixture f) {
    return newProject(f, "acme/" + UUID.randomUUID());
  }

  /** The body that names the given target ids. */
  private static String targetIdsBody(String... ids) {
    return JSON.writeValueAsString(Map.of("targetIds", List.of(ids)));
  }

  private ResultActions publish(String versionId, RequestPostProcessor who, @Nullable String body)
      throws Exception {
    MockHttpServletRequestBuilder request = post(PUBLISH, versionId).with(csrf()).with(who);
    return mvc.perform(withBody(request, body));
  }

  private ResultActions publishWithToken(String versionId, String bearer, @Nullable String body)
      throws Exception {
    MockHttpServletRequestBuilder request =
        post(PUBLISH, versionId).header(HttpHeaders.AUTHORIZATION, bearer);
    return mvc.perform(withBody(request, body));
  }

  private static MockHttpServletRequestBuilder withBody(
      MockHttpServletRequestBuilder request, @Nullable String body) {
    return body == null ? request : request.contentType(MediaType.APPLICATION_JSON).content(body);
  }

  private ResultActions getJob(String jobId, RequestPostProcessor who) throws Exception {
    return mvc.perform(get(JOB, jobId).with(who));
  }

  private ResultActions getLog(String jobId, RequestPostProcessor who) throws Exception {
    return mvc.perform(get(LOG, jobId).with(who));
  }

  /**
   * The body of a response that must have this status, without its {@code instance}. The instance
   * is the request path, which holds the id asked for, so it is the one part that may differ.
   */
  private static String bodyOf(ResultActions actions, int status) throws Exception {
    String body =
        actions.andExpect(status().is(status)).andReturn().getResponse().getContentAsString();
    ObjectNode problem = (ObjectNode) JSON.readTree(body);
    problem.remove("instance");
    return problem.toString();
  }

  /**
   * Waits, bounded, until {@code count} backends are blocked on a lock while they run a statement
   * on {@code table}. A timeout fails the test instead of hanging it.
   */
  private void awaitWaitingOn(String table, int count) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
    while (waitingOn(table) < count) {
      if (System.nanoTime() > deadline) {
        throw new AssertionError(
            "fewer than "
                + count
                + " backends waited on "
                + table
                + " within "
                + WAIT_SECONDS
                + "s");
      }
      Thread.sleep(20);
    }
  }

  private int waitingOn(String table) {
    return jdbc.queryForObject(
        "select count(*) from pg_stat_activity where wait_event_type = 'Lock' and query ilike ?",
        Integer.class,
        "%" + table + "%");
  }

  /** The target ids of a publish response, in the order the response lists them. */
  private List<String> targetIdsOf(MvcResult result) throws Exception {
    List<String> ids = new ArrayList<>();
    json(result.getResponse().getContentAsString())
        .get("jobs")
        .forEach(job -> ids.add(job.get("targetId").asString()));
    return ids;
  }

  /** The job ids of a publish response, in the order the response lists them. */
  private List<String> jobIdsOf(MvcResult result) throws Exception {
    List<String> ids = new ArrayList<>();
    json(result.getResponse().getContentAsString())
        .get("jobs")
        .forEach(job -> ids.add(job.get("id").asString()));
    return ids;
  }
}
