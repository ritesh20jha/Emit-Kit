import { Hono } from "hono";
import { cors } from "hono/cors";
import { serve } from "@hono/node-server";
import { registerRoutes } from "./routes.js";

const app = new Hono();
app.use("*", cors());
registerRoutes(app);
const port = Number(process.env.PORT ?? 3000);
serve({ fetch: app.fetch, port });
console.log(`mock server listening on ${port}`);
