import { Hono } from "hono";
import { cors } from "hono/cors";
import { serve } from "@hono/node-server";
import { registerRoutes } from "./routes.js";

const app = new Hono();
app.use("*", cors());
registerRoutes(app);
const port = Number(process.env.PORT ?? 3000);
serve({ fetch: app.fetch, port });
// Node is PID 1 in the Docker image, where it has no default signal handler.
for (const signal of ["SIGINT", "SIGTERM"] as const) process.on(signal, () => process.exit(0));
console.log(`mock server listening on ${port}`);
