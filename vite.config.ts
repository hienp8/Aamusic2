import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import tailwindcss from '@tailwindcss/vite';
import fs from 'node:fs';
import path from 'node:path';

const stripChatAttachments = () => ({
  name: 'strip-chat-attachments',
  closeBundle() {
    const target = path.resolve(process.cwd(), 'dist', 'assets', 'aistudio');
    if (fs.existsSync(target)) {
      fs.rmSync(target, { recursive: true, force: true });
    }
  },
});

export default defineConfig({
  plugins: [react(), tailwindcss(), stripChatAttachments()],
  server: {
    host: '0.0.0.0',
    port: 3000,
    hmr: false,
    ws: false,
  },
});
