'use strict';

(() => {
  const model = document.getElementById('robotModel');
  const poseName = document.getElementById('poseName');
  const sliders = Array.from(document.querySelectorAll('[data-angle]'));
  const numbers = Array.from(document.querySelectorAll('[data-number]'));
  const presetButtons = Array.from(document.querySelectorAll('[data-preset]'));
  const draggableJoints = Array.from(document.querySelectorAll('[data-drag-angle]'));
  const resetButton = document.getElementById('resetPose');

  if (!model || sliders.length !== 10 || numbers.length !== 10) return;

  const neutralPose = Object.freeze({
    leftShoulder: 120,
    leftElbow: 120,
    rightShoulder: 120,
    rightElbow: 120,
    leftHip: 120,
    leftKnee: 120,
    leftAnkle: 120,
    rightHip: 120,
    rightKnee: 120,
    rightAnkle: 120,
  });

  const state = { ...neutralPose };
  const dragLimits = {
    leftShoulder: [0, 240],
    rightShoulder: [0, 240],
    leftElbow: [70, 170],
    rightElbow: [70, 170],
    leftHip: [20, 220],
    rightHip: [20, 220],
    leftKnee: [20, 220],
    rightKnee: [20, 220],
    leftAnkle: [70, 132],
    rightAnkle: [70, 132],
  };
  let dragState = null;

  const presets = {
    neutral: {
      name: 'Toàn thân 120°',
      ...neutralPose,
    },
    elbows: {
      name: 'Khuỷu trái 160° · phải 80°',
      ...neutralPose,
      leftElbow: 160,
      rightElbow: 80,
    },
    legs: {
      name: 'Đùi trái 20° · đùi phải 220° · gối trái 220°',
      ...neutralPose,
      leftHip: 20,
      leftKnee: 220,
      rightHip: 220,
    },
  };

  function clamp(value, input) {
    const minimum = Number(input.min);
    const maximum = Number(input.max);
    const numeric = Number(value);
    return Math.min(maximum, Math.max(minimum, Number.isFinite(numeric) ? Math.round(numeric) : 120));
  }

  function clampDragValue(name, value) {
    const [minimum, maximum] = dragLimits[name];
    return Math.min(maximum, Math.max(minimum, Math.round(value)));
  }

  function syncInputs() {
    sliders.forEach((input) => {
      input.value = String(state[input.dataset.angle]);
    });
    numbers.forEach((input) => {
      input.value = String(state[input.dataset.number]);
    });
  }

  function setBadge(name, value) {
    const id = `badge${name[0].toUpperCase()}${name.slice(1)}`;
    const badge = document.getElementById(id);
    if (badge) badge.textContent = `${value}°`;
  }

  function render(custom = false) {
    model.style.setProperty('--left-shoulder', `${18 + (120 - state.leftShoulder) * 0.55}deg`);
    model.style.setProperty('--right-shoulder', `${-18 + (state.rightShoulder - 120) * 0.55}deg`);
    model.style.setProperty('--left-elbow', `${-38 - (state.leftElbow - 120)}deg`);
    model.style.setProperty('--right-elbow', `${38 + (120 - state.rightElbow)}deg`);
    model.style.setProperty('--left-hip', `${(state.leftHip - 120) * 0.45}deg`);
    model.style.setProperty('--right-hip', `${(state.rightHip - 120) * 0.45}deg`);
    model.style.setProperty('--left-knee', `${(state.leftKnee - 120) * 0.6}deg`);
    model.style.setProperty('--right-knee', `${(120 - state.rightKnee) * 0.6}deg`);
    model.style.setProperty('--left-ankle', `${(120 - state.leftAnkle) * 0.7}deg`);
    model.style.setProperty('--right-ankle', `${(state.rightAnkle - 120) * 0.7}deg`);

    Object.entries(state).forEach(([name, value]) => setBadge(name, value));
    syncInputs();

    const matchingPreset = Object.entries(presets).find(([, preset]) => (
      Object.keys(state).every((name) => preset[name] === state[name])
    ));
    presetButtons.forEach((button) => {
      button.classList.toggle('active', button.dataset.preset === matchingPreset?.[0]);
    });
    poseName.textContent = matchingPreset?.[1].name || (custom ? 'Pose tùy chỉnh' : poseName.textContent);
  }

  function applyPreset(name) {
    const preset = presets[name];
    if (!preset) return;
    Object.keys(state).forEach((key) => {
      state[key] = preset[key];
    });
    poseName.textContent = preset.name;
    render();
  }

  sliders.forEach((input) => {
    input.addEventListener('input', () => {
      state[input.dataset.angle] = clamp(input.value, input);
      render(true);
    });
  });

  numbers.forEach((input) => {
    input.addEventListener('input', () => {
      state[input.dataset.number] = clamp(input.value, input);
      render(true);
    });
    input.addEventListener('change', () => render(true));
  });

  draggableJoints.forEach((joint) => {
    joint.addEventListener('pointerdown', (event) => {
      if (event.button !== 0) return;
      const name = joint.dataset.dragAngle;
      dragState = {
        name,
        pointerId: event.pointerId,
        startX: event.clientX,
        startValue: state[name],
      };
      joint.classList.add('dragging');
      joint.setPointerCapture?.(event.pointerId);
      event.preventDefault();
    });
    joint.addEventListener('pointermove', (event) => {
      if (!dragState || dragState.pointerId !== event.pointerId) return;
      const delta = (event.clientX - dragState.startX) * 0.8;
      state[dragState.name] = clampDragValue(dragState.name, dragState.startValue + delta);
      render(true);
      event.preventDefault();
    });
    const finishDrag = (event) => {
      if (!dragState || dragState.pointerId !== event.pointerId) return;
      joint.classList.remove('dragging');
      joint.releasePointerCapture?.(event.pointerId);
      dragState = null;
    };
    joint.addEventListener('pointerup', finishDrag);
    joint.addEventListener('pointercancel', finishDrag);
  });

  presetButtons.forEach((button) => {
    button.addEventListener('click', () => applyPreset(button.dataset.preset));
  });

  resetButton?.addEventListener('click', () => applyPreset('neutral'));
  render();
})();
