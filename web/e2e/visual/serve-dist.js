// Serves the production build exactly as Vercel would: the files in dist/cba-web/browser, every
// header block from web/vercel.json (so the real Content-Security-Policy), and the SPA fallback to
// index.html. The visual suite runs against this, not `ng serve`: the dev server does no
// critical-CSS inlining and sends no CSP, so it hid a production-only bug (restyle plan, 0b).
// API calls never reach this server — the tests answer them from fixtures (mock-api.ts).
//
//   node e2e/visual/serve-dist.js <port>
const http = require('node:http');
const fs = require('node:fs');
const path = require('node:path');

const port = Number(process.argv[2] || 4300);
const root = path.join(__dirname, '..', '..');
const dist = path.join(root, 'dist', 'cba-web', 'browser');
const vercel = JSON.parse(fs.readFileSync(path.join(root, 'vercel.json'), 'utf8'));

if (!fs.existsSync(path.join(dist, 'index.html'))) {
  console.error(`No production build in ${dist} — run: npx ng build --configuration production`);
  process.exit(1);
}

// Vercel "source" patterns used here are plain regex groups ('/(.*)', '/assets/(.*)', ...).
const headerRules = (vercel.headers || []).map((h) => ({
  test: new RegExp(`^${h.source}$`),
  headers: h.headers,
}));

const TYPES = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript',
  '.css': 'text/css',
  '.json': 'application/json',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.ico': 'image/x-icon',
  '.woff2': 'font/woff2',
  '.txt': 'text/plain',
};

http
  .createServer((req, res) => {
    const { pathname } = new URL(req.url, 'http://localhost');
    let file = path.join(dist, decodeURIComponent(pathname));
    if (!file.startsWith(dist) || !fs.existsSync(file) || fs.statSync(file).isDirectory()) {
      file = path.join(dist, 'index.html'); // SPA fallback, as vercel.json's rewrite
    }
    const headers = { 'Content-Type': TYPES[path.extname(file)] || 'application/octet-stream' };
    for (const rule of headerRules) {
      if (rule.test.test(pathname)) for (const h of rule.headers) headers[h.key] = h.value;
    }
    res.writeHead(200, headers);
    fs.createReadStream(file).pipe(res);
  })
  .listen(port, '127.0.0.1', () => console.log(`serving ${dist} on http://127.0.0.1:${port}`));
