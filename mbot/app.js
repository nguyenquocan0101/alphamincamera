'use strict';

(() => {
  const root = document.getElementById('cameraApp');
  const video = document.getElementById('alphaCameraVideo');
  const placeholder = document.getElementById('cameraPlaceholder');
  const message = document.getElementById('cameraMessage');
  const stateBadge = document.getElementById('cameraState');
  const stateLabel = document.getElementById('cameraStateLabel');
  const sessionMeta = document.getElementById('sessionMeta');
  const startButton = document.getElementById('btnCameraStart');
  const rotateButton = document.getElementById('btnCameraRotate');
  const stopButton = document.getElementById('btnCameraStop');

  if (!root || !video || !window.AlphaCameraViewer) return;

  const labels = {
    idle: 'Đang khởi tạo',
    requesting: 'Đang yêu cầu camera',
    waiting: 'Đang chờ robot',
    connecting: 'Đang kết nối TRTC',
    receiving: 'Đã vào room · chờ hình',
    live: 'Đang phát trực tiếp',
    stopped: 'Đã dừng',
    expired: 'Publisher đã hết hạn',
    error: 'Không thể mở camera',
  };

  const viewer = new window.AlphaCameraViewer.CameraViewer({
    fetchImpl: window.fetch.bind(window),
    trtc: window.TRTC,
    viewElement: video,
    robotSerial: root.dataset.robotSerial,
    sleep: (delayMs) => new Promise((resolve) => window.setTimeout(resolve, delayMs)),
    onState(change) {
      stateBadge.dataset.state = change.state;
      stateLabel.textContent = labels[change.state] || change.state;
      message.textContent = change.message;
      placeholder.hidden = change.state === 'live';
      startButton.disabled = ['requesting', 'waiting', 'connecting', 'receiving', 'live']
        .includes(change.state);
      stopButton.disabled = !['requesting', 'waiting', 'connecting', 'receiving', 'live']
        .includes(change.state);
      if (change.session) {
        sessionMeta.textContent =
          `Room ${change.session.roomId} · generation ${change.session.generation}`;
      } else if (change.state === 'stopped' || change.state === 'error') {
        sessionMeta.textContent = `Robot ${root.dataset.robotSerial} · chưa có phiên live`;
      }
    },
  });

  let monitor = null;
  let monitorChecks = 0;
  let rotation = 0;

  function stopMonitor() {
    if (monitor !== null) {
      window.clearInterval(monitor);
      monitor = null;
    }
  }

  function startMonitor() {
    stopMonitor();
    monitorChecks = 0;
    monitor = window.setInterval(async () => {
      monitorChecks += 1;
      if (monitorChecks > 200 || !(await viewer.refresh())) {
        stopMonitor();
      }
    }, 3000);
  }

  async function start() {
    stopMonitor();
    const connected = await viewer.start();
    if (connected) startMonitor();
  }

  startButton.addEventListener('click', start);
  rotateButton.addEventListener('click', () => {
    rotation = (rotation + 90) % 360;
    const fitScale = rotation === 90 || rotation === 270 ? 0.5625 : 1;
    video.dataset.rotation = String(rotation);
    video.style.transform = `rotate(${rotation}deg) scale(${fitScale})`;
    rotateButton.textContent = rotation === 0 ? 'Xoay 90°' : `Góc ${rotation}°`;
    rotateButton.setAttribute('aria-label', `Góc camera hiện tại ${rotation} độ`);
  });
  stopButton.addEventListener('click', async () => {
    stopMonitor();
    await viewer.stop({ notifyPublisher: true });
  });
  window.addEventListener('pagehide', () => {
    stopMonitor();
    void viewer.stop({ notifyPublisher: false });
  });

  void start();
})();
