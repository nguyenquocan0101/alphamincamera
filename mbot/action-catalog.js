'use strict';

(function actionCatalogModule(root, factory) {
  if (typeof module === 'object' && module.exports) {
    module.exports = factory();
  } else {
    root.AlphaActionCatalog = factory();
  }
})(typeof globalThis !== 'undefined' ? globalThis : this, function actionCatalogFactory() {
  const ALL_ACTION_IDS = `
001
001_custom_v
001_tapHead
002
002_1
002_custom_v
003
003_custom_v
004
004_custom_v
005
006
007
007_1
008
009
010
011
011_1_1
012
012_1
012_1_1
012_1_2
013
014
015
016
016_1
016_2
017
017_1
018
018_1
018_2
019
019_1
019_2
021
021_1
021_2
022
022_1
022_1_1
022_1_2
022_1_3
022_2
022_2_1
022_2_2
022_3
022_3_1
023
023_1
023_1_1
023_1_2
023_1_3
023_2
023_2_1
023_2_2
023_3
023_3_1
024
024_1
024_2
025
025_1
025_1_1
026
026_1
026_1_1
027
027_1
027_face_v
028
029
030
031
037
037_1_1
038
038_1_1
039
40_1_1
41_1_1
42_1_1
act_cute_avatar
action_002
action_003
action_004
action_005
action_006
action_007
action_008
action_009
action_010
action_011
action_012
action_013
action_014
action_015
action_016
action_017
action_018
action_019
action_020
action_021
action_022
action_023
aging
air_kiss_avatar
balance
boc_goodbye
boc_welcome
bow_avatar
current
custom_005
custom_006
custom_007
custom_008
custom_009
custom_010
custom_011
custom_012
custom_013
custom_014
custom_015
custom_016
custom_017
custom_018
custom_019
custom_020
custom_021
custom_022
custom_023
custom_024
custom_025
custom_026
custom_027
custom_028
custom_029
custom_030
custom_031
custom_032
custom_033
custom_034
custom_035
custom_036
dance_0001
dance_0002
dance_0003
dance_0004
dance_0005
dance_0006
dance_0007
dance_0008
dance_0009
dance_0012
dance_0013
dance_0014
dance_0015
dance_0016
dance_0017
dance_0018
dance_0019
dance_0020
dance_0021
dance_0022
dance_0023
dance_0025
dance_0028
dance_0030
dance_0031
dance_0032
dance_0033
Drive_001
Drive_002
Drive_003
Drive_004
Drive_005
Drive_006
Drive_007
Drive_008
Drive_009
Drive_010
Drive_011
Drive_012
Drive_013
Drive_013_1
Drive_014
Drive_015
Drive_016
Drive_017
Drive_018
Drive_019
Drive_024
face_001b
face_003b
face_005
face_007
face_008
face_010
face_011
face_014
face_015
face_018a
face_018b
face_019b
face_022a
face_022c
face_026b
face_028a
face_028b
face_029
face_030
face_035
face_036
face_037
face_039
fristboot_003
fristboot_009
fristboot_010
fristboot_015
fristboot_016
gongxi
handshake_avatar
hug_avatar
jointcheck
move_forward_avatar
photograph_001
photograph_002
photograph_003
photograph_004
photograph_009
photograph_010
photograph_011
photograph_012
photograph_013
photograph_014
photograph_015
photograph_016
photograph_017
photograph_018
photograph_019
photograph_020
photograph_022
random_short1
random_short2
random_short3
random_short3_1
random_short4
random_short4_1
random_short5
rap
read_001
read_002
read_003
read_004
read_005
read_006
read_007
read_008
read_010
read_011
read_012
read_013
read_014
read_015
read_016
read_017
read_018
read_019
read_020
read_021
read_022
read_023
read_024
read_025
read_026
read_027
read_028
read_029
read_030
read_031
read_032
read_033
read_034
read_035
read_036
read_037
reboot_001
reboot_003
reboot_004
say_hello_avatar
sleepmode_001
sleepmode_002
speakingAct1
speakingAct10
speakingAct11
speakingAct12
speakingAct13
speakingAct14
speakingAct15
speakingAct16
speakingAct17
speakingAct2
speakingAct3
speakingAct4
speakingAct5
speakingAct6
speakingAct7
speakingAct8
speakingAct9
stand_up
standbysquat_001
standbysquat_002
starstory_001
starstory_002
starstory_003
starstory_004
starstory_005
starstory_006
store_001
store_002
store_003
store_004
store_005
store_006
store_007
store_008
store_009
store_010
streaming_media_001a
streaming_media_001b
streaming_media_002a
streaming_media_002b
Surveillance_001
Surveillance_002
Surveillance_003
Surveillance_004
Surveillance_005
Surveillance_006
turn_left_avatar
turn_right_avatar
w_gone_101
w_gone_201a
w_gone_201b
w_gone_301a
w_gone_301b
w_guide_001a
w_guide_001b
w_head_001
w_head_002
w_head_003
w_head_004_v
w_head_005_v
w_head_006_v
w_head_007_v
w_head_008_v
w_head_009_v
w_head_010_v
w_head_011
w_head_012
w_head_013
w_head_014
w_head_015
w_head_016
w_head_017
w_hello_101a
w_hello_101b
w_hello_102a
w_hello_102b
w_hello_103a
w_hello_103b
w_hello_201a
w_hello_201b
w_hello_202a
w_hello_202b
w_hello_203a
w_hello_203b
w_hello_301a
w_hello_301b
w_hello_302a
w_hello_303a
w_hello_303b
w_hello_401a
w_hello_401b
w_hello_402a
w_hello_402b
w_hello_403a
w_hello_403b
w_hello_501
w_hello_502
w_stand_001
w_stand_002
w_stand_003
w_stand_004
w_stand_005
w_stand_006
w_stand_007
w_stand_008
w_stand_009
w_stand_010
`.trim().split('\n');

  const UNSAFE_ACTION_IDS = `
001
002
002_1
007
007_1
012
012_1
012_1_1
012_1_2
013
014
016
016_1
016_2
018
018_1
018_2
019
019_1
019_2
024
024_1
024_2
027
027_1
Drive_013
Drive_013_1
action_022
action_023
`.trim().split('\n');

  const CURATED_GROUPS = [
    {
      key: 'movement',
      title: 'Di chuyển an toàn',
      description: 'Nhóm ngắn gọn để demo robot đang được lái.',
      actionIds: ['move_forward_avatar', 'turn_left_avatar', 'turn_right_avatar', 'stand_up'],
    },
    {
      key: 'gesture',
      title: 'Cử chỉ xã giao',
      description: 'Chào, bắt tay, cúi chào, dễ demo với người xem.',
      actionIds: ['say_hello_avatar', 'handshake_avatar', 'bow_avatar', 'hug_avatar', 'act_cute_avatar'],
    },
    {
      key: 'stage',
      title: 'Biểu diễn nhanh',
      description: 'Một ít dance / expression để demo bớt khô.',
      actionIds: ['dance_0001', 'dance_0032', 'face_005', 'speakingAct7'],
    },
  ];

  const ADVANCED_META = {
    movement: { title: 'Di chuyển', description: 'Action locomotion / đổi tư thế / move / turn.' },
    gesture: { title: 'Cử chỉ', description: 'Head / hello / avatar / social motion.' },
    dance: { title: 'Dance', description: 'Các action biểu diễn có tên dance_*.' },
    expression: { title: 'Expression', description: 'face_* / speakingAct* / biểu cảm sân khấu.' },
    custom: { title: 'Custom action', description: 'Action tuỳ biến lấy trực tiếp từ catalog demo.' },
    auxiliary: { title: 'Khác', description: 'Action phụ trợ / nội dung khác.' },
    opaque: { title: 'Opaque ID', description: 'ID số / action_* chưa có nghĩa rõ.' },
  };
  const ADVANCED_ORDER = ['movement', 'gesture', 'dance', 'expression', 'custom', 'auxiliary', 'opaque'];

  const ALL_SET = new Set(ALL_ACTION_IDS);
  const UNSAFE_SET = new Set(UNSAFE_ACTION_IDS);
  const CURATED_SET = new Set(CURATED_GROUPS.flatMap((group) => group.actionIds));

  function assertIntegrity() {
    if (ALL_ACTION_IDS.length !== 401 || ALL_SET.size !== 401) {
      throw new Error('Alpha Mini catalog drifted: expected 401 unique action IDs.');
    }
    if (UNSAFE_ACTION_IDS.length !== 29 || UNSAFE_SET.size !== 29) {
      throw new Error('Alpha Mini unsafe set drifted: expected 29 IDs.');
    }
    for (const actionId of UNSAFE_ACTION_IDS) {
      if (!ALL_SET.has(actionId)) throw new Error(`Unsafe ID missing from catalog: ${actionId}`);
    }
    for (const actionId of CURATED_SET) {
      if (!ALL_SET.has(actionId)) throw new Error(`Curated ID missing from catalog: ${actionId}`);
      if (UNSAFE_SET.has(actionId)) throw new Error(`Curated ID must not be unsafe: ${actionId}`);
    }
  }

  function isUnsafeAction(actionId) {
    return UNSAFE_SET.has(actionId);
  }

  function isCustomAction(actionId) {
    return actionId.startsWith('custom_');
  }

  function isProbeGatedAction(actionId) {
    return false;
  }

  function getActionSource(actionId) {
    return 'SYSTEM_ACTION';
  }

  function getActionCategory(actionId) {
    if (isCustomAction(actionId)) return 'custom';
    if (actionId.startsWith('dance_')) return 'dance';
    if (actionId.startsWith('face_') || actionId.startsWith('speakingAct')) return 'expression';
    if (
      actionId.startsWith('Drive_') ||
      actionId.startsWith('move_') ||
      actionId.startsWith('turn_') ||
      actionId.startsWith('w_stand_') ||
      actionId === 'stand_up' ||
      actionId.startsWith('standby')
    ) {
      return 'movement';
    }
    if (
      actionId.startsWith('w_head_') ||
      actionId.startsWith('w_hello_') ||
      actionId.startsWith('w_gone_') ||
      actionId.startsWith('w_guide_') ||
      actionId.endsWith('_avatar')
    ) {
      return 'gesture';
    }
    if (/^\d/.test(actionId) || actionId.startsWith('action_')) return 'opaque';
    return 'auxiliary';
  }

  function getActionEntry(actionId) {
    return {
      id: actionId,
      category: getActionCategory(actionId),
      source: getActionSource(actionId),
      unsafe: isUnsafeAction(actionId),
      custom: isCustomAction(actionId),
      probeGated: isProbeGatedAction(actionId),
      curated: CURATED_SET.has(actionId),
    };
  }

  function getAdvancedGroups(search) {
    const normalized = String(search || '').trim().toLowerCase();
    return ADVANCED_ORDER.map((category) => {
      const meta = ADVANCED_META[category];
      const actionIds = ALL_ACTION_IDS.filter((actionId) => {
        if (getActionCategory(actionId) !== category) return false;
        if (!normalized) return true;
        return actionId.toLowerCase().includes(normalized);
      });
      return {
        key: category,
        title: meta.title,
        description: meta.description,
        actionIds,
      };
    }).filter((group) => group.actionIds.length > 0);
  }

  assertIntegrity();

  return {
    ALL_ACTION_IDS,
    UNSAFE_ACTION_IDS,
    CURATED_GROUPS,
    ACTION_COUNT: ALL_ACTION_IDS.length,
    UNSAFE_COUNT: UNSAFE_ACTION_IDS.length,
    isUnsafeAction,
    isCustomAction,
    isProbeGatedAction,
    getActionSource,
    getActionCategory,
    getActionEntry,
    getAdvancedGroups,
  };
});
