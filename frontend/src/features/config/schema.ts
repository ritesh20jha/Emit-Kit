import { z } from "zod";
import type { components } from "@/lib/api/generated/schema";
import type { FeatureFlag } from "@/lib/features";

type ConfigResponse = components["schemas"]["ConfigResponse"];
type ConfigRequest = components["schemas"]["ConfigRequest"];

type OutputKind = components["schemas"]["OutputKind"];

/**
 * Every output kind the form knows, in the order it lists them. A flagged kind is shown only while its flag is
 * on (OUTPUT_FLAGS). The schema accepts every kind, so a saved flagged kind is never rejected.
 */
export const OUTPUT_KINDS = [
  "SDK",
  "CLI",
  "MCP",
  "DOCS",
  "POSTMAN",
  "MOCK",
  "REACT_QUERY",
  "DOCS_SITE",
] as const satisfies readonly OutputKind[];
export const SDK_LANGUAGES = ["typescript", "python", "java", "go", "csharp", "kotlin"] as const;
export const VERSION_STRATEGIES = ["EMITKIT_MANAGED", "SPEC_VERSION"] as const;
export const BREAKING_GATES = ["ALLOW", "REQUIRE_APPROVAL", "BLOCK"] as const;
export const LINT_FAIL_ONS = ["NEVER", "ERROR", "WARNING"] as const;
/** The only provider the worker supports. The server stores a blank one as this. */
export const AI_PROVIDERS = ["gemini"] as const;

export type SdkLanguage = (typeof SDK_LANGUAGES)[number];

export const OUTPUT_LABELS: Record<OutputKind, string> = {
  SDK: "SDK",
  CLI: "CLI",
  MCP: "MCP server",
  DOCS: "Docs",
  POSTMAN: "Postman collection",
  MOCK: "Mock server",
  REACT_QUERY: "React Query hooks",
  DOCS_SITE: "Docs site",
};
export const LANGUAGE_LABELS: Record<SdkLanguage, string> = {
  typescript: "TypeScript",
  python: "Python",
  java: "Java",
  go: "Go",
  csharp: "C#",
  kotlin: "Kotlin",
};
/** The flag each flagged output and language needs. A value with no entry has no flag. */
export const OUTPUT_FLAGS: Partial<Record<OutputKind, FeatureFlag>> = {
  POSTMAN: "OUTPUT_POSTMAN",
  MOCK: "OUTPUT_MOCK",
  REACT_QUERY: "OUTPUT_REACT_QUERY",
  DOCS_SITE: "OUTPUT_DOCS_SITE",
};
export const LANGUAGE_FLAGS: Partial<Record<SdkLanguage, FeatureFlag>> = {
  go: "SDK_GO",
  csharp: "SDK_CSHARP",
  kotlin: "SDK_KOTLIN",
};
export const VERSION_LABELS: Record<(typeof VERSION_STRATEGIES)[number], string> = {
  EMITKIT_MANAGED: "EmitKit managed",
  SPEC_VERSION: "Spec version",
};
export const BREAKING_LABELS: Record<(typeof BREAKING_GATES)[number], string> = {
  ALLOW: "Allow",
  REQUIRE_APPROVAL: "Require approval",
  BLOCK: "Block",
};
export const LINT_LABELS: Record<(typeof LINT_FAIL_ONS)[number], string> = {
  NEVER: "Never",
  ERROR: "On errors",
  WARNING: "On warnings",
};
export const PROVIDER_LABELS: Record<string, string> = { gemini: "Google Gemini" };

/** Options for a select or a checkbox group, in the order the values are given. */
export function choices<T extends string>(values: readonly T[], labels: Record<string, string>) {
  return values.map((value) => ({ value, label: labels[value] ?? value }));
}

const TEXT_MAX = 255;
/** The npm scope rule the server applies (ConfigValidator). */
const NPM_SCOPE = /^[a-z0-9-~][a-z0-9-._~]*$/;
/** The package-field formats CFG-01 applies (the server's regexes). */
const GO_MODULE_PATH = /^[A-Za-z0-9.\-_~]+(\/[A-Za-z0-9.\-_~]+)*$/;
const NUGET_ID = /^[A-Za-z0-9_]+(\.[A-Za-z0-9_-]+)*$/;
const KOTLIN_GROUP_ID = /^[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)*$/;
const KOTLIN_ARTIFACT_ID = /^[A-Za-z0-9][A-Za-z0-9_.-]*$/;

/** A Go module path: the regex, and no `.` or `..` segment, which the server rejects too. */
function isGoModulePath(value: string): boolean {
  return GO_MODULE_PATH.test(value) && value.split("/").every((segment) => segment !== "." && segment !== "..");
}

/**
 * The first rule the output directory breaks, or null. Mirrors ConfigValidator on the server, so the same
 * message comes back whichever side catches it.
 */
