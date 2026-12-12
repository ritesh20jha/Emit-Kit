package dev.emitkit.api.orgs;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * The result of removing a member. {@code willReturnOnSync} is true when the member came from
 * GitHub sync and GitHub still lists the organization for them, so the next sync adds them back.
 *
 * @param willReturnOnSync whether the next GitHub sync will restore the removed membership
 */
public record RemoveMemberResponse(@Schema(requiredMode = REQUIRED) boolean willReturnOnSync) {}
