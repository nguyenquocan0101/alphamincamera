const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const repositoryRoot = path.resolve(__dirname, '..', '..');
const extensionRoot = path.join(repositoryRoot, 'mblock-camera-extension');

test('mBlock extension injects the camera-only relay view into the IDE', () => {
  const manifest = JSON.parse(
    fs.readFileSync(path.join(extensionRoot, 'manifest.json'), 'utf8'),
  );
  const content = fs.readFileSync(path.join(extensionRoot, 'content.js'), 'utf8');
  const style = fs.readFileSync(path.join(extensionRoot, 'content.css'), 'utf8');

  assert.equal(manifest.manifest_version, 3);
  assert.ok(manifest.content_scripts[0].matches.includes('https://ide.mblock.cc/*'));
  assert.ok(manifest.host_permissions.includes('http://127.0.0.1:8765/*'));
  assert.match(content, /http:\/\/127\.0\.0\.1:8765\/mbot\/\?embed=1/);
  assert.match(content, /'canvas'/);
  assert.match(style, /position: absolute/);
  assert.match(content, /host\.appendChild\(overlay\)/);
  assert.doesNotMatch(content, /document\.documentElement\.appendChild\(overlay\)/);
  assert.match(style, /pointer-events: none/);
});

test('camera embed mode removes dashboard chrome and fills its iframe', () => {
  const app = fs.readFileSync(path.join(repositoryRoot, 'mbot', 'app.js'), 'utf8');
  const style = fs.readFileSync(path.join(repositoryRoot, 'mbot', 'style.css'), 'utf8');

  assert.match(app, /get\('embed'\) === '1'/);
  assert.match(app, /let rotation = embedMode \? 270 : 0/);
  assert.match(style, /body\.camera-embed \.side-stack/);
  assert.match(style, /body\.camera-embed \.video-stage[\s\S]*height: 100%/);
});
