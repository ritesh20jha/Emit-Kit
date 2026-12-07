package dev.emitkit.api.audit;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import dev.emitkit.domain.AuditActorType;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** One audit row as the audit query API returns it. */
public record AuditEventView(
    @Schema(requiredMode = REQUIRED) String id,
    @Schema(requiredMode = REQUIRED) Instant createdAt,
    @Schema(requiredMode = REQUIRED) AuditActorType actorType,
    @Schema(
            requiredMode = REQUIRED,
            types = {"string", "null"})
        @Nullable String actorId,
    @Schema(requiredMode = REQUIRED) String action,
    @Schema(
            requiredMode = REQUIRED,
            types = {"string", "null"})
        @Nullable String targetType,
    @Schema(
            requiredMode = REQUIRED,
            types = {"string", "null"})
        @Nullable String targetId,
    @Schema(requiredMode = REQUIRED) Map<String, Object> metadata,
    @Schema(
            requiredMode = REQUIRED,
            types = {"string", "null"})
        @Nullable String ip,
    @Schema(
            requiredMode = REQUIRED,
            types = {"string", "null"})
        @Nullable String userAgent) {}