export function outputDirProblem(outputDir: string): string | null {
  if (outputDir === "") return "Enter an output directory.";
  if (outputDir.includes("\\")) return "outputDir must use '/' separators, not backslashes.";
  if (outputDir.startsWith("/")) return "outputDir must be relative, without a leading slash.";
  if (!outputDir.endsWith("/")) return "outputDir must end with a slash.";
  if (outputDir.length > TEXT_MAX) return `outputDir must be at most ${TEXT_MAX} characters.`;
  for (const segment of outputDir.slice(0, -1).split("/")) {
    if (segment === "") return "outputDir must not contain empty segments.";
    if (segment === ".") return "outputDir must not contain '.' segments.";
    if (segment === "..") return "outputDir must not contain '..' segments.";
  }
  return null;
}

const text = z.string().trim().max(TEXT_MAX, `Use at most ${TEXT_MAX} characters.`);

/**
 * The form's rules. The cross-field ones mirror the server's PRJ-04 checks. Languages count only while the SDK
 * output is on, because the request sends none otherwise.
 */
export const configSchema = z
  .object({
    outputs: z.array(z.enum(OUTPUT_KINDS)).min(1, "Choose at least one output."),
    sdkLanguages: z.array(z.enum(SDK_LANGUAGES)),
    outputDir: text.superRefine((value, ctx) => {
      const problem = outputDirProblem(value);
      if (problem) ctx.addIssue({ code: "custom", message: problem });
    }),
    npmScope: text,
    pypiName: text,
    mavenGroupId: text,
    mavenArtifactId: text,
    goModulePath: text,
    nugetPackageId: text,
    kotlinGroupId: text,
    kotlinArtifactId: text,
    docsSiteBasePath: text,
    generateTests: z.boolean(),
    versionStrategy: z.enum(VERSION_STRATEGIES),
    breakingGate: z.enum(BREAKING_GATES),
    lintFailOn: z.enum(LINT_FAIL_ONS),
    aiProvider: z.string(),
    aiModel: text,
    /** null keeps the stored key, "" removes it, anything else replaces it. */
    aiApiKey: z.string().nullable(),
  })
  .superRefine((value, ctx) => {
    const languages = value.outputs.includes("SDK") ? value.sdkLanguages : [];
    if (value.outputs.includes("SDK") && languages.length === 0) {
      ctx.addIssue({ code: "custom", path: ["sdkLanguages"], message: "Choose at least one language for the SDK." });
    }
    if (languages.includes("typescript") && value.npmScope !== "" && !NPM_SCOPE.test(value.npmScope)) {
      ctx.addIssue({
        code: "custom",
        path: ["npmScope"],
        message: "Use lowercase letters, digits, '-' or '.' only.",
      });
    }
    if (languages.includes("python") && value.pypiName === "") {
      ctx.addIssue({ code: "custom", path: ["pypiName"], message: "Enter the PyPI name for Python." });
    }
    if (languages.includes("java") && value.mavenGroupId === "") {
      ctx.addIssue({ code: "custom", path: ["mavenGroupId"], message: "Enter the Maven group ID for Java." });
    }
    if (languages.includes("java") && value.mavenArtifactId === "") {
      ctx.addIssue({ code: "custom", path: ["mavenArtifactId"], message: "Enter the Maven artifact ID for Java." });
    }
    if (languages.includes("go") && value.goModulePath === "") {
      ctx.addIssue({ code: "custom", path: ["goModulePath"], message: "Enter the Go module path for Go." });
    }
    if (languages.includes("go") && value.goModulePath !== "" && !isGoModulePath(value.goModulePath)) {
      ctx.addIssue({
        code: "custom",
        path: ["goModulePath"],
        message: "goModulePath must be a module path such as github.com/acme/pets-sdk.",
      });
    }
    if (languages.includes("csharp") && value.nugetPackageId === "") {
      ctx.addIssue({ code: "custom", path: ["nugetPackageId"], message: "Enter the NuGet package ID for C#." });
    }
    if (languages.includes("csharp") && value.nugetPackageId !== "" && !NUGET_ID.test(value.nugetPackageId)) {
      ctx.addIssue({
        code: "custom",
        path: ["nugetPackageId"],
        message: "nugetPackageId must be a NuGet ID such as Acme.Pets.",
      });
    }
    if (languages.includes("kotlin") && value.kotlinGroupId === "") {
      ctx.addIssue({ code: "custom", path: ["kotlinGroupId"], message: "Enter the Maven group ID for Kotlin." });
    }
    if (languages.includes("kotlin") && value.kotlinGroupId !== "" && !KOTLIN_GROUP_ID.test(value.kotlinGroupId)) {
      ctx.addIssue({
        code: "custom",
        path: ["kotlinGroupId"],
        message: "kotlinGroupId must be a package name such as com.acme.",
      });
    }
    if (languages.includes("kotlin") && value.kotlinArtifactId === "") {
      ctx.addIssue({ code: "custom", path: ["kotlinArtifactId"], message: "Enter the artifact ID for Kotlin." });
    }
    if (
      languages.includes("kotlin") &&
      value.kotlinArtifactId !== "" &&
      !KOTLIN_ARTIFACT_ID.test(value.kotlinArtifactId)
    ) {
      ctx.addIssue({
        code: "custom",
        path: ["kotlinArtifactId"],
        message: "kotlinArtifactId must contain only letters, digits, '.', '-' or '_'.",
      });
    }
    if (value.outputs.includes("REACT_QUERY") && !languages.includes("typescript")) {
      ctx.addIssue({ code: "custom", path: ["outputs"], message: "React Query hooks need the TypeScript SDK." });
    }
    if (
      value.outputs.includes("DOCS_SITE") &&
      value.docsSiteBasePath !== "" &&
      !value.docsSiteBasePath.startsWith("/")
    ) {
      ctx.addIssue({ code: "custom", path: ["docsSiteBasePath"], message: "Start the base path with a slash." });
    }
  });

