// Checks glasses.js against cases.json. The Kotlin test `preview page wraps like the app` checks the same file.
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
const G1 = createRequire(import.meta.url)('./glasses.js');
const cases = JSON.parse(readFileSync(new URL('./cases.json', import.meta.url)));
const wrong = cases.filter(c => JSON.stringify(G1.wrap(c.text)) !== JSON.stringify(c.lines));
console.log(`${cases.length - wrong.length} of ${cases.length} match`);
process.exit(wrong.length ? 1 : 0);
