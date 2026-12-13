import { describe, expect, it } from "vitest";
import { config } from "@/test/msw/handlers/projects";
import { configSchema, toRequest, toValues } from "./schema";

const base = toValues(config); // a config that passes every v1 rule
const failures = (r: ReturnType<typeof configSchema.safeParse>) =>
  r.success ? [] : r.error.issues.map((i) => ({ path: i.path.join("."), message: i.message }));

describe("v2 output and language rules", () => {
  it("requires a Go module path when Go is chosen", () => {
    const r = configSchema.safeParse({ ...base, outputs: ["SDK"], sdkLanguages: ["go"], goModulePath: "" });
    expect(failures(r)).toContainEqual({ path: "goModulePath", message: "Enter the Go module path for Go." });
  });

  it("rejects a Go module path with a quote or a .. segment", () => {
    const r = configSchema.safeParse({ ...base, sdkLanguages: ["go"], goModulePath: 'github.com/acme/"x' });
    expect(failures(r).map((f) => f.path)).toContain("goModulePath");
    const dotdot = configSchema.safeParse({ ...base, sdkLanguages: ["go"], goModulePath: "github.com/acme/../pets" });
    expect(failures(dotdot)).toContainEqual({
      path: "goModulePath",
      message: "goModulePath must be a module path such as github.com/acme/pets-sdk.",
    });
  });

  it("does not ask for the Go module path when Go is not chosen", () => {
    expect(configSchema.safeParse({ ...base, goModulePath: "" }).success).toBe(true);
  });

  it("rejects React Query without TypeScript", () => {
    const r = configSchema.safeParse({
      ...base,
      outputs: ["SDK", "REACT_QUERY"],
      sdkLanguages: ["python"],
      pypiName: "pets",
    });
    expect(failures(r)).toContainEqual({ path: "outputs", message: "React Query hooks need the TypeScript SDK." });
  });

  it("accepts React Query with the TypeScript SDK", () => {
    const r = configSchema.safeParse({ ...base, outputs: ["SDK", "REACT_QUERY"], sdkLanguages: ["typescript"] });
    expect(failures(r).map((f) => f.message)).not.toContain("React Query hooks need the TypeScript SDK.");
    expect(r.success).toBe(true);
  });

  it("requires both Kotlin coordinates", () => {
    const r = configSchema.safeParse({
      ...base,
      outputs: ["SDK"],
      sdkLanguages: ["kotlin"],
      kotlinGroupId: "com.acme",
      kotlinArtifactId: "",
    });
    expect(failures(r)).toContainEqual({ path: "kotlinArtifactId", message: "Enter the artifact ID for Kotlin." });
  });

  it("requires a NuGet package ID for C#", () => {
    const r = configSchema.safeParse({ ...base, outputs: ["SDK"], sdkLanguages: ["csharp"], nugetPackageId: "" });
    expect(failures(r)).toContainEqual({ path: "nugetPackageId", message: "Enter the NuGet package ID for C#." });
  });

  it("rejects a malformed package ID when its language is chosen", () => {
    const sdk = {
      ...base,
      outputs: ["SDK"],
      goModulePath: "github.com/acme/pets-sdk",
      nugetPackageId: "Acme.Pets",
      kotlinGroupId: "com.acme",
      kotlinArtifactId: "pets",
    };
    const cases: [Record<string, unknown>, string, string][] = [
      [
        { sdkLanguages: ["csharp"], nugetPackageId: "Acme Pets" },
        "nugetPackageId",
        "nugetPackageId must be a NuGet ID such as Acme.Pets.",
      ],
      [
        { sdkLanguages: ["kotlin"], kotlinGroupId: "1com.acme" },
        "kotlinGroupId",
        "kotlinGroupId must be a package name such as com.acme.",
      ],
      [
        { sdkLanguages: ["kotlin"], kotlinArtifactId: "-core" },
        "kotlinArtifactId",
        "kotlinArtifactId must contain only letters, digits, '.', '-' or '_'.",
      ],
    ];
    for (const [overrides, path, message] of cases) {
      expect(failures(configSchema.safeParse({ ...sdk, ...overrides }))).toContainEqual({ path, message });
    }
  });

  it("docs base path must start with a slash", () => {
    const r = configSchema.safeParse({ ...base, outputs: ["DOCS_SITE"], docsSiteBasePath: "docs" });
    expect(failures(r)).toContainEqual({ path: "docsSiteBasePath", message: "Start the base path with a slash." });
  });

  it("ignores a stale base path when Docs site is not an output", () => {
    expect(configSchema.safeParse({ ...base, docsSiteBasePath: "docs" }).success).toBe(true);
  });

  it("toRequest sends blank package fields as null and drops the base path without Docs site", () => {
    const request = toRequest({ ...base, goModulePath: "", docsSiteBasePath: "/x/" });
    expect(request.goModulePath).toBeNull();
    expect(request.docsSiteBasePath).toBeNull();
  });

  it("toRequest sends the base path with Docs site and passes generateTests through", () => {
    const request = toRequest({ ...base, outputs: ["DOCS_SITE"], docsSiteBasePath: "/docs/", generateTests: false });
    expect(request.docsSiteBasePath).toBe("/docs/");
    expect(request.generateTests).toBe(false);
  });

  it("toValues turns null package fields into empty strings and keeps generateTests", () => {
    expect(toValues({ ...config, goModulePath: null, generateTests: false })).toMatchObject({
      goModulePath: "",
      generateTests: false,
    });
  });
});
