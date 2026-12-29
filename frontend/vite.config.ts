import { defineConfig, loadEnv } from "vite";
import react from "@vitejs/plugin-react";

// https://vite.dev/config/
export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), "");
  // Dev/preview proxy: web volá /api na vlastním originu (jako produkční nginx),
  // Vite přeposílá na backend. Cíl lze přepsat VITE_API_URL v frontend/.env.
  const apiTarget = env.VITE_API_URL || "http://localhost:8081";
  const proxy = { "/api": { target: apiTarget, changeOrigin: true, ws: true } };
  return {
    plugins: [react()],
    server: { host: "0.0.0.0", port: 5173, proxy },
    preview: { host: "0.0.0.0", port: 5173, proxy },
  };
});
