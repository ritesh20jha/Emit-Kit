package dev.emitkit.api.publishing;

import static dev.emitkit.common.flags.FeatureFlag.DIRECT_PUBLISH;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.emitkit.domain.ChangeType;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectPublishTarget;
import dev.emitkit.domain.PublishGenerator;
import dev.emitkit.domain.PublishJobRecord;
import dev.emitkit.domain.PublishJobStatus;
import dev.emitkit.domain.PublishMode;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.domain.SdkVersion;
import dev.emitkit.domain.SpecSource;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

/**
 * PUB-07 task 3: a version lists the newest publish job per registry, so the UI can show where it
 * was published. The list is empty while the flag is off, and each version carries its id and its
 * spec source.
 */
class PUB07VersionStatusIT extends AbstractPublishIT {

  private static final String NPM_URL = "https://www.npmjs.com/package/acme-sdk/v/1.2.0";
  private static final String MAVEN_URL = "https://central.sonatype.com/artifact/acme/sdk";

  @Test
  void versionsIncludePublishStatusPerRegistry() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    ProjectPublishTarget npm =
        target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    newVersion(run, "1.2.0");
    // The winner is inserted first. The loser is inserted after it and backdated, so it has the
    // larger id and only createdAt can pick the winner.
    PublishJobRecord newer = finished(newJob(run, npm), PublishJobStatus.SUCCEEDED, NPM_URL);
    PublishJobRecord older = finished(newJob(run, npm), PublishJobStatus.FAILED, null);
    backdate(older, Duration.ofDays(1));

