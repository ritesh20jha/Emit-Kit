// Runs inside the toolchain image against the generated petstore server on port 3100.
const base = "http://127.0.0.1:3100";
const json = { "content-type": "application/json" };
const cases = [
  { name: "GET /pets", method: "GET", path: "/pets" },
  { name: "GET /pets/7", method: "GET", path: "/pets/7" },
  { name: "POST /pets valid", method: "POST", path: "/pets", headers: json, body: '{"id":1,"name":"Rex"}' },
  { name: "POST /pets wrong type", method: "POST", path: "/pets", headers: json, body: '{"name":5}' },
  { name: "POST /pets not json", method: "POST", path: "/pets", headers: json, body: "not-json" },
  { name: "POST /pets empty", method: "POST", path: "/pets" },
  { name: "GET /nope", method: "GET", path: "/nope" },
  { name: "OPTIONS /pets preflight", method: "OPTIONS", path: "/pets", headers: { origin: "http://example.test", "access-control-request-method": "POST" } },
];

const deadline = Date.now() + 10_000;
for (;;) {
  try {
    await fetch(`${base}/pets`);
    break;
  } catch (err) {
    if (Date.now() > deadline) throw err;
    await new Promise((resolve) => setTimeout(resolve, 100));
  }
}

const results = [];
for (const c of cases) {
  const res = await fetch(base + c.path, { method: c.method, headers: c.headers, body: c.body });
  results.push({ name: c.name, status: res.status, contentType: res.headers.get("content-type"), allowOrigin: res.headers.get("access-control-allow-origin"), body: await res.text() });
}
console.log(JSON.stringify({ results }));
