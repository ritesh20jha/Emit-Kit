package dev.emitkit.api.publishing;

import dev.emitkit.api.flags.RequiresFlag;
import dev.emitkit.common.flags.FeatureFlag;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * Manual publishes of a version, and the jobs they queue. Behind {@code DIRECT_PUBLISH}: every
 * endpoint answers 404 when the flag is off for the job's or version's organization.
 */
@RestController
@RequiresFlag(FeatureFlag.DIRECT_PUBLISH)
@Tag(name = "Publishing", description = "Registry credentials used to publish generated SDKs.")
public class PublishController {

  private final PublishJobService jobs;

  public PublishController(PublishJobService jobs) {
    this.jobs = jobs;
  }

  @PostMapping("/api/v1/versions/{vid}/publish")
  @ApiResponse(
      responseCode = "202",
      description = "The jobs of the publish: new ones queued, or the active ones already there")
  @Operation(
      summary =
          "Queue a publish of a version to its spec source's targets; an active job is returned"
              + " instead of a new one")
  public ResponseEntity<PublishJobList> publishVersion(
      @PathVariable("vid") String vid,
      @RequestBody(required = false) @Nullable PublishVersionRequest request) {
    List<String> targetIds = request == null ? null : request.targetIds();
    return ResponseEntity.status(HttpStatus.ACCEPTED).body(jobs.publishVersion(vid, targetIds));
  }

  @GetMapping("/api/v1/publish-jobs/{jid}")
  @Operation(summary = "Read a publish job and its status")
  public PublishJobResponse getPublishJob(@PathVariable("jid") String jid) {
    return jobs.job(jid);
  }

  @GetMapping("/api/v1/publish-jobs/{jid}/log")
  @ApiResponse(
      responseCode = "200",
      description = "The stored log of the publish job, as UTF-8 text",
      content = @Content(mediaType = "text/plain", schema = @Schema(type = "string")))
  @Operation(summary = "Download the log of a publish job")
  public ResponseEntity<StreamingResponseBody> getPublishJobLog(@PathVariable("jid") String jid) {
    // Opened before the body is returned, so a missing log is a problem response.
    InputStream log = jobs.log(jid);
    StreamingResponseBody body =
        out -> {
          try (log) {
            log.transferTo(out);
          }
        };
    return ResponseEntity.ok()
        .contentType(new MediaType(MediaType.TEXT_PLAIN, StandardCharsets.UTF_8))
        .body(body);
  }
}
