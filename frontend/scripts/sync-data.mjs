// Copies the canonical result JSONs (repo root) into public/ so the static site
// can fetch them. Runs automatically before dev/build (npm pre-hooks).
// All three files are synced — shipping a fresh consolidated with stale scaling
// sweeps would silently mix measurement generations in the UI.
import { copyFileSync, existsSync, mkdirSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const FILES = ['consolidated-results.json', 'scaling-results.json', 'scaling-queue-results.json'];

for (const name of FILES) {
  const src = resolve(here, '../../', name);
  const dest = resolve(here, '../public/', name);
  if (existsSync(src)) {
    mkdirSync(dirname(dest), { recursive: true });
    copyFileSync(src, dest);
    console.log(`[sync-data] ${name} -> public/`);
  } else {
    console.warn(`[sync-data] repo-root ${name} not found; using existing public/ copy`);
  }
}
