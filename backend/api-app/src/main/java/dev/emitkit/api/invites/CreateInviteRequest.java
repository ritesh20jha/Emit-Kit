package dev.emitkit.api.invites;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import dev.emitkit.domain.Role;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** The person to invite and the role they get on accept. The email is stored lower-case. */
public record CreateInviteRequest(
    @Schema(requiredMode = REQUIRED) @NotBlank @Email @Size(max = 255) String email,
    @Schema(requiredMode = REQUIRED) @NotNull Role role) {}
