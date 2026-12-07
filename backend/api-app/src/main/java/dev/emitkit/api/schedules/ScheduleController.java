package dev.emitkit.api.schedules;

import dev.emitkit.api.auth.CurrentUser;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.flags.RequiresFlag;
import dev.emitkit.common.flags.FeatureFlag;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The cron schedule of a spec source, and the preview of a cron expression. */
@RestController
@Tag(name = "Schedules", description = "Cron schedules that start a run of a spec source.")
public class ScheduleController {

  private final ScheduleService schedules;

  public ScheduleController(ScheduleService schedules) {
    this.schedules = schedules;
  }

  @GetMapping("/api/v1/spec-sources/{sid}/schedule")
  @RequiresFlag(FeatureFlag.SCHEDULES)
  @Operation(summary = "Read the schedule of a spec source")
  public ScheduleResponse getSchedule(@PathVariable("sid") String sid) {
    return schedules.get(sid);
  }

  @PutMapping("/api/v1/spec-sources/{sid}/schedule")
  @RequiresFlag(FeatureFlag.SCHEDULES)
  @Operation(summary = "Create or replace the schedule of a spec source")
  public ScheduleResponse putSchedule(
      @PathVariable("sid") String sid,
      @Valid @RequestBody ScheduleRequest request,
      @CurrentUser EmitKitUser user) {
    return schedules.put(sid, request, user.userId());
  }

  @DeleteMapping("/api/v1/spec-sources/{sid}/schedule")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @RequiresFlag(FeatureFlag.SCHEDULES)
  @Operation(summary = "Remove the schedule of a spec source")
  public void deleteSchedule(@PathVariable("sid") String sid) {
    schedules.delete(sid);
  }

  @GetMapping("/api/v1/schedules/preview")
  @Operation(summary = "Preview the next five fire times of a cron expression")
  public SchedulePreviewResponse preview(
      @RequestParam("cron") String cron,
      @RequestParam("timezone") String timezone,
      @CurrentUser EmitKitUser user) {
    return schedules.preview(cron, timezone, user.userId());
  }
}
