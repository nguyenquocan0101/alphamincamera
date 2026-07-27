const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const mbotRoot = path.resolve(__dirname, '..');

test('arm simulator is linked from the mBot panel and uses one cache version', () => {
  const index = fs.readFileSync(path.join(mbotRoot, 'index.html'), 'utf8');
  const simulator = fs.readFileSync(path.join(mbotRoot, 'arm-simulator.html'), 'utf8');

  assert.match(index, /href="arm-simulator\.html">Mô phỏng robot<\/a>/);
  assert.match(simulator, /arm-simulator\.css\?v=mini-mbot-31/);
  assert.match(simulator, /arm-simulator\.js\?v=mini-mbot-31/);
});

test('arm simulator exposes four controls and the two requested presets', () => {
  const html = fs.readFileSync(path.join(mbotRoot, 'arm-simulator.html'), 'utf8');
  const source = fs.readFileSync(path.join(mbotRoot, 'arm-simulator.js'), 'utf8');

  assert.equal((html.match(/data-angle="/g) || []).length, 10);
  assert.match(source, /neutralPose = Object\.freeze\([\s\S]*leftShoulder: 120,[\s\S]*rightAnkle: 120/);
  assert.match(source, /elbows:[\s\S]*leftElbow: 160,[\s\S]*rightElbow: 80/);
  assert.match(source, /legs:[\s\S]*leftHip: 20,[\s\S]*leftKnee: 220,[\s\S]*rightHip: 220/);
  assert.match(source, /--left-elbow/);
  assert.match(source, /--right-elbow/);
});

test('both simulated elbow joints are prominent at the upper-arm and forearm connection', () => {
  const html = fs.readFileSync(path.join(mbotRoot, 'arm-simulator.html'), 'utf8');
  const css = fs.readFileSync(path.join(mbotRoot, 'arm-simulator.css'), 'utf8');

  assert.equal((html.match(/class="joint elbow-joint"/g) || []).length, 2);
  assert.match(css, /\.elbow-joint\s*\{[\s\S]*width: 36px;[\s\S]*height: 36px;/);
  assert.match(css, /\.elbow-joint::after/);
});

test('leg simulator exposes both knees and animates hips, knees and ankles', () => {
  const html = fs.readFileSync(path.join(mbotRoot, 'arm-simulator.html'), 'utf8');
  const source = fs.readFileSync(path.join(mbotRoot, 'arm-simulator.js'), 'utf8');

  assert.equal((html.match(/class="joint knee-joint"/g) || []).length, 2);
  assert.match(source, /--left-hip/);
  assert.match(source, /--right-hip/);
  assert.match(source, /--left-knee/);
  assert.match(source, /--right-knee/);
  assert.match(source, /--left-ankle/);
  assert.match(source, /--right-ankle/);
});

test('simulator joint rings support direct pointer dragging and stay within servo limits', () => {
  const html = fs.readFileSync(path.join(mbotRoot, 'arm-simulator.html'), 'utf8');
  const source = fs.readFileSync(path.join(mbotRoot, 'arm-simulator.js'), 'utf8');

  assert.equal((html.match(/data-drag-angle="/g) || []).length, 10);
  assert.match(source, /pointerdown/);
  assert.match(source, /pointermove/);
  assert.match(source, /clampDragValue/);
  assert.match(source, /leftKnee: \[20, 220\]/);
  assert.match(source, /rightAnkle: \[70, 132\]/);
});
