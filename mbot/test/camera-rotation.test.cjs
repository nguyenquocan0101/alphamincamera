const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const projectRoot = path.resolve(__dirname, '..');

test('rotation uses the live frame ratio and embed mode starts portrait camera upright', () => {
  const app = fs.readFileSync(path.join(projectRoot, 'app.js'), 'utf8');
  const css = fs.readFileSync(path.join(projectRoot, 'style.css'), 'utf8');

  assert.match(app, /let rotation = embedMode \? 270 : 0/);
  assert.match(app, /const coverScale = Math\.max\(width \/ height, height \/ width\)/);
  assert.match(app, /rotation === 90 \|\| rotation === 270 \? coverScale : 1/);
  assert.match(
    app,
    /video\.style\.transform = `rotate\(\$\{rotation\}deg\) scale\(\$\{fitScale\}\)`/,
  );
  assert.match(css, /\.video-render\s*\{[\s\S]*transform-origin: center;/);
  assert.doesNotMatch(css, /\.video-render\[data-rotation="(?:90|180|270)"\]\s+video/);
});

test('viewer assets are cache-busted together after the rotation fix', () => {
  const html = fs.readFileSync(path.join(projectRoot, 'index.html'), 'utf8');

  const version = html.match(/style\.css\?v=([a-z0-9-]+)/);
  assert.ok(version, 'stylesheet cache version is required');
  assert.match(html, new RegExp(`camera-viewer\\.js\\?v=${version[1]}`));
  assert.match(html, new RegExp(`mbot-wifi-control\\.js\\?v=${version[1]}`));
  assert.match(html, new RegExp(`app\\.js\\?v=${version[1]}`));
});
