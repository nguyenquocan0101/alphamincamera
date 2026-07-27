'use strict';

(() => {
  const embedMode = new URLSearchParams(window.location.search).get('embed') === '1';
  document.body.classList.toggle('camera-embed', embedMode);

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
  const curatedActionGroups = document.getElementById('curatedActionGroups');
  const advancedActionGroups = document.getElementById('advancedActionGroups');
  const advancedSearch = document.getElementById('advancedSearch');
  const advancedPanel = document.getElementById('advancedActionPanel');
  const advancedToggleButton = document.getElementById('btnActionAdvanced');
  const actionStopButton = document.getElementById('btnActionStop');
  const actionRelayState = document.getElementById('actionRelayState');
  const actionRelayStateLabel = document.getElementById('actionRelayStateLabel');
  const actionLastEvent = document.getElementById('actionLastEvent');
  const actionCount = document.getElementById('actionCount');
  const unsafeCount = document.getElementById('unsafeCount');
  const armPoseDot = document.getElementById('armPoseDot');
  const armStatus = document.getElementById('armStatus');
  const armSavedPose = document.getElementById('armSavedPose');
  const armPoseEditState = document.getElementById('armPoseEditState');
  const armRefreshButton = document.getElementById('btnArmRefresh');
  const armApplyButton = document.getElementById('btnArmApply');
  const armCaptureButton = document.getElementById('btnArmCapture');
  const armPoseCancelEditButton = document.getElementById('btnArmPoseCancelEdit');
  const armResetAllButton = document.getElementById('btnArmResetAll');
  const armResetUpperButton = document.getElementById('btnArmResetUpper');
  const armResetLowerButton = document.getElementById('btnArmResetLower');
  const armPoseNameInput = document.getElementById('armPoseName');
  const armPoseList = document.getElementById('armPoseList');
  const armPoseCount = document.getElementById('armPoseCount');
  const armPoseCard = document.querySelector('.pose-card');
  const armSequenceNameInput = document.getElementById('armSequenceName');
  const armSequenceDiffOnlyInput = document.getElementById('armSequenceDiffOnly');
  const armSequenceStepDelayInput = document.getElementById('armSequenceStepDelay');
  const armSequenceEditState = document.getElementById('armSequenceEditState');
  const armSequenceList = document.getElementById('armSequenceList');
  const armSequenceCount = document.getElementById('armSequenceCount');
  const armSequenceRunSelectedButton = document.getElementById('btnArmSequenceRunSelected');
  const armSequenceSaveButton = document.getElementById('btnArmSequenceSave');
  const armSequenceCancelEditButton = document.getElementById('btnArmSequenceCancelEdit');
  const logRoot = document.getElementById('liveLog');

  if (!root || !video || !window.AlphaCameraViewer) return;

  const ARM_JOINTS = [
    { id: 1, label: 'Vai trái', min: 0, max: 240 },
    { id: 2, label: 'Khuỷu trái', min: 70, max: 170 },
    { id: 3, label: 'Vai phải', min: 0, max: 240 },
    { id: 4, label: 'Khuỷu phải', min: 70, max: 170 },
    { id: 5, label: 'Đùi trái', min: 20, max: 220 },
    { id: 6, label: 'Gối trái', min: 20, max: 220 },
    { id: 7, label: 'Bàn chân trái', min: 70, max: 132 },
    { id: 8, label: 'Đùi phải', min: 20, max: 220 },
    { id: 9, label: 'Gối phải', min: 20, max: 220 },
    { id: 10, label: 'Bàn chân phải', min: 70, max: 132 },
    { id: 11, label: 'Nghiêng đầu', min: 110, max: 130 },
    { id: 12, label: 'Đầu dọc', min: 110, max: 130 },
    { id: 13, label: 'Đầu ngang', min: 70, max: 170 },
    { id: 14, label: 'Hông', min: 70, max: 170 },
  ];
  const ARM_DEFAULT_POSE = Object.freeze([
    { motorId: 1, angle: 149, runTimeMs: 850, interrupted: false },
    { motorId: 2, angle: 120, runTimeMs: 850, interrupted: false },
    { motorId: 3, angle: 90, runTimeMs: 850, interrupted: false },
    { motorId: 4, angle: 120, runTimeMs: 850, interrupted: false },
    { motorId: 5, angle: 120, runTimeMs: 850, interrupted: false },
    { motorId: 6, angle: 120, runTimeMs: 850, interrupted: false },
    { motorId: 7, angle: 120, runTimeMs: 850, interrupted: false },
    { motorId: 8, angle: 121, runTimeMs: 850, interrupted: false },
    { motorId: 9, angle: 120, runTimeMs: 850, interrupted: false },
    { motorId: 10, angle: 120, runTimeMs: 850, interrupted: false },
    { motorId: 11, angle: 119, runTimeMs: 850, interrupted: false },
    { motorId: 12, angle: 117, runTimeMs: 850, interrupted: false },
    { motorId: 13, angle: 134, runTimeMs: 850, interrupted: false },
    { motorId: 14, angle: 120, runTimeMs: 850, interrupted: false },
  ]);
  const ARM_POSE_STORAGE_KEY = 'alpha-mini-arm-poses-v1';
  const ARM_POSE_STORAGE_LIMIT = 24;
  const ARM_SEQUENCE_STORAGE_KEY = 'alpha-mini-arm-sequences-v1';
  const ARM_SEQUENCE_STORAGE_LIMIT = 16;
  const ARM_SEQUENCE_DEFAULT_STEP_MS = 2200;
  const ARM_SEQUENCE_MIN_STEP_MS = 1200;
  const ARM_SEQUENCE_MAX_STEP_MS = 5000;
  const ARM_SEQUENCE_SETTLE_MS = 400;
  const JOINT_LABEL_STORAGE_KEY = 'alpha-mini-joint-labels-v1';
  const UPPER_BODY_IDS = new Set([1, 2, 3, 4]);
  const LOWER_BODY_IDS = new Set([5, 6, 7, 8, 9, 10]);
  const HEAD_IDS = new Set([11, 12, 13]);
  const HIP_PROBE_IDS = new Set([14]);
  const RENAMABLE_JOINT_IDS = new Set([5, 6, 7, 8, 9, 10, 11, 12, 13, 14]);
  const armInputs = ARM_JOINTS
    .map((joint) => document.getElementById(`armMotor${joint.id}`))
    .filter(Boolean);
  const armOutputs = Object.fromEntries(ARM_JOINTS.map((joint) => [
    joint.id,
    document.getElementById(`armValue${joint.id}`),
  ]));
  const jointLabelNodes = Object.fromEntries(ARM_JOINTS.map((joint) => [
    joint.id,
    document.querySelector(`[data-joint-label="${joint.id}"]`),
  ]));
  const jointRenameButtons = Array.from(document.querySelectorAll('[data-rename-joint]'));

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
  const relayLabels = {
    idle: 'Relay idle',
    connecting: 'Đang nối relay điều khiển',
    authenticating: 'Đang lấy quyền robot',
    ready: 'Relay điều khiển sẵn sàng',
    disconnected: 'Relay vừa ngắt',
    error: 'Relay điều khiển lỗi',
  };

  let monitor = null;
  let monitorChecks = 0;
  let rotation = embedMode ? 270 : 0;
  let advancedOpen = false;
  let savedArmPose = null;
  let storedArmPoses = [];
  let editingArmPoseId = null;
  let storedArmSequences = [];
  let sequenceRunInProgress = false;
  let editingArmSequenceId = null;
  let pendingArmSnapshotTimer = null;
  const selectedSequencePoseIds = new Set();
  let lockedForwardController = null;
  let lockedForwardArmed = false;

  const FORWARD_LOCKED_ARMS_ACTION = Object.freeze({
    id: '__forward_locked_arms__',
    label: 'Đi tới · khóa tay',
    category: 'movement',
    source: 'LOCAL_ACTION',
    unsafe: true,
    custom: false,
    local: true,
  });

  function addLog(level, text) {
    if (!logRoot || !text) return;
    const entry = document.createElement('article');
    entry.className = 'live-log-entry';
    entry.dataset.level = level || 'info';

    const meta = document.createElement('div');
    meta.className = 'live-log-meta';

    const tag = document.createElement('span');
    tag.textContent = (level || 'info').toUpperCase();
    const time = document.createElement('time');
    time.textContent = new Date().toLocaleTimeString('vi-VN', { hour12: false });
    meta.append(tag, time);

    const body = document.createElement('div');
    body.className = 'live-log-text';
    body.textContent = text;

    entry.append(meta, body);
    logRoot.prepend(entry);
    while (logRoot.childElementCount > 40) {
      logRoot.removeChild(logRoot.lastElementChild);
    }
  }

  function setArmStatus(text, state = 'idle') {
    if (armStatus) armStatus.textContent = text;
    if (armPoseDot) armPoseDot.dataset.state = state;
  }

  function setActionMessage(nextMessage) {
    if (actionLastEvent) actionLastEvent.textContent = nextMessage;
  }

  function updateArmOutput(input) {
    const motorId = Number(input.dataset.motorId);
    const output = armOutputs[motorId];
    if (output) output.value = `${input.value}°`;
  }

  function setArmControlsEnabled(enabled) {
    armInputs.forEach((input) => {
      input.disabled = !enabled;
    });
    if (armRefreshButton) armRefreshButton.disabled = !enabled;
    if (armApplyButton) armApplyButton.disabled = !enabled;
    if (armCaptureButton) armCaptureButton.disabled = false;
    if (armResetAllButton) armResetAllButton.disabled = !enabled;
    if (armResetUpperButton) armResetUpperButton.disabled = !enabled;
    if (armResetLowerButton) armResetLowerButton.disabled = !enabled;
    renderSavedArmPoseList(enabled);
    renderSavedArmSequenceList(enabled);
  }

  function sleepMs(delayMs) {
    return new Promise((resolve) => window.setTimeout(resolve, delayMs));
  }

  function currentArmCommands() {
    return ARM_JOINTS.map((joint) => {
      const input = armInputs.find((candidate) => Number(candidate.dataset.motorId) === joint.id);
      return {
        motorId: joint.id,
        angle: Number(input ? input.value : joint.min),
        runTimeMs: 850,
        interrupted: false,
      };
    });
  }

  function currentUpperBodyCommands() {
    return filterPoseCommands(currentArmCommands(), UPPER_BODY_IDS);
  }

  function jointById(jointId) {
    return ARM_JOINTS.find((joint) => joint.id === jointId) || null;
  }

  function filterPoseCommands(commands, allowedIds) {
    return cloneArmCommands(commands).filter((command) => allowedIds.has(command.motorId));
  }

  function persistJointLabels() {
    const payload = {};
    ARM_JOINTS
      .filter((joint) => RENAMABLE_JOINT_IDS.has(joint.id))
      .forEach((joint) => {
        payload[String(joint.id)] = joint.label;
      });
    try {
      window.localStorage.setItem(JOINT_LABEL_STORAGE_KEY, JSON.stringify(payload));
      return true;
    } catch (error) {
      addLog('error', `Không lưu được tên khớp chân: ${error.message || error}`);
      return false;
    }
  }

  function applyStoredJointLabels() {
    try {
      const raw = window.localStorage.getItem(JOINT_LABEL_STORAGE_KEY);
      if (!raw) return;
      const parsed = JSON.parse(raw);
      if (!parsed || typeof parsed !== 'object') return;
      let migrated = false;
      ARM_JOINTS.forEach((joint) => {
        if (!RENAMABLE_JOINT_IDS.has(joint.id)) return;
        const nextLabel = String(parsed[String(joint.id)] || '').trim();
        const deprecatedProbeLabel =
          joint.id === 11 ? 'Hông thử nghiệm 1'
            : joint.id === 12 ? 'Hông thử nghiệm 2'
              : joint.id === 13 ? 'Hông thử nghiệm 1'
                : joint.id === 14 ? 'Hông thử nghiệm 2'
                  : '';
        const deprecatedHeadLabel =
          joint.id === 11 ? 'Đầu ngang' : '';
        if (nextLabel && nextLabel !== deprecatedProbeLabel) {
          if (nextLabel !== deprecatedHeadLabel) {
            joint.label = nextLabel;
          }
        }
        if (nextLabel === deprecatedProbeLabel || nextLabel === deprecatedHeadLabel) migrated = true;
      });
      if (migrated) {
        persistJointLabels();
      }
    } catch (error) {
      addLog('warn', `Không đọc được tên khớp đã lưu: ${error.message || error}`);
    }
  }

  function renderJointLabels() {
    ARM_JOINTS.forEach((joint) => {
      const node = jointLabelNodes[joint.id];
      if (node) node.textContent = joint.label;
    });
    updateSavedArmPoseCopy();
  }

  function renameJoint(jointId) {
    const joint = jointById(jointId);
    if (!joint || !RENAMABLE_JOINT_IDS.has(jointId)) return;
    const nextLabel = window.prompt(`Đổi tên cho motor ${jointId}`, joint.label);
    if (nextLabel === null) return;
    const trimmed = nextLabel.trim();
    if (!trimmed || trimmed === joint.label) return;
    const previousLabel = joint.label;
    joint.label = trimmed;
    if (!persistJointLabels()) {
      joint.label = previousLabel;
      renderJointLabels();
      setArmStatus(`Không lưu được tên mới cho motor ${jointId}.`, 'error');
      return;
    }
    renderJointLabels();
    renderSavedArmPoseList(actionRelay?.state === 'ready');
    setArmStatus(`Đã đổi tên motor ${jointId} thành "${trimmed}".`, 'connected');
    addLog('info', `Đổi tên motor ${jointId}: ${previousLabel} → ${trimmed}`);
  }

  function cloneArmCommands(commands) {
    return (Array.isArray(commands) ? commands : []).map((command) => ({
      motorId: Number(command.motorId),
      angle: Number(command.angle),
      runTimeMs: Number(command.runTimeMs ?? 850),
      interrupted: Boolean(command.interrupted),
    }));
  }

  function formatArmCommands(commands) {
    return cloneArmCommands(commands)
      .map((command) => {
        const joint = ARM_JOINTS.find((item) => item.id === command.motorId);
        return `${joint?.label || command.motorId}: ${command.angle}°`;
      })
      .join(' · ');
  }

  function buildPoseName() {
    const rawName = armPoseNameInput?.value?.trim();
    if (rawName) return rawName;
    return `Pose ${new Date().toLocaleTimeString('vi-VN', { hour12: false })}`;
  }

  function editingArmPose() {
    if (!editingArmPoseId) return null;
    return storedArmPoses.find((pose) => pose.id === editingArmPoseId) || null;
  }

  function syncPoseEditorUi() {
    const editing = editingArmPose();
    if (armPoseEditState) {
      armPoseEditState.textContent = editing
        ? `Đang sửa pose "${editing.name}". Chỉnh slider rồi bấm Lưu đè pose.`
        : 'Đang tạo pose local mới từ trạng thái hiện tại.';
    }
    if (armCaptureButton) {
      armCaptureButton.textContent = editing ? 'Lưu đè pose' : 'Lưu pose hiện tại';
    }
    if (armPoseCancelEditButton) {
      armPoseCancelEditButton.hidden = !editing;
      armPoseCancelEditButton.disabled = sequenceRunInProgress;
    }
  }

  function startEditingPose(pose) {
    if (!pose) return;
    editingArmPoseId = pose.id;
    if (armPoseNameInput) armPoseNameInput.value = pose.name;
    selectSavedArmPose(pose, true);
    syncPoseEditorUi();
    setArmStatus(`Đã nạp pose "${pose.name}" vào chế độ sửa.`, 'connected');
  }

  function clearPoseEditor() {
    editingArmPoseId = null;
    if (armPoseNameInput) armPoseNameInput.value = '';
    syncPoseEditorUi();
  }

  function readStoredArmPoses() {
    try {
      const raw = window.localStorage.getItem(ARM_POSE_STORAGE_KEY);
      if (!raw) return [];
      const parsed = JSON.parse(raw);
      if (!Array.isArray(parsed)) return [];
      return parsed
        .map((entry) => {
          if (!entry || typeof entry !== 'object') return null;
          const merged = cloneArmCommands(ARM_DEFAULT_POSE);
          const incoming = cloneArmCommands(entry.commands);
          incoming.forEach((command) => {
            const target = merged.find((item) => item.motorId === command.motorId);
            if (target) {
              target.angle = command.angle;
              target.runTimeMs = command.runTimeMs;
              target.interrupted = command.interrupted;
            }
          });
          return {
            id: String(entry.id || `${Date.now()}`),
            name: String(entry.name || 'Pose đã lưu'),
            createdAt: String(entry.createdAt || new Date().toISOString()),
            commands: merged,
          };
        })
        .filter(Boolean);
    } catch (error) {
      addLog('warn', `Không đọc được pose cục bộ: ${error.message || error}`);
      return [];
    }
  }

  function persistStoredArmPoses() {
    try {
      window.localStorage.setItem(ARM_POSE_STORAGE_KEY, JSON.stringify(storedArmPoses));
      return true;
    } catch (error) {
      addLog('error', `Không lưu được pose vào máy: ${error.message || error}`);
      return false;
    }
  }

  function readStoredArmSequences() {
    try {
      const raw = window.localStorage.getItem(ARM_SEQUENCE_STORAGE_KEY);
      if (!raw) return [];
      const parsed = JSON.parse(raw);
      if (!Array.isArray(parsed)) return [];
      return parsed
        .map((entry) => {
          if (!entry || typeof entry !== 'object') return null;
          const poseIds = Array.isArray(entry.poseIds)
            ? entry.poseIds.map((value) => String(value)).filter(Boolean)
            : [];
          if (!poseIds.length) return null;
          return {
            id: String(entry.id || `${Date.now()}`),
            name: String(entry.name || 'Action riêng'),
            createdAt: String(entry.createdAt || new Date().toISOString()),
            poseIds,
            diffOnly: entry.diffOnly !== false,
          };
        })
        .filter(Boolean);
    } catch (error) {
      addLog('warn', `Không đọc được action riêng cục bộ: ${error.message || error}`);
      return [];
    }
  }

  function persistStoredArmSequences() {
    try {
      window.localStorage.setItem(ARM_SEQUENCE_STORAGE_KEY, JSON.stringify(storedArmSequences));
      return true;
    } catch (error) {
      addLog('error', `Không lưu được action riêng vào máy: ${error.message || error}`);
      return false;
    }
  }

  function applyCommandsToInputs(commands) {
    const byId = new Map(cloneArmCommands(commands).map((command) => [command.motorId, command]));
    armInputs.forEach((input) => {
      const motorId = Number(input.dataset.motorId);
      const next = byId.get(motorId);
      if (!next) return;
      input.value = String(next.angle);
      updateArmOutput(input);
    });
  }

  function updateSavedArmPoseCopy() {
    if (!armSavedPose) return;
    if (!savedArmPose) {
      armSavedPose.textContent = `Chưa lưu pose nào trên máy này. Default: ${formatArmCommands(ARM_DEFAULT_POSE)}`;
      return;
    }
    armSavedPose.textContent =
      `Đang chọn "${savedArmPose.name}" · ${formatArmCommands(savedArmPose.commands)}`;
  }

  function selectSavedArmPose(pose, syncInputs = false) {
    savedArmPose = pose ? {
      ...pose,
      commands: cloneArmCommands(pose.commands),
    } : null;
    if (syncInputs && savedArmPose) {
      applyCommandsToInputs(savedArmPose.commands);
    }
    updateSavedArmPoseCopy();
    if (typeof actionRelay !== 'undefined') renderActionButtons();
  }

  function selectedPosesInOrder() {
    return storedArmPoses.filter((pose) => selectedSequencePoseIds.has(pose.id));
  }

  function buildSequenceName() {
    const rawName = armSequenceNameInput?.value?.trim();
    if (rawName) return rawName;
    return `Action ${new Date().toLocaleTimeString('vi-VN', { hour12: false })}`;
  }

  function editingArmSequence() {
    if (!editingArmSequenceId) return null;
    return storedArmSequences.find((sequence) => sequence.id === editingArmSequenceId) || null;
  }

  function setSelectedSequencePoseIds(poseIds) {
    selectedSequencePoseIds.clear();
    (Array.isArray(poseIds) ? poseIds : []).forEach((id) => {
      if (id) selectedSequencePoseIds.add(String(id));
    });
  }

  function syncSequenceEditorUi(relayReady = actionRelay?.state === 'ready') {
    const editing = editingArmSequence();
    if (armSequenceEditState) {
      armSequenceEditState.textContent = editing
        ? `Đang sửa action "${editing.name}". Có thể đổi tên, đổi thứ tự pose, bật/tắt diff-only rồi Lưu đè.`
        : 'Đang tạo action riêng mới từ các pose đã tick.';
    }
    if (armSequenceSaveButton) {
      armSequenceSaveButton.textContent = editing ? 'Lưu đè action' : 'Lưu action riêng';
    }
    if (armSequenceCancelEditButton) {
      armSequenceCancelEditButton.hidden = !editing;
      armSequenceCancelEditButton.disabled = sequenceRunInProgress;
    }
    refreshSequenceActions(relayReady);
  }

  function startEditingSequence(sequence) {
    if (!sequence) return;
    editingArmSequenceId = sequence.id;
    if (armSequenceNameInput) armSequenceNameInput.value = sequence.name;
    if (armSequenceDiffOnlyInput) armSequenceDiffOnlyInput.checked = sequence.diffOnly !== false;
    setSelectedSequencePoseIds(sequence.poseIds);
    renderSavedArmPoseList(actionRelay?.state === 'ready');
    renderSavedArmSequenceList(actionRelay?.state === 'ready');
    syncSequenceEditorUi(actionRelay?.state === 'ready');
    setArmStatus(`Đã nạp action "${sequence.name}" vào chế độ sửa.`, 'connected');
  }

  function clearSequenceEditor(relayReady = actionRelay?.state === 'ready') {
    editingArmSequenceId = null;
    if (armSequenceNameInput) armSequenceNameInput.value = '';
    if (armSequenceDiffOnlyInput) armSequenceDiffOnlyInput.checked = true;
    syncSequenceEditorUi(relayReady);
  }

  function summarizePoseNames(poses) {
    return poses.map((pose, index) => `${index + 1}.${pose.name}`).join(' → ');
  }

  function commandsForSequenceStep(previousCommands, nextCommands, diffOnly) {
    const next = cloneArmCommands(nextCommands);
    if (!diffOnly || !previousCommands) return next;
    const previousById = new Map(
      cloneArmCommands(previousCommands).map((command) => [command.motorId, command.angle])
    );
    return next.filter((command) => previousById.get(command.motorId) !== command.angle);
  }

  function estimateCommandDuration(commands) {
    const values = cloneArmCommands(commands).map((command) => Number(command.runTimeMs || 850));
    const maximumRunTimeMs = values.length ? Math.max(...values) : 850;
    return Math.max(
      sequenceStepDelayMs(),
      maximumRunTimeMs + ARM_SEQUENCE_SETTLE_MS
    );
  }

  function sequenceStepDelayMs() {
    const requested = Number(armSequenceStepDelayInput?.value);
    const normalized = Math.min(
      ARM_SEQUENCE_MAX_STEP_MS,
      Math.max(
        ARM_SEQUENCE_MIN_STEP_MS,
        Number.isFinite(requested) ? Math.round(requested) : ARM_SEQUENCE_DEFAULT_STEP_MS
      )
    );
    if (armSequenceStepDelayInput) armSequenceStepDelayInput.value = String(normalized);
    return normalized;
  }

  async function runPoseSequence(poses, options = {}) {
    if (!actionRelay || actionRelay.state !== 'ready') {
      throw new Error('relay_not_ready');
    }
    if (sequenceRunInProgress) {
      throw new Error('sequence_busy');
    }
    const orderedPoses = Array.isArray(poses) ? poses.filter(Boolean) : [];
    if (!orderedPoses.length) {
      throw new Error('sequence_empty');
    }
    sequenceRunInProgress = true;
    renderSavedArmPoseList(true);
    renderSavedArmSequenceList(true);
    const diffOnly = options.diffOnly !== false;
    const label = String(options.label || 'custom_sequence');
    let previousCommands = null;
    let executedSteps = 0;
    try {
      for (let index = 0; index < orderedPoses.length; index += 1) {
        const pose = orderedPoses[index];
        const commands = commandsForSequenceStep(previousCommands, pose.commands, diffOnly);
        selectSavedArmPose(pose, true);
        renderSavedArmPoseList(true);
        if (!commands.length) {
          addLog('info', `Bỏ qua bước ${index + 1}/${orderedPoses.length} "${pose.name}" vì mọi góc giữ nguyên.`);
          previousCommands = pose.commands;
          continue;
        }
        actionRelay.sendArmMove(commands, `sequence:${label}:step_${index + 1}`);
        setArmStatus(`Đang chạy bước ${index + 1}/${orderedPoses.length}: "${pose.name}".`, 'moving');
        addLog('info', `Action "${label}" · bước ${index + 1}/${orderedPoses.length} · ${pose.name} · ${formatArmCommands(commands)}`);
        previousCommands = pose.commands;
        executedSteps += 1;
        await sleepMs(estimateCommandDuration(commands));
      }
      if (executedSteps > 0) {
        setArmStatus(`Đã chạy xong action "${label}".`, 'connected');
        addLog('info', `Đã chạy xong action "${label}".`);
      } else {
        setArmStatus(`Action "${label}" không có khớp nào cần đổi.`, 'warning');
        addLog('warn', `Action "${label}" không có khớp nào cần đổi.`);
      }
      queueArmSnapshot(actionRelay, 350);
    } finally {
      sequenceRunInProgress = false;
      renderSavedArmPoseList(actionRelay.state === 'ready');
      renderSavedArmSequenceList(actionRelay.state === 'ready');
    }
  }

  function moveStoredPose(fromIndex, offset) {
    const targetIndex = fromIndex + offset;
    if (fromIndex < 0 || targetIndex < 0 || fromIndex >= storedArmPoses.length || targetIndex >= storedArmPoses.length) {
      return;
    }
    const next = storedArmPoses.slice();
    const [picked] = next.splice(fromIndex, 1);
    next.splice(targetIndex, 0, picked);
    storedArmPoses = next;
    if (!persistStoredArmPoses()) return;
    renderSavedArmPoseList(actionRelay?.state === 'ready');
    renderSavedArmSequenceList(actionRelay?.state === 'ready');
  }

  function removePoseFromStoredSequences(poseId) {
    const next = storedArmSequences
      .map((sequence) => ({
        ...sequence,
        poseIds: sequence.poseIds.filter((id) => id !== poseId),
      }))
      .filter((sequence) => sequence.poseIds.length > 0);
    const changed = JSON.stringify(next) !== JSON.stringify(storedArmSequences);
    if (!changed) return true;
    const previous = storedArmSequences;
    storedArmSequences = next;
    if (!persistStoredArmSequences()) {
      storedArmSequences = previous;
      return false;
    }
    return true;
  }

  function sequencePoses(sequence) {
    const byId = new Map(storedArmPoses.map((pose) => [pose.id, pose]));
    return (Array.isArray(sequence?.poseIds) ? sequence.poseIds : [])
      .map((id) => byId.get(id))
      .filter(Boolean);
  }

  function refreshSequenceActions(relayReady = actionRelay?.state === 'ready') {
    const selectedCount = selectedPosesInOrder().length;
    if (armSequenceRunSelectedButton) {
      armSequenceRunSelectedButton.disabled = !relayReady || selectedCount === 0 || sequenceRunInProgress;
    }
    if (armSequenceSaveButton) {
      armSequenceSaveButton.disabled = selectedCount === 0 || sequenceRunInProgress;
    }
    if (armSequenceCancelEditButton) {
      armSequenceCancelEditButton.disabled = sequenceRunInProgress;
    }
  }

  function renderSavedArmSequenceList(relayReady = actionRelay?.state === 'ready') {
    if (armSequenceCount) armSequenceCount.textContent = String(storedArmSequences.length);
    if (!armSequenceList) return;
    armSequenceList.replaceChildren();
    refreshSequenceActions(relayReady);
    if (storedArmSequences.length === 0) {
      const empty = document.createElement('p');
      empty.className = 'saved-pose-empty';
      empty.textContent = 'Chưa có action riêng nào được lưu trên máy này.';
      armSequenceList.appendChild(empty);
      return;
    }
    storedArmSequences.forEach((sequence) => {
      const poses = sequencePoses(sequence);
      const item = document.createElement('article');
      item.className = 'saved-sequence-item';

      const header = document.createElement('header');
      const copy = document.createElement('div');
      copy.className = 'saved-pose-title-block';

      const title = document.createElement('div');
      title.className = 'saved-pose-name';
      title.textContent = sequence.name;

      const time = document.createElement('div');
      time.className = 'saved-pose-time';
      time.textContent = new Date(sequence.createdAt).toLocaleString('vi-VN', { hour12: false });

      copy.append(title, time);
      header.appendChild(copy);
      item.appendChild(header);

      const summary = document.createElement('div');
      summary.className = 'saved-pose-summary';
      summary.textContent = poses.length
        ? `${summarizePoseNames(poses)} · ${sequence.diffOnly ? 'bỏ qua khớp không đổi' : 'gửi đủ mọi khớp'}`
        : 'Action này đang thiếu pose gốc.';
      item.appendChild(summary);

      const actions = document.createElement('div');
      actions.className = 'saved-pose-actions';

      const editButton = document.createElement('button');
      editButton.type = 'button';
      editButton.className = 'button button-secondary';
      editButton.textContent = 'Sửa';
      editButton.disabled = sequenceRunInProgress || poses.length === 0;
      editButton.addEventListener('click', () => {
        startEditingSequence(sequence);
      });

      const runButton = document.createElement('button');
      runButton.type = 'button';
      runButton.className = 'button button-primary';
      runButton.textContent = sequenceRunInProgress ? 'Đang chạy…' : 'Chạy action';
      runButton.disabled = !relayReady || sequenceRunInProgress || poses.length === 0;
      runButton.addEventListener('click', async () => {
        try {
          await runPoseSequence(poses, {
            label: sequence.name,
            diffOnly: sequence.diffOnly,
          });
        } catch (error) {
          setArmStatus(`Không chạy được action "${sequence.name}": ${error.message || error}`, 'error');
          addLog('error', `Không chạy được action "${sequence.name}": ${error.message || error}`);
        }
      });

      const deleteButton = document.createElement('button');
      deleteButton.type = 'button';
      deleteButton.className = 'button button-secondary';
      deleteButton.textContent = 'Xóa';
      deleteButton.disabled = sequenceRunInProgress;
      deleteButton.addEventListener('click', () => {
        const previous = storedArmSequences.slice();
        storedArmSequences = storedArmSequences.filter((entry) => entry.id !== sequence.id);
        if (!persistStoredArmSequences()) {
          storedArmSequences = previous;
          renderSavedArmSequenceList(relayReady);
          setArmStatus(`Không xóa được action "${sequence.name}".`, 'error');
          return;
        }
        renderSavedArmSequenceList(relayReady);
        setArmStatus(`Đã xóa action "${sequence.name}".`, 'connected');
      });

      actions.append(editButton, runButton, deleteButton);
      item.appendChild(actions);
      armSequenceList.appendChild(item);
    });

    syncSequenceEditorUi(relayReady);
  }

  function renderSavedArmPoseList(relayReady = actionRelay?.state === 'ready') {
    if (armPoseCount) armPoseCount.textContent = String(storedArmPoses.length);
    if (!armPoseList) return;
    armPoseList.replaceChildren();

    if (storedArmPoses.length === 0) {
      const empty = document.createElement('p');
      empty.className = 'saved-pose-empty';
      empty.textContent = 'Chưa có pose nào được lưu trên máy này.';
      armPoseList.appendChild(empty);
      updateSavedArmPoseCopy();
      return;
    }

    storedArmPoses.forEach((pose) => {
      const item = document.createElement('article');
      item.className = 'saved-pose-item';
      item.dataset.selected = String(savedArmPose?.id === pose.id);

      const header = document.createElement('header');
      const selection = document.createElement('label');
      selection.className = 'saved-pose-select';
      const selectionInput = document.createElement('input');
      selectionInput.type = 'checkbox';
      selectionInput.checked = selectedSequencePoseIds.has(pose.id);
      selectionInput.disabled = sequenceRunInProgress;
      selectionInput.addEventListener('change', () => {
        if (selectionInput.checked) selectedSequencePoseIds.add(pose.id);
        else selectedSequencePoseIds.delete(pose.id);
        item.dataset.picked = String(selectionInput.checked);
        refreshSequenceActions(relayReady);
      });
      const selectionCopy = document.createElement('span');
      selectionCopy.textContent = 'Tick';
      selection.append(selectionInput, selectionCopy);

      const copy = document.createElement('div');
      copy.className = 'saved-pose-title-block';

      const title = document.createElement('div');
      title.className = 'saved-pose-name';
      title.textContent = pose.name;

      const time = document.createElement('div');
      time.className = 'saved-pose-time';
      time.textContent = new Date(pose.createdAt).toLocaleString('vi-VN', { hour12: false });

      copy.append(title, time);
      header.append(selection, copy);
      item.appendChild(header);
      item.dataset.picked = String(selectedSequencePoseIds.has(pose.id));

      const summary = document.createElement('div');
      summary.className = 'saved-pose-summary';
      summary.textContent = formatArmCommands(pose.commands);
      item.appendChild(summary);

      const renameRow = document.createElement('div');
      renameRow.className = 'saved-pose-rename-row';

      const renameInput = document.createElement('input');
      renameInput.type = 'text';
      renameInput.maxLength = 48;
      renameInput.className = 'search-input saved-pose-rename-input';
      renameInput.value = pose.name;
      renameInput.setAttribute('aria-label', `Tên pose ${pose.name}`);

      const renameButton = document.createElement('button');
      renameButton.type = 'button';
      renameButton.className = 'button button-secondary';
      renameButton.textContent = 'Đổi tên';
      renameButton.addEventListener('click', () => {
        const nextName = renameInput.value.trim();
        if (!nextName || nextName === pose.name) return;
        const previousPoses = storedArmPoses.map((entry) => ({ ...entry }));
        storedArmPoses = storedArmPoses.map((entry) => (
          entry.id === pose.id ? { ...entry, name: nextName } : entry
        ));
        if (!persistStoredArmPoses()) {
          storedArmPoses = previousPoses;
          renderSavedArmPoseList(relayReady);
          setArmStatus(`Không đổi tên được pose "${pose.name}".`, 'error');
          return;
        }
        if (savedArmPose?.id === pose.id) {
          selectSavedArmPose(storedArmPoses.find((entry) => entry.id === pose.id) || null, false);
        }
        renderSavedArmPoseList(relayReady);
        setArmStatus(`Đã đổi tên pose thành "${nextName}".`, 'connected');
      });

      renameRow.append(renameInput, renameButton);
      item.appendChild(renameRow);

      const actions = document.createElement('div');
      actions.className = 'saved-pose-actions';

      const upButton = document.createElement('button');
      upButton.type = 'button';
      upButton.className = 'button button-secondary saved-pose-order-button';
      upButton.textContent = '↑';
      upButton.disabled = sequenceRunInProgress || storedArmPoses.indexOf(pose) === 0;
      upButton.addEventListener('click', () => {
        moveStoredPose(storedArmPoses.indexOf(pose), -1);
      });

      const downButton = document.createElement('button');
      downButton.type = 'button';
      downButton.className = 'button button-secondary saved-pose-order-button';
      downButton.textContent = '↓';
      downButton.disabled = sequenceRunInProgress || storedArmPoses.indexOf(pose) === storedArmPoses.length - 1;
      downButton.addEventListener('click', () => {
        moveStoredPose(storedArmPoses.indexOf(pose), 1);
      });

      const runButton = document.createElement('button');
      runButton.type = 'button';
      runButton.className = 'button button-primary';
      runButton.textContent = sequenceRunInProgress ? 'Đang chạy…' : 'Chạy pose';
      runButton.disabled = !relayReady || sequenceRunInProgress;
      runButton.addEventListener('click', async () => {
        try {
          selectSavedArmPose(pose, true);
          actionRelay.sendArmMove(pose.commands, `saved_pose:${pose.name}`);
          setArmStatus(`Đang gọi pose "${pose.name}".`, 'moving');
          addLog('info', `Đã gọi pose "${pose.name}".`);
          renderSavedArmPoseList(true);
        } catch (error) {
          setArmStatus(`Không gọi được pose "${pose.name}": ${error.message || error}`, 'error');
          addLog('error', `Không gọi được pose "${pose.name}": ${error.message || error}`);
        }
      });

      const editButton = document.createElement('button');
      editButton.type = 'button';
      editButton.className = 'button button-secondary';
      editButton.textContent = 'Sửa pose';
      editButton.disabled = sequenceRunInProgress;
      editButton.addEventListener('click', () => {
        startEditingPose(pose);
      });

      const deleteButton = document.createElement('button');
      deleteButton.type = 'button';
      deleteButton.className = 'button button-secondary';
      deleteButton.textContent = 'Xóa';
      deleteButton.disabled = sequenceRunInProgress;
      deleteButton.addEventListener('click', () => {
        const previousPoses = storedArmPoses.slice();
        storedArmPoses = storedArmPoses.filter((entry) => entry.id !== pose.id);
        if (!persistStoredArmPoses()) {
          storedArmPoses = previousPoses;
          renderSavedArmPoseList(relayReady);
          setArmStatus(`Không xóa được pose "${pose.name}" khỏi local machine.`, 'error');
          return;
        }
        if (savedArmPose?.id === pose.id) {
          selectSavedArmPose(storedArmPoses[0] || null, false);
        }
        if (editingArmPoseId === pose.id) {
          clearPoseEditor();
        }
        selectedSequencePoseIds.delete(pose.id);
        if (!removePoseFromStoredSequences(pose.id)) {
          storedArmPoses = previousPoses;
          persistStoredArmPoses();
          renderSavedArmPoseList(relayReady);
          setArmStatus(`Không cập nhật được action riêng sau khi xóa pose "${pose.name}".`, 'error');
          return;
        }
        renderSavedArmPoseList(relayReady);
        renderSavedArmSequenceList(relayReady);
        setArmStatus(`Đã xóa pose "${pose.name}" khỏi máy này.`, 'connected');
      });

      actions.append(upButton, downButton, runButton, editButton, deleteButton);
      item.appendChild(actions);
      armPoseList.appendChild(item);
    });

    refreshSequenceActions(relayReady);
    updateSavedArmPoseCopy();
    syncPoseEditorUi();
  }

  function queueArmSnapshot(actionRelay, delayMs = 1000) {
    if (!actionRelay) return;
    if (pendingArmSnapshotTimer !== null) window.clearTimeout(pendingArmSnapshotTimer);
    pendingArmSnapshotTimer = window.setTimeout(() => {
      pendingArmSnapshotTimer = null;
      try {
        actionRelay.requestArmSnapshot();
      } catch (error) {
        addLog('error', `Không đọc được pose: ${error.message || error}`);
      }
    }, delayMs);
  }

  function applyArmSnapshot(payload) {
    const joints = Array.isArray(payload?.joints) ? payload.joints : [];
    const byId = new Map(joints.map((joint) => [Number(joint.id), joint]));
    const missing = [];
    const unsupported = [];
    ARM_JOINTS.forEach((joint) => {
      const input = armInputs.find((candidate) => Number(candidate.dataset.motorId) === joint.id);
      const snapshot = byId.get(joint.id);
      if (!input || !snapshot) return;
      if (snapshot.supported === false) {
        unsupported.push(joint.label);
        return;
      }
      input.min = String(snapshot.min ?? joint.min);
      input.max = String(snapshot.max ?? joint.max);
      const nextAngle = Number(snapshot.angle);
      if (!Number.isFinite(nextAngle) || snapshot.available === false) {
        missing.push(joint.label);
        return;
      }
      input.value = String(nextAngle);
      updateArmOutput(input);
    });
    const detailSuffix = [
      missing.length ? `thiếu góc: ${missing.join(', ')}` : '',
      unsupported.length ? `không có trên robot này: ${unsupported.join(', ')}` : '',
    ].filter(Boolean).join(' · ');
    setArmStatus(
      detailSuffix ? `Đã đồng bộ pose, ${detailSuffix}.` : 'Đã đồng bộ pose hiện tại từ robot.',
      detailSuffix ? 'warning' : 'connected'
    );
    addLog(
      'info',
      `Pose snapshot: ${joints.map((joint) => (
        joint.available === false || !Number.isFinite(Number(joint.angle))
          ? `${joint.label || joint.id}=n/a`
          : `${joint.label || joint.id}=${joint.angle}°`
      )).join(' · ')}`
    );
  }

  function actionDisabled(entry, actionRelay) {
    if (!actionRelay || actionRelay.state !== 'ready') return true;
    if (entry?.local) {
      return !actionRelay.canSendLockedForward()
        || !window.AlphaLockedForward?.snapshotPose(savedArmPose);
    }
    return false;
  }

  function setLockedForwardArmed(armed, reason = 'operator') {
    const next = !!armed;
    if (!next && lockedForwardController) {
      lockedForwardController.releaseCurrent(reason);
    }
    lockedForwardArmed = next;
    if (next) {
      setActionMessage(`Đã chọn "${savedArmPose?.name || 'pose local'}" · giữ W để Alpha đi tới`);
      addLog('info', `Đã arm đi tới khóa tay bằng pose "${savedArmPose?.name || 'unknown'}".`);
    } else if (reason !== 'transport_loss') {
      setActionMessage('Đã tắt điều khiển Alpha bằng phím W');
    }
    renderActionButtons();
  }

  function renderLockedForwardState(change) {
    const status = change.status || {};
    const details = [
      status.poseName ? `Pose ${status.poseName}` : '',
      status.holdId ? `hold ${status.holdId}` : '',
      status.actionId ? `action ${status.actionId}` : '',
      status.stage ? `stage ${status.stage}` : '',
      status.cacheState ? `cache ${status.cacheState}` : '',
    ].filter(Boolean).join(' · ');
    if (status.error) {
      setActionMessage(`Locked-forward lỗi: ${status.error}${details ? ` · ${details}` : ''}`);
      addLog('error', `Locked-forward lỗi: ${status.error}${details ? ` · ${details}` : ''}`);
    } else if (change.state === 'ACTIVE') {
      setActionMessage(`Alpha đang đi tới · ${details}`);
    } else if (change.state === 'PREPARING') {
      setActionMessage(`Android đang chuẩn bị locked-forward · ${details}`);
    } else if (status.terminalState) {
      const reason = status.reason ? ` · ${status.reason}` : '';
      setActionMessage(`Locked-forward đã dừng · ${status.terminalState}${reason}`);
      addLog('info', `Locked-forward đã dừng · ${status.terminalState}${reason}`);
    }
    renderActionButtons();
  }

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
      addLog(change.state === 'error' ? 'error' : 'info', `Camera: ${change.message}`);
    },
  });

  const actionFeaturesEnabled = !embedMode
    && !!window.AlphaActionCatalog
    && !!window.AlphaActionRelay;
  const catalog = actionFeaturesEnabled ? window.AlphaActionCatalog : null;
  const armPoseFeaturesEnabled = actionFeaturesEnabled && !!armPoseCard && !armPoseCard.hidden;
  const actionRelay = actionFeaturesEnabled
    ? new window.AlphaActionRelay.RobotActionRelay({
      serial: root.dataset.robotSerial,
      bearer: root.dataset.relayBearer,
      onState(change) {
        if (actionRelayState) actionRelayState.dataset.state = change.state;
        if (actionRelayStateLabel) {
          actionRelayStateLabel.textContent = relayLabels[change.state] || change.state;
        }
        if (actionLastEvent && change.message) {
          actionLastEvent.textContent = change.message;
        }
        addLog(change.state === 'error' ? 'error' : 'info', change.message);
        if (lockedForwardController) {
          if (change.state === 'ready') {
            lockedForwardController.setControlsEnabled(true);
          } else {
            lockedForwardController.handleTransportLoss();
            lockedForwardController.setControlsEnabled(false);
            lockedForwardArmed = false;
          }
        }
        if (armPoseFeaturesEnabled) {
          setArmControlsEnabled(change.state === 'ready');
          if (change.state === 'ready') {
            setArmStatus('Relay sẵn sàng. Có thể đọc và áp dụng pose tay/chân.', 'connected');
          } else {
            setArmStatus('Đang chờ relay điều khiển sẵn sàng để đọc pose.', change.state);
          }
        }
        renderActionButtons();
      },
      onMessage(frame) {
        const payload = frame.payload;
        if (!payload || typeof payload !== 'object') return;
        if (lockedForwardController?.handleRelayMessage(payload)) {
          return;
        }
        if (armPoseFeaturesEnabled && payload.type === 'arm_snapshot' && payload.status === 'ok') {
          applyArmSnapshot(payload);
          return;
        }
        if (armPoseFeaturesEnabled && payload.type === 'arm_move_result') {
          if (payload.status === 'ok') {
            setArmStatus('Robot đã nhận lệnh pose.', 'moving');
            addLog('info', `Pose move OK${payload.label ? ` · ${payload.label}` : ''}`);
            queueArmSnapshot(actionRelay, 1200);
          } else {
          setArmStatus(`Pose move lỗi: ${payload.message || payload.code || 'unknown'}`, 'error');
          addLog('error', `Pose move lỗi: ${payload.message || payload.code || 'unknown'}`);
          }
          return;
        }
        if (armPoseFeaturesEnabled && payload.type === 'error' && String(payload.code || '').startsWith('arm_')) {
          setArmStatus(`Pose relay lỗi: ${payload.code}`, 'error');
        }
      },
      onLog(event) {
        addLog(event.level, event.message);
      },
    })
    : null;

  if (actionRelay && window.AlphaLockedForward) {
    lockedForwardController =
      new window.AlphaLockedForward.LockedForwardHoldController({
        relay: actionRelay,
        heartbeatIntervalMs: 100,
        onState: renderLockedForwardState,
      });
    lockedForwardController.setControlsEnabled(false);
  }

  function renderActionChip(entry) {
    const button = document.createElement('button');
    button.type = 'button';
    button.className = 'action-chip';
    button.disabled = actionDisabled(entry, actionRelay);

    const main = document.createElement('div');
    main.className = 'action-chip-main';

    const title = document.createElement('span');
    title.className = 'action-chip-id';
    title.textContent = entry.local && lockedForwardArmed
      ? `${entry.label || entry.id} · giữ W`
      : (entry.label || entry.id);
    main.appendChild(title);

    const badges = document.createElement('div');
    badges.className = 'action-chip-badges';

    if (entry.unsafe) {
      const badge = document.createElement('span');
      badge.className = 'action-badge action-badge-danger';
      badge.textContent = 'unsafe';
      badges.appendChild(badge);
    }
    if (entry.custom) {
      const badge = document.createElement('span');
      badge.className = 'action-badge action-badge-accent';
      badge.textContent = 'custom';
      badges.appendChild(badge);
    }
    if (entry.local) {
      const badge = document.createElement('span');
      badge.className = 'action-badge action-badge-accent';
      badge.textContent = 'local';
      badges.appendChild(badge);
    }
    if (badges.childNodes.length > 0) main.appendChild(badges);

    const icon = document.createElement('span');
    icon.textContent = entry.local ? (lockedForwardArmed ? 'W' : '⌨') : '▶';
    icon.setAttribute('aria-hidden', 'true');

    button.append(main, icon);
    button.addEventListener('click', () => {
      if (entry.local) {
        if (lockedForwardArmed) {
          setLockedForwardArmed(false, 'operator_disarm');
        } else if (!savedArmPose) {
          setActionMessage('Hãy chọn một pose local đủ motor 1–4 trước.');
        } else {
          setLockedForwardArmed(true);
        }
        return;
      }
      if (entry.unsafe) {
        const accepted = window.confirm(
          `Action ${entry.id} đang bị runtime đánh dấu unsafe.\n\nBạn có chắc muốn gửi lệnh này tới robot không?`
        );
        if (!accepted) return;
      }
      try {
        actionRelay.sendAction(entry);
        setActionMessage(`Đã gửi action ${entry.id}`);
      } catch (error) {
        setActionMessage(`Không gửi được ${entry.id}: ${error.message || error}`);
      }
    });

    return button;
  }

  function renderCuratedGroups() {
    if (!catalog || !curatedActionGroups) return;
    curatedActionGroups.replaceChildren();
    catalog.CURATED_GROUPS.forEach((group) => {
      const section = document.createElement('section');
      section.className = 'action-group';

      const heading = document.createElement('h3');
      heading.textContent = group.title;
      section.appendChild(heading);

      const copy = document.createElement('p');
      copy.textContent = group.description;
      section.appendChild(copy);

      const list = document.createElement('div');
      list.className = 'action-list';
      if (group.key === 'movement') {
        list.appendChild(renderActionChip(FORWARD_LOCKED_ARMS_ACTION));
      }
      group.actionIds.forEach((actionId) => {
        if (actionId === 'forward_locked_arms') return;
        list.appendChild(renderActionChip(catalog.getActionEntry(actionId)));
      });
      section.appendChild(list);
      curatedActionGroups.appendChild(section);
    });
  }

  function renderAdvancedGroups() {
    if (!catalog || !advancedActionGroups) return;
    advancedActionGroups.replaceChildren();
    catalog.getAdvancedGroups(advancedSearch ? advancedSearch.value : '').forEach((group) => {
      const section = document.createElement('section');
      section.className = 'advanced-group';

      const heading = document.createElement('h3');
      heading.textContent = `${group.title} · ${group.actionIds.length}`;
      section.appendChild(heading);

      const copy = document.createElement('p');
      copy.textContent = group.description;
      section.appendChild(copy);

      const list = document.createElement('div');
      list.className = 'advanced-list';
      group.actionIds.forEach((actionId) => {
        if (actionId === 'forward_locked_arms') return;
        list.appendChild(renderActionChip(catalog.getActionEntry(actionId)));
      });
      section.appendChild(list);

      advancedActionGroups.appendChild(section);
    });
  }

  function renderActionButtons() {
    if (!catalog || !actionRelay) return;
    renderCuratedGroups();
    renderAdvancedGroups();
    if (actionCount) actionCount.textContent = String(catalog.ACTION_COUNT);
    if (unsafeCount) unsafeCount.textContent = String(catalog.UNSAFE_COUNT);
    if (actionStopButton) actionStopButton.disabled = actionRelay.state !== 'ready';
  }

  function applyRotation() {
    const width = video.clientWidth || 16;
    const height = video.clientHeight || 9;
    const coverScale = Math.max(width / height, height / width);
    const fitScale = rotation === 90 || rotation === 270 ? coverScale : 1;
    video.dataset.rotation = String(rotation);
    video.style.transform = `rotate(${rotation}deg) scale(${fitScale})`;
    rotateButton.textContent = rotation === 0 ? 'Xoay 90°' : `Góc ${rotation}°`;
    rotateButton.setAttribute('aria-label', `Góc camera hiện tại ${rotation} độ`);
  }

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

  if (actionFeaturesEnabled) {
    renderActionButtons();
    actionRelay.connect();
    if (armPoseFeaturesEnabled) {
      applyStoredJointLabels();
      renderJointLabels();
      storedArmPoses = readStoredArmPoses();
      storedArmSequences = readStoredArmSequences();
      if (storedArmPoses[0]) {
        selectSavedArmPose(storedArmPoses[0], true);
      } else {
        selectSavedArmPose(null, false);
        applyCommandsToInputs(ARM_DEFAULT_POSE);
      }
      armInputs.forEach((input) => {
        updateArmOutput(input);
        input.addEventListener('input', () => updateArmOutput(input));
      });
      setArmControlsEnabled(false);
      setArmStatus('Đang chờ relay điều khiển sẵn sàng để đọc pose.', 'idle');
      renderSavedArmPoseList(false);
      renderSavedArmSequenceList(false);
      clearPoseEditor();
      clearSequenceEditor(false);
    }
  }

  if (armPoseFeaturesEnabled) {
    jointRenameButtons.forEach((button) => {
      button.addEventListener('click', () => {
        renameJoint(Number(button.dataset.renameJoint));
      });
    });
  }

  startButton.addEventListener('click', start);
  rotateButton.addEventListener('click', () => {
    rotation = (rotation + 90) % 360;
    applyRotation();
  });
  window.addEventListener('resize', applyRotation);
  stopButton.addEventListener('click', async () => {
    stopMonitor();
    await viewer.stop({ notifyPublisher: true });
  });
  if (actionFeaturesEnabled && advancedSearch) {
    advancedSearch.addEventListener('input', renderAdvancedGroups);
  }
  if (actionFeaturesEnabled && advancedToggleButton && advancedPanel) {
    advancedToggleButton.addEventListener('click', () => {
      advancedOpen = !advancedOpen;
      advancedPanel.hidden = !advancedOpen;
      advancedToggleButton.setAttribute('aria-expanded', String(advancedOpen));
      advancedToggleButton.textContent = advancedOpen ? 'Ẩn full catalog' : 'Mở full catalog';
      if (advancedOpen) renderAdvancedGroups();
    });
  }
  if (actionFeaturesEnabled && actionStopButton) {
    actionStopButton.addEventListener('click', () => {
      try {
        setLockedForwardArmed(false, 'stop_button');
        actionRelay.sendStop();
        setActionMessage('Đã gửi stop tới robot');
      } catch (error) {
        setActionMessage(`Không gửi được stop: ${error.message || error}`);
      }
    });
  }
  if (armPoseFeaturesEnabled && armRefreshButton) {
    armRefreshButton.addEventListener('click', () => {
      try {
        actionRelay.requestArmSnapshot();
        setArmStatus('Đang đọc pose trực tiếp từ robot…', 'connecting');
      } catch (error) {
        setArmStatus(`Không đọc được pose: ${error.message || error}`, 'error');
        addLog('error', `Không đọc được pose: ${error.message || error}`);
      }
    });
  }
  if (armPoseFeaturesEnabled && armApplyButton) {
    armApplyButton.addEventListener('click', () => {
      try {
        actionRelay.sendArmMove(currentArmCommands(), 'manual_apply');
        setArmStatus('Đã gửi pose mới, đang chờ robot chạy.', 'moving');
      } catch (error) {
        setArmStatus(`Không gửi được pose: ${error.message || error}`, 'error');
        addLog('error', `Không gửi được pose: ${error.message || error}`);
      }
    });
  }
  if (armPoseFeaturesEnabled && armCaptureButton) {
    armCaptureButton.addEventListener('click', () => {
      const editing = editingArmPose();
      const nextName = buildPoseName();
      const shouldForkNewPose = !!editing && nextName !== editing.name;
      const nextPose = {
        id: !editing || shouldForkNewPose
          ? `${Date.now()}-${Math.random().toString(16).slice(2, 8)}`
          : editing.id,
        name: nextName,
        createdAt: !editing || shouldForkNewPose
          ? new Date().toISOString()
          : editing.createdAt,
        commands: currentArmCommands(),
      };
      const previous = storedArmPoses.slice();
      if (editing && !shouldForkNewPose) {
        storedArmPoses = storedArmPoses.map((entry) => (
          entry.id === editing.id
            ? { ...nextPose, commands: cloneArmCommands(nextPose.commands) }
            : entry
        ));
      } else {
        storedArmPoses.unshift({
          ...nextPose,
          commands: cloneArmCommands(nextPose.commands),
        });
        storedArmPoses = storedArmPoses.slice(0, ARM_POSE_STORAGE_LIMIT);
      }
      if (!persistStoredArmPoses()) {
        storedArmPoses = previous;
        setArmStatus('Không lưu được pose vào local machine.', 'error');
        return;
      }
      clearPoseEditor();
      selectSavedArmPose(nextPose, false);
      renderSavedArmPoseList(actionRelay.state === 'ready');
      setArmStatus(
        `${editing ? (shouldForkNewPose ? 'Đã lưu pose mới từ bản sửa' : 'Đã cập nhật') : 'Đã lưu'} pose "${nextPose.name}" vào local machine.`,
        'connected'
      );
      addLog(
        'info',
        `${editing ? (shouldForkNewPose ? `Đã lưu pose mới "${nextPose.name}" từ pose "${editing.name}".` : `Đã cập nhật pose "${nextPose.name}".`) : `Đã lưu pose "${nextPose.name}" vào local machine.`}`
      );
    });
  }
  if (armPoseFeaturesEnabled && armPoseCancelEditButton) {
    armPoseCancelEditButton.addEventListener('click', () => {
      clearPoseEditor();
      renderSavedArmPoseList(actionRelay.state === 'ready');
      setArmStatus('Đã thoát chế độ sửa pose local.', 'connected');
    });
  }
  if (armPoseFeaturesEnabled && armSequenceRunSelectedButton) {
    armSequenceRunSelectedButton.addEventListener('click', async () => {
      const poses = selectedPosesInOrder();
      if (!poses.length) {
        setArmStatus('Hãy tick ít nhất một pose để chạy theo thứ tự.', 'warning');
        return;
      }
      try {
        await runPoseSequence(poses, {
          label: buildSequenceName(),
          diffOnly: armSequenceDiffOnlyInput?.checked !== false,
        });
      } catch (error) {
        setArmStatus(`Không chạy được chuỗi pose: ${error.message || error}`, 'error');
        addLog('error', `Không chạy được chuỗi pose: ${error.message || error}`);
      }
    });
  }
  if (armPoseFeaturesEnabled && armSequenceSaveButton) {
    armSequenceSaveButton.addEventListener('click', () => {
      const poses = selectedPosesInOrder();
      if (!poses.length) {
        setArmStatus('Hãy tick pose trước khi lưu action riêng.', 'warning');
        return;
      }
      const editing = editingArmSequence();
      const nextSequence = {
        id: editing?.id || `${Date.now()}-${Math.random().toString(16).slice(2, 8)}`,
        name: buildSequenceName(),
        createdAt: editing?.createdAt || new Date().toISOString(),
        poseIds: poses.map((pose) => pose.id),
        diffOnly: armSequenceDiffOnlyInput?.checked !== false,
      };
      const previous = storedArmSequences.slice();
      if (editing) {
        storedArmSequences = storedArmSequences.map((entry) => (
          entry.id === editing.id ? nextSequence : entry
        ));
      } else {
        storedArmSequences.unshift(nextSequence);
        storedArmSequences = storedArmSequences.slice(0, ARM_SEQUENCE_STORAGE_LIMIT);
      }
      if (!persistStoredArmSequences()) {
        storedArmSequences = previous;
        setArmStatus('Không lưu được action riêng vào local machine.', 'error');
        return;
      }
      clearSequenceEditor(actionRelay.state === 'ready');
      renderSavedArmSequenceList(actionRelay.state === 'ready');
      setArmStatus(
        `${editing ? 'Đã cập nhật' : 'Đã lưu'} action "${nextSequence.name}" với ${poses.length} bước.`,
        'connected'
      );
      addLog('info', `${editing ? 'Đã cập nhật' : 'Đã lưu'} action "${nextSequence.name}" · ${summarizePoseNames(poses)}`);
    });
  }
  if (armPoseFeaturesEnabled && armSequenceCancelEditButton) {
    armSequenceCancelEditButton.addEventListener('click', () => {
      clearSequenceEditor(actionRelay.state === 'ready');
      renderSavedArmSequenceList(actionRelay.state === 'ready');
      setArmStatus('Đã thoát chế độ sửa action riêng.', 'connected');
    });
  }
  if (armPoseFeaturesEnabled && armResetAllButton) {
    armResetAllButton.addEventListener('click', () => {
      try {
        const fullResetPose = ARM_DEFAULT_POSE.map((command) => ({
          ...command,
          angle: 120,
        }));
        applyCommandsToInputs(fullResetPose);
        actionRelay.sendArmMove(fullResetPose, 'reset_all_120');
        setArmStatus('Đang reset toàn thân về 120°.', 'moving');
        addLog('info', `Đã gửi reset toàn thân 120°: ${formatArmCommands(fullResetPose)}`);
      } catch (error) {
        setArmStatus(`Không reset được toàn thân về 120°: ${error.message || error}`, 'error');
        addLog('error', `Không reset được toàn thân về 120°: ${error.message || error}`);
      }
    });
  }
  if (armPoseFeaturesEnabled && armResetUpperButton) {
    armResetUpperButton.addEventListener('click', () => {
      try {
        const upperDefaultPose = filterPoseCommands(ARM_DEFAULT_POSE, UPPER_BODY_IDS);
        applyCommandsToInputs(upperDefaultPose);
        actionRelay.sendArmMove(upperDefaultPose, 'default_upper_pose');
        setArmStatus('Đang reset tay về default pose.', 'moving');
        addLog('info', `Đã gửi default tay: ${formatArmCommands(upperDefaultPose)}`);
      } catch (error) {
        setArmStatus(`Không reset được tay về default: ${error.message || error}`, 'error');
        addLog('error', `Không reset được tay về default: ${error.message || error}`);
      }
    });
  }
  if (armPoseFeaturesEnabled && armResetLowerButton) {
    armResetLowerButton.addEventListener('click', () => {
      try {
        const lowerDefaultPose = filterPoseCommands(ARM_DEFAULT_POSE, LOWER_BODY_IDS);
        applyCommandsToInputs(lowerDefaultPose);
        actionRelay.sendArmMove(lowerDefaultPose, 'default_lower_pose');
        setArmStatus('Đang reset chân 5–10 về default pose.', 'moving');
        addLog('info', `Đã gửi default chân: ${formatArmCommands(lowerDefaultPose)}`);
      } catch (error) {
        setArmStatus(`Không reset được chân về default: ${error.message || error}`, 'error');
        addLog('error', `Không reset được chân về default: ${error.message || error}`);
      }
    });
  }
  window.addEventListener('pagehide', () => {
    if (lockedForwardController) lockedForwardController.handlePageHide();
    lockedForwardArmed = false;
    stopMonitor();
    if (actionRelay) actionRelay.disconnect();
    if (pendingArmSnapshotTimer !== null) window.clearTimeout(pendingArmSnapshotTimer);
    void viewer.stop({ notifyPublisher: false });
  });

  applyRotation();
  void start();

  if (lockedForwardController) {
    const isInteractiveTarget = (event) => event.target?.closest
      && event.target.closest('input, button, textarea, select');
    window.addEventListener('keydown', (event) => {
      if (!lockedForwardArmed || event.code !== 'KeyW' || isInteractiveTarget(event)) return;
      event.preventDefault();
      event.stopImmediatePropagation();
      if (!lockedForwardController.handleKeyDown(event, savedArmPose)
          && lockedForwardController.state === 'IDLE' && !event.repeat) {
        setActionMessage('Không thể đi tới: kiểm tra pose local và relay Alpha.');
      }
    });
    window.addEventListener('keyup', (event) => {
      if (!lockedForwardArmed || event.code !== 'KeyW') return;
      event.preventDefault();
      event.stopImmediatePropagation();
      lockedForwardController.handleKeyUp(event);
    });
    window.addEventListener('blur', () => {
      lockedForwardController.handleBlur();
    });
    document.addEventListener('visibilitychange', () => {
      lockedForwardController.handleVisibilityChange(document.hidden);
    });
  }

  if (embedMode) return;

  const mbotStatus = document.getElementById('mbotStatus');
  const mbotStatusDot = document.getElementById('mbotStatusDot');
  const connectButton = document.getElementById('btnMbotConnect');
  const emergencyStopButton = document.getElementById('btnMbotStop');
  const speedInput = document.getElementById('mbotSpeed');
  const speedValue = document.getElementById('mbotSpeedValue');
  const driveButtons = Array.from(document.querySelectorAll('[data-direction]'));

  if (!window.MBotWifi || !connectButton) return;

  const mbot = new window.MBotWifi.MbotWifiController({
    onState(change) {
      mbotStatusDot.dataset.state = change.state;
      mbotStatus.textContent = change.message;
      connectButton.textContent = change.connected ? 'Ngắt mini-mbot' : 'Kết nối mini-mbot';
      connectButton.disabled = change.state === 'connecting';
      driveButtons.forEach((button) => {
        button.disabled = !change.connected;
        button.dataset.active =
          String(change.direction === button.dataset.direction);
      });
      emergencyStopButton.disabled = !change.connected;
      addLog(
        change.state === 'error' ? 'error' : change.state === 'connecting' ? 'warn' : 'info',
        change.message
      );
    },
  });
  window.mbotController = mbot;

  if (!mbot.isSupported()) {
    mbotStatusDot.dataset.state = 'error';
    mbotStatus.textContent = 'Trình duyệt này không hỗ trợ WebSocket.';
    connectButton.disabled = true;
  } else {
    driveButtons.forEach((button) => { button.disabled = true; });
    emergencyStopButton.disabled = true;
  }

  connectButton.addEventListener('click', async () => {
    if (mbot.isConnected()) await mbot.disconnect();
    else await mbot.connect();
  });
  void mbot.connect();
  addLog('info', 'Trang mini-mbot đã khởi động.');

  speedInput.addEventListener('input', () => {
    mbot.setSpeed(speedInput.value);
    speedValue.value = `${mbot.speed}%`;
  });

  function pressDirection(button, event) {
    if (event.type === 'pointerdown') {
      event.preventDefault();
      button.setPointerCapture(event.pointerId);
    }
    void mbot.startMovement(button.dataset.direction);
  }

  function releaseDirection(event) {
    if (event) event.preventDefault();
    if (!mbot.activeDirection) return;
    void mbot.stopMovement();
  }

  driveButtons.forEach((button) => {
    button.addEventListener('pointerdown', (event) => pressDirection(button, event));
    button.addEventListener('pointerup', releaseDirection);
    button.addEventListener('pointercancel', releaseDirection);
    button.addEventListener('lostpointercapture', releaseDirection);
    button.addEventListener('contextmenu', (event) => event.preventDefault());
  });
  emergencyStopButton.addEventListener('click', (event) => {
    event.preventDefault();
    void mbot.stopMovement();
  });

  const directionByKey = {
    KeyW: 'forward',
    ArrowUp: 'forward',
    KeyS: 'backward',
    ArrowDown: 'backward',
    KeyA: 'left',
    ArrowLeft: 'left',
    KeyD: 'right',
    ArrowRight: 'right',
  };

  window.addEventListener('keydown', (event) => {
    const direction = directionByKey[event.code];
    const interactiveTarget = event.target.closest
      && event.target.closest('input, button, textarea, select');
    if (!direction || event.repeat || interactiveTarget) return;
    event.preventDefault();
    void mbot.startMovement(direction);
  });
  window.addEventListener('keyup', (event) => {
    const direction = directionByKey[event.code];
    if (!direction || mbot.activeDirection !== direction) return;
    event.preventDefault();
    void mbot.stopMovement();
  });
  window.addEventListener('blur', () => { void mbot.stopMovement(); });
  document.addEventListener('visibilitychange', () => {
    if (document.hidden) void mbot.stopMovement();
  });
  window.addEventListener('pagehide', () => { void mbot.stopMovement(); });
})();
