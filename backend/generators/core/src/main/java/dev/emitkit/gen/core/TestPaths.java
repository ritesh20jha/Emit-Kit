package dev.emitkit.gen.core;

/**
 * Recognises the generated test files of each SDK by their output path, so the pipeline can tell
 * tests apart from the code they exercise.
 */
public final class TestPaths {

  private TestPaths() {}

  /**
   * Whether an output-relative path is a generated test file: the TypeScript, Python, Java, C# and
   * Kotlin test directories, or a Go file ending in {@code _test.go} under {@code sdk/go/}.
   */
  public static boolean isTestFile(String outputDirRelativePath) {
    String path = outputDirRelativePath;
    return path.startsWith("sdk/typescript/test/")
        || path.startsWith("sdk/python/tests/")
        || path.startsWith("sdk/java/src/test/")
        || path.startsWith("sdk/csharp/tests/")
        || path.startsWith("sdk/kotlin/src/test/")
        || (path.startsWith("sdk/go/") && path.endsWith("_test.go"));
  }
}
