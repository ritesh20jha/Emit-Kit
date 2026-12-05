package dev.emitkit.vcs;

/**
 * A file changed by a pull request. {@code status} is GitHub's value: added, modified, removed or
 * renamed.
 */
public record PullRequestFile(String path, String status) {}
