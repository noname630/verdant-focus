import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import path from 'node:path';

export default defineConfig({
  base: './',
  plugins: [react()],
  build: {
    outDir: path.resolve(__dirname, '../android-app/app/src/main/assets/www'),
    emptyOutDir: true,
    sourcemap: false,
  },
});
