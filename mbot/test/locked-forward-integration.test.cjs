const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const mbotRoot = path.resolve(__dirname, '..');

test('deployed mini-mbot assets load hold controller before app with one cache version', () => {
  const html = fs.readFileSync(path.join(mbotRoot, 'index.html'), 'utf8');
  const helperIndex = html.indexOf('locked-forward-control.js?v=mini-mbot-28');
  const appIndex = html.indexOf('app.js?v=mini-mbot-28');

  assert.ok(helperIndex >= 0);
  assert.ok(appIndex > helperIndex);
  assert.equal((html.match(/mini-mbot-28/g) || []).length, 7);
});

test('deployed app arms Alpha W explicitly and removes periodic move plus arm workaround', () => {
  const source = fs.readFileSync(path.join(mbotRoot, 'app.js'), 'utf8');

  assert.match(source, /lockedForwardController\.handleKeyDown\(event, savedArmPose\)/);
  assert.match(source, /event\.stopImmediatePropagation\(\)/);
  assert.doesNotMatch(source, /forward_locked_arms_hold/);
  assert.doesNotMatch(source, /armLockedForwardTimer/);
});

test('pose sequences hold each step long enough for the robot motor session to settle', () => {
  const html = fs.readFileSync(path.join(mbotRoot, 'index.html'), 'utf8');
  const source = fs.readFileSync(path.join(mbotRoot, 'app.js'), 'utf8');

  assert.match(html, /id="armSequenceStepDelay"[^>]*min="1200"[^>]*max="5000"[^>]*value="2200"/);
  assert.match(source, /const ARM_SEQUENCE_DEFAULT_STEP_MS = 2200;/);
  assert.match(source, /maximumRunTimeMs \+ ARM_SEQUENCE_SETTLE_MS/);
  assert.match(source, /sequenceStepDelayMs\(\)/);
  assert.match(source, /await sleepMs\(estimateCommandDuration\(commands\)\)/);
});

test('full-body reset sends all default servos to exactly 120 degrees', () => {
  const html = fs.readFileSync(path.join(mbotRoot, 'index.html'), 'utf8');
  const source = fs.readFileSync(path.join(mbotRoot, 'app.js'), 'utf8');

  assert.match(html, /id="btnArmResetAll"[^>]*>Reset toàn thân 120°<\/button>/);
  assert.match(source, /const fullResetPose = ARM_DEFAULT_POSE\.map/);
  assert.match(source, /angle: 120/);
  assert.match(source, /actionRelay\.sendArmMove\(fullResetPose, 'reset_all_120'\)/);
});
