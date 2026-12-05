package dev.emitkit.vcs;

/**
 * A file changed by a pull request. {@code status} is GitHub's value: {@code added}, {@code
 * modified}, {@code removed}, {@code renamed}, and also {@code copied}, {@code changed} or {@code
 * unchanged}. The old path of a rename is not kept. GitHub's files API returns at most 3000 files.
 */
public record PullRequestFile(String path, String status) {}