    listVersions(f, p, src)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].publishes.length()").value(1))
        .andExpect(jsonPath("$[0].publishes[0].registry").value("NPM"))
        .andExpect(jsonPath("$[0].publishes[0].status").value("SUCCEEDED"))
        .andExpect(jsonPath("$[0].publishes[0].jobId").value(newer.getId()))
        .andExpect(jsonPath("$[0].publishes[0].registryUrl").value(NPM_URL));
  }

  @Test
  void versionWithoutJobs_publishesEmpty() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    newVersion(run, "1.0.0");

    listVersions(f, p, src)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].publishes").isEmpty());
  }

  @Test
  void flagOff_publishesEmptyEvenWithJobs() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    ProjectPublishTarget npm =
        target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    newVersion(run, "1.0.0");
    finished(newJob(run, npm), PublishJobStatus.SUCCEEDED, NPM_URL);
    flags.set(DIRECT_PUBLISH, false);

    listVersions(f, p, src)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].publishes").isEmpty());
  }

  @Test
  void newestJobPerRegistry_javaAndKotlinShareMavenCentral() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    ProjectPublishTarget kotlin =
        target(p, src, PublishGenerator.KOTLIN, PublishMode.ON_MERGE, true);
    ProjectPublishTarget java = target(p, src, PublishGenerator.JAVA, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    newVersion(run, "1.0.0");
    // The winner is inserted first; the loser is backdated, so only createdAt can pick the winner.
    PublishJobRecord newerJava = finished(newJob(run, java), PublishJobStatus.SUCCEEDED, MAVEN_URL);
    PublishJobRecord olderKotlin = finished(newJob(run, kotlin), PublishJobStatus.FAILED, null);
    backdate(olderKotlin, Duration.ofDays(1));

    listVersions(f, p, src)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].publishes.length()").value(1))
        .andExpect(jsonPath("$[0].publishes[0].registry").value("MAVEN_CENTRAL"))
        .andExpect(jsonPath("$[0].publishes[0].status").value("SUCCEEDED"))
        .andExpect(jsonPath("$[0].publishes[0].jobId").value(newerJava.getId()))
        .andExpect(jsonPath("$[0].publishes[0].registryUrl").value(MAVEN_URL));
  }

  @Test
  void oneVersion_twoRegistries_listedInRegistryOrder() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    ProjectPublishTarget npm =
        target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    ProjectPublishTarget pypi = target(p, src, PublishGenerator.PYTHON, PublishMode.ON_MERGE, true);
    GenerationRun run = newRun(p, src, RunTrigger.MANUAL);
    newVersion(run, "1.0.0");
    // PyPI is inserted first, so the response order cannot come from insertion order.
    PublishJobRecord pypiJob = finished(newJob(run, pypi), PublishJobStatus.SUCCEEDED, null);
    PublishJobRecord npmJob = finished(newJob(run, npm), PublishJobStatus.FAILED, null);

    listVersions(f, p, src)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].publishes.length()").value(2))
        .andExpect(jsonPath("$[0].publishes[0].registry").value("NPM"))
        .andExpect(jsonPath("$[0].publishes[0].status").value("FAILED"))
        .andExpect(jsonPath("$[0].publishes[0].jobId").value(npmJob.getId()))
        .andExpect(jsonPath("$[0].publishes[1].registry").value("PYPI"))
        .andExpect(jsonPath("$[0].publishes[1].status").value("SUCCEEDED"))
        .andExpect(jsonPath("$[0].publishes[1].jobId").value(pypiJob.getId()));
  }

  @Test
  void jobsOfAnotherVersion_notMixed() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    String src = defaultSourceId(p);
    ProjectPublishTarget npm =
        target(p, src, PublishGenerator.TYPESCRIPT, PublishMode.ON_MERGE, true);
    ProjectPublishTarget pypi = target(p, src, PublishGenerator.PYTHON, PublishMode.ON_MERGE, true);
    GenerationRun first = newRun(p, src, RunTrigger.MANUAL);
    GenerationRun second = newRun(p, src, RunTrigger.MANUAL);
    newVersion(first, "1.0.0");
    newVersion(second, "2.0.0");
    PublishJobRecord npmJob = finished(newJob(first, npm), PublishJobStatus.SUCCEEDED, NPM_URL);
    PublishJobRecord pypiJob = finished(newJob(second, pypi), PublishJobStatus.FAILED, null);

    listVersions(f, p, src)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(2))
        .andExpect(jsonPath("$[0].version").value("2.0.0"))
        .andExpect(jsonPath("$[0].publishes.length()").value(1))
        .andExpect(jsonPath("$[0].publishes[0].registry").value("PYPI"))
        .andExpect(jsonPath("$[0].publishes[0].jobId").value(pypiJob.getId()))
        .andExpect(jsonPath("$[1].version").value("1.0.0"))
        .andExpect(jsonPath("$[1].publishes.length()").value(1))
        .andExpect(jsonPath("$[1].publishes[0].registry").value("NPM"))
        .andExpect(jsonPath("$[1].publishes[0].jobId").value(npmJob.getId()));
  }

  @Test
  void versionCarriesIdAndSpecSourceId() throws Exception {
    Fixture f = newOrg();
    Project p = project(f);
    SpecSource billing = billingSource(p);
    GenerationRun run = newRun(p, billing.getId(), RunTrigger.MANUAL);
    // The fill trigger would use the default source, so the version names its own.
    SdkVersion version =
        new SdkVersion(null, p.getId(), "1.0.0", run.getId(), ChangeType.MINOR, "", null);
    version.setSpecSourceId(billing.getId());
    sdkVersions.saveAndFlush(version);

    listVersions(f, p, billing.getId())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].id").value(version.getId()))
        .andExpect(jsonPath("$[0].specSourceId").value(billing.getId()));
  }

  private Project project(Fixture f) {
    return newProject(f, "acme/" + UUID.randomUUID());
  }

  private ResultActions listVersions(Fixture f, Project p, String specSourceId) throws Exception {
    return mvc.perform(
        get("/api/v1/projects/{id}/versions", p.getId())
            .param("specSource", specSourceId)
            .with(signedInAs(f.admin())));
  }

  /** Marks the job as ended with the given outcome, and returns it. */
  private PublishJobRecord finished(
      PublishJobRecord job, PublishJobStatus status, @Nullable String registryUrl) {
    job.finish(status, registryUrl, null, Instant.now());
    return jobs.saveAndFlush(job);
  }

  /** Moves the job's creation time back, so the test controls which job is the newest. */
  private void backdate(PublishJobRecord job, Duration age) {
    jdbc.update(
        "update publish_jobs set created_at = ? where id = ?",
        Timestamp.from(Instant.now().minus(age)),
        job.getId());
  }
}
