import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// The bundle is shipped inside an AEM clientlib, so it must be a single IIFE with
// stable file names. Do not add dynamic entry points without updating js.txt.
export default defineConfig({
  plugins: [react()],
  base: './',
  server: {
    port: 5173,
    proxy: {
      // The API is a resource tree under the dashboard page, so dev proxies that path.
      '/apps/aem-job-manager/content/dashboard': 'http://localhost:4502',
      '/libs/granite/csrf': 'http://localhost:4502',
    },
  },
  build: {
    outDir: 'dist',
    emptyOutDir: true,
    cssCodeSplit: false,
    sourcemap: false,
    target: 'es2022',
    rollupOptions: {
      output: {
        format: 'iife',
        inlineDynamicImports: true,
        entryFileNames: 'js/app.js',
        chunkFileNames: 'js/[name].js',
        assetFileNames: (asset) =>
          asset.names?.some((name) => name.endsWith('.css')) ? 'css/app.css' : 'assets/[name][extname]',
      },
    },
  },
});
