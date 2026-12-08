import { defineConfig } from 'vite';

export default defineConfig({
  // 相對路徑：部署到 GitHub Pages 的子路徑（/repo-name/）也能正常運作
  base: './',
  build: { target: 'es2022' },
});