export type ConfigValues = z.infer<typeof configSchema>;

/** Every field the form has, so a server field error can be matched to one. */
export const CONFIG_FIELDS = Object.keys(configSchema.shape) as readonly (keyof ConfigValues)[];

export function isConfigField(name: string): name is keyof ConfigValues {
  return (CONFIG_FIELDS as readonly string[]).includes(name);
}

/** Whether a language the server returned is one the form knows. */
export function isSdkLanguage(value: string): value is SdkLanguage {
  return (SDK_LANGUAGES as readonly string[]).includes(value);
}

/** The form's starting values for a saved config. Secrets never come back, so the key starts unchanged. */
export function toValues(config: ConfigResponse): ConfigValues {
  return {
    outputs: config.outputs,
    sdkLanguages: (config.sdkLanguages ?? []).filter(isSdkLanguage),
    outputDir: config.outputDir,
    npmScope: config.npmScope ?? "",
    pypiName: config.pypiName ?? "",
    mavenGroupId: config.mavenGroupId ?? "",
    mavenArtifactId: config.mavenArtifactId ?? "",
    goModulePath: config.goModulePath ?? "",
    nugetPackageId: config.nugetPackageId ?? "",
    kotlinGroupId: config.kotlinGroupId ?? "",
    kotlinArtifactId: config.kotlinArtifactId ?? "",
    docsSiteBasePath: config.docsSiteBasePath ?? "",
    generateTests: config.generateTests,
    versionStrategy: config.versionStrategy,
    breakingGate: config.breakingGate,
    lintFailOn: config.lintFailOn,
    aiProvider: config.aiProvider ?? AI_PROVIDERS[0],
    aiModel: config.aiModel ?? "",
    aiApiKey: null,
  };
}

const orNull = (value: string) => (value === "" ? null : value);

/**
 * The request for these values. Languages are sent only with the SDK output, the docs base path only with the
 * Docs site output, and blank optional text as null.
 */
export function toRequest(values: ConfigValues): ConfigRequest {
  return {
    outputs: values.outputs,
    sdkLanguages: values.outputs.includes("SDK") ? values.sdkLanguages : [],
    outputDir: values.outputDir,
    npmScope: orNull(values.npmScope),
    pypiName: orNull(values.pypiName),
    mavenGroupId: orNull(values.mavenGroupId),
    mavenArtifactId: orNull(values.mavenArtifactId),
    goModulePath: orNull(values.goModulePath),
    nugetPackageId: orNull(values.nugetPackageId),
    kotlinGroupId: orNull(values.kotlinGroupId),
    kotlinArtifactId: orNull(values.kotlinArtifactId),
    docsSiteBasePath: values.outputs.includes("DOCS_SITE") ? orNull(values.docsSiteBasePath) : null,
    generateTests: values.generateTests,
    versionStrategy: values.versionStrategy,
    breakingGate: values.breakingGate,
    lintFailOn: values.lintFailOn,
    aiProvider: orNull(values.aiProvider),
    aiModel: orNull(values.aiModel),
    aiApiKey: values.aiApiKey,
  };
}

/** The config page's URL search. `welcome=1` comes from the new-project wizard and shows the outputs prompt. */
export interface ConfigSearch {
  welcome?: 1;
}

/** Reads the search params. Anything else is dropped, so a stale link still opens the page. */
export function parseConfigSearch(search: Record<string, unknown>): ConfigSearch {
  const welcome: 1 | undefined = search.welcome === 1 || search.welcome === "1" ? 1 : undefined;
  return welcome === undefined ? {} : { welcome };
}
