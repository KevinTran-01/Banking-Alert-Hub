// Produce a portable demo without fetching a bundler, fonts or runtime dependencies.
'use strict';
const fs = require('node:fs');
const path = require('node:path');
const root = path.join(__dirname, '..');
const read = file => fs.readFileSync(path.join(root, 'web', file), 'utf8');
const uri = (file, type) => `data:${type};base64,${fs.readFileSync(path.join(root, 'web', file)).toString('base64')}`;
const css = read('style.css').replace('fonts/inter.woff2', uri('fonts/inter.woff2', 'font/woff2'));
const scripts = [];
const html = read('index.html')
  .replaceAll('icon.svg', uri('icon.svg', 'image/svg+xml'))
  .replace('<link rel="stylesheet" href="style.css">', () => `<style>\n${css}\n</style>`)
  .replace(/  <script defer src="([\w.-]+)"><\/script>\s*\n/g, (_, file) => {
    scripts.push(`<script>\n${read(file).replace(/<\/script/gi, '<\\/script')}\n</script>`);
    return '';
  })
  .replace('</body>', () => `<!--\n${read('fonts/OFL.txt')}\n-->\n${scripts.join('\n')}\n</body>`);
if (!scripts.length || html.includes(' defer src=')) throw new Error('Expected local scripts in web/index.html');
const destination = path.join(root, 'dist', 'Banking-Event-Processing-Platform.html');
fs.mkdirSync(path.dirname(destination), { recursive: true });
fs.writeFileSync(destination, html);
console.log('Built ' + destination);
