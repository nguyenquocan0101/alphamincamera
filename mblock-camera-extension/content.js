'use strict';

(() => {
  const OVERLAY_ID = 'alpha-mini-mblock-camera';
  const CAMERA_URL = 'http://127.0.0.1:8765/mbot/?embed=1';
  const MIN_WIDTH = 180;
  const MIN_HEIGHT = 120;

  function createOverlay() {
    const existing = document.getElementById(OVERLAY_ID);
    if (existing) return existing;

    const overlay = document.createElement('div');
    overlay.id = OVERLAY_ID;
    overlay.setAttribute('aria-label', 'Camera trực tiếp từ Alpha Mini');

    const frame = document.createElement('iframe');
    frame.src = CAMERA_URL;
    frame.title = 'Camera Alpha Mini';
    frame.allow = 'autoplay';

    const label = document.createElement('span');
    label.className = 'alpha-camera-label';
    label.textContent = 'ALPHA CAMERA';

    overlay.append(frame, label);
    return overlay;
  }

  function visibleRect(element) {
    const rect = element.getBoundingClientRect();
    if (
      rect.width < MIN_WIDTH
      || rect.height < MIN_HEIGHT
      || rect.width > window.innerWidth * 0.48
      || rect.height > window.innerHeight * 0.48
      || rect.left < 0
      || rect.top < 38
      || rect.left > window.innerWidth * 0.42
      || rect.top > window.innerHeight * 0.45
    ) return null;
    return rect;
  }

  function scoreCandidate(element, rect) {
    const ratioPenalty = Math.abs((rect.width / rect.height) - (4 / 3)) * 160;
    const positionPenalty = Math.abs(rect.left - 12) * 1.8 + Math.abs(rect.top - 68);
    const canvasBonus = element.tagName === 'CANVAS' ? -120 : 0;
    const className = typeof element.className === 'string' ? element.className : '';
    const stageBonus = /stage|preview|player|canvas/i.test(className) ? -45 : 0;
    return ratioPenalty + positionPenalty + canvasBonus + stageBonus;
  }

  function findPreview() {
    const selectors = [
      'canvas',
      '[class*="stage"]',
      '[class*="Stage"]',
      '[class*="preview"]',
      '[class*="Preview"]',
      '[class*="player"]',
    ];
    const candidates = new Set(document.querySelectorAll(selectors.join(',')));
    let best = null;

    for (const element of candidates) {
      if (element.closest(`#${OVERLAY_ID}`)) continue;
      const rect = visibleRect(element);
      if (!rect) continue;
      const score = scoreCandidate(element, rect);
      if (!best || score < best.score) best = { element, rect, score };
    }
    return best;
  }

  function previewHost(element) {
    if (element.tagName === 'CANVAS') return element.parentElement;
    return element;
  }

  function placeOverlay() {
    const overlay = createOverlay();
    const preview = findPreview();
    if (!preview) {
      overlay.dataset.visible = 'false';
      return;
    }

    const host = previewHost(preview.element);
    if (!host) {
      overlay.dataset.visible = 'false';
      return;
    }
    if (window.getComputedStyle(host).position === 'static') {
      host.style.position = 'relative';
    }
    if (overlay.parentElement !== host) host.appendChild(overlay);

    const hostRect = host.getBoundingClientRect();
    overlay.style.left = `${Math.round(preview.rect.left - hostRect.left)}px`;
    overlay.style.top = `${Math.round(preview.rect.top - hostRect.top)}px`;
    overlay.style.width = `${Math.round(preview.rect.width)}px`;
    overlay.style.height = `${Math.round(preview.rect.height)}px`;
    overlay.dataset.visible = 'true';
  }

  placeOverlay();
  window.addEventListener('resize', placeOverlay, { passive: true });
  window.addEventListener('scroll', placeOverlay, { passive: true, capture: true });
  window.setInterval(placeOverlay, 800);
})();
