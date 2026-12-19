package dev.emitkit.gen.compile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.emitkit.gen.core.FileKind;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.PackageNames;
import dev.emitkit.gen.core.fixtures.FixtureSpecs;
import dev.emitkit.gen.reactquery.ReactQueryGenerator;
import dev.emitkit.gen.typescriptsdk.TypeScriptSdkGenerator;
import dev.emitkit.gen.typescriptsdk.TypeScriptSdkNames;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Type-checks the generated React Query package against the real generated TypeScript SDK using
 * {@code tsc --strict} inside the toolchain image. Skips when the image is missing unless {@code
 * compile-tests.required} is true.
 */
class ReactQueryCompileIT {

  private static final String OVERLAY_TSCONFIG =
      """
      {
        "compilerOptions": {
          "target": "ES2022",
          "module": "NodeNext",
          "moduleResolution": "NodeNext",
          "strict": true,
          "noEmit": true,
          "skipLibCheck": true,
          "paths": { "<SDK_PACKAGE>": ["../typescript/src/index.ts"] }
        },
        "include": ["src", "shims"]
      }
      """;

  private static final GeneratedFile TANSTACK_SHIM =
      new GeneratedFile(
          ".emitkit/sdk/typescript-react-query/shims/tanstack.d.ts",
          """
          declare module "@tanstack/react-query" {
            export interface UseQueryOptions<TData = unknown> {
              enabled?: boolean;
              staleTime?: number;
              retry?: boolean | number;
              queryKey?: readonly unknown[];
              queryFn?: () => Promise<TData>;
            }
            export interface UseMutationOptions<TData = unknown, TError = unknown, TVars = void> {
              mutationKey?: readonly unknown[];
              mutationFn?: (vars: TVars) => Promise<TData>;
              onSuccess?: (data: TData, variables: TVars) => unknown;
              onError?: (error: TError, variables: TVars) => unknown;
            }
            export function useQuery<TData>(
              options: UseQueryOptions<TData> & { queryKey: readonly unknown[]; queryFn: () => Promise<TData> },
            ): { data: TData | undefined; isPending: boolean; isError: boolean };
            export function useMutation<TData, TError = unknown, TVars = void>(
              options: UseMutationOptions<TData, TError, TVars> & { mutationFn: (vars: TVars) => Promise<TData> },
            ): { mutate: (vars: TVars) => void; mutateAsync: (vars: TVars) => Promise<TData> };
            export class QueryClient {
              invalidateQueries(filters?: { queryKey?: readonly unknown[] }): Promise<void>;
            }
          }
          """,
          FileKind.GENERATED);

  private final ToolchainContainer toolchain = new ToolchainContainer();

  @BeforeAll
  static void requireToolchain() {
    String reason = new ToolchainContainer().unavailableReason();
    if (reason == null) {
      return;
    }
    if (Boolean.getBoolean("compile-tests.required")) {
      fail("compile-tests.required=true but " + reason);
    }
    assumeTrue(false, reason);
  }

  @ParameterizedTest
  @ValueSource(strings = {"petstore", "multi-tag", "auth-schemes", "reserved-words", "bookshelf"})
  void reactQueryPackageTypeChecks(String fixture) {
    var model = FixtureSpecs.load(fixture);
    var context = ctx();
    var files = new ArrayList<>(new TypeScriptSdkGenerator().generate(model, context));
    var rq =
        new ReactQueryGenerator()
            .generate(model, context).stream()
                .filter(f -> !f.path().endsWith("tsconfig.json"))
                .toList();
    files.addAll(rq);
    String tsconfig =
        OVERLAY_TSCONFIG.replace(
            "<SDK_PACKAGE>", TypeScriptSdkNames.sdkPackageName(context.names()));
    files.add(
        new GeneratedFile(
            ".emitkit/sdk/typescript-react-query/tsconfig.json", tsconfig, FileKind.GENERATED));
    files.add(TANSTACK_SHIM);

    var report = toolchain.check(files, Set.of("typescript"));
    assertThat(report.results()).isNotEmpty();
    assertThat(report.results())
        .allSatisfy(r ->
            assertThat(r.exitCode()).as(r.tool() + " " + r.dir() + "\n" + r.output()).isZero());
  }

  private static GeneratorContext ctx() {
    var names = new PackageNames("acme", "petstore-sdk", "petstore", "com.acme", "petstore-sdk");
    return new GeneratorContext(
        ".emitkit/", "1.2.3", names, List.of("typescript"), Optional.empty());
  }
}
