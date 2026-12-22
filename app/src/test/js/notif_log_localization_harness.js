'use strict';

// Verify notif-log.js:
// 1) Remains Chrome 58 ES5 safe (no ?. or ??)
// 2) Localizes legacy persisted English notification titles & bodies in zh-CN
//    while preserving dynamic place names / phone names and keeping en verbatim
// 3) Leaves already-Chinese rows untouched
// 4) Resolves category icons for localized Chinese registry group names
//
// Run with: node app/src/test/js/notif_log_localization_harness.js
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const repoRoot = path.resolve(__dirname, '../../../..');
const source = fs.readFileSync(
    path.join(repoRoot, 'app/src/main/assets/web/shared/notif-log.js'),
    'utf8'
);

// Strip block/line comments so the file header warning about (?.) / (??) doesn't self-match.
const codeWithoutComments = source
    .replace(/\/\*[\s\S]*?\*\//g, '')
    .replace(/^\s*\/\/.*$/gm, '');
assert(!/\?\.|\?\?/.test(codeWithoutComments), 'notif-log.js must remain Chrome 58 safe (no ?. or ??)');

function loadNotifLog(lang) {
    const dict = JSON.parse(
        fs.readFileSync(path.join(repoRoot, `app/src/main/assets/web/i18n/${lang}.json`), 'utf8')
    );
    const windowObj = {
        BYD: {
            i18n: {
                getLang: function () { return lang; },
                t: function (key) {
                    const parts = key.split('.');
                    let cur = dict;
                    for (let i = 0; i < parts.length; i++) {
                        if (cur && Object.prototype.hasOwnProperty.call(cur, parts[i])) {
                            cur = cur[parts[i]];
                        } else {
                            return key;
                        }
                    }
                    return typeof cur === 'string' ? cur : key;
                },
            },
        },
    };
    const sandbox = {
        window: windowObj,
        BYD: windowObj.BYD,
        document: {
            getElementById: function () { return null; },
            querySelectorAll: function () { return []; },
        },
        console: console,
    };
    vm.runInNewContext(source, sandbox);
    return windowObj.NOTIFLOG;
}

const zh = loadNotifLog('zh-CN');
const en = loadNotifLog('en');

// ---- zh-CN legacy title localization ----
assert.strictEqual(zh._localizeDisplayTitle('Motion at left'), '左视检测到变动');
assert.strictEqual(zh._localizeDisplayTitle('Motion at front'), '前视检测到变动');
assert.strictEqual(zh._localizeDisplayTitle('Motion detected'), '检测到画面变动');
assert.strictEqual(zh._localizeDisplayTitle('Motion cleared'), '动态警报已解除');
assert.strictEqual(zh._localizeDisplayTitle('Impact while parked'), '驻车碰撞告警');
assert.strictEqual(zh._localizeDisplayTitle('CRITICAL · Person at front'), '严重 · 行人（前视）');
assert.strictEqual(zh._localizeDisplayTitle('Alert · Vehicle at rear'), '预警 · 车辆（后视）');
assert.strictEqual(zh._localizeDisplayTitle('Object very close'), '物体距离极近');
assert.strictEqual(zh._localizeDisplayTitle('Object nearby'), '附近有物体靠近');
assert.strictEqual(zh._localizeDisplayTitle('Test notification'), '测试通知');
assert.strictEqual(zh._localizeDisplayTitle('Hotspot data limit reached'), '热点流量已达上限');
assert.strictEqual(zh._localizeDisplayTitle('Proximity unlock confirmed'), '无感解锁已确认');
assert.strictEqual(zh._localizeDisplayTitle('OverDrive insight'), 'OverDrive 智能洞察');
assert.strictEqual(zh._localizeDisplayTitle('Parked'), '已停车');
assert.strictEqual(zh._localizeDisplayTitle('Back at car'), '已返回车旁');

// Already-Chinese and unknown titles remain untouched
assert.strictEqual(zh._localizeDisplayTitle('左前已关闭'), '左前已关闭');
assert.strictEqual(zh._localizeDisplayTitle('自定义自动化告警'), '自定义自动化告警');

// ---- zh-CN legacy body localization ----
assert.strictEqual(zh._localizeDisplayBody('Motion recorded'), '已录制动态事件');
assert.strictEqual(zh._localizeDisplayBody('Recording in progress'), '正在录制监控视频…');
assert.strictEqual(zh._localizeDisplayBody('No event recorded'), '未记录事件');
assert.strictEqual(zh._localizeDisplayBody('Within 0.5 m'), '距离 0.5 米以内');
assert.strictEqual(zh._localizeDisplayBody('Within 0.8 m'), '距离 0.8 米以内');
assert.strictEqual(
    zh._localizeDisplayBody('The hotspot used its 512 MB limit and has been turned off.'),
    '车机热点已用满 512 MB 流量限额，现已自动关闭。'
);
assert.strictEqual(
    zh._localizeDisplayBody('Very close · 1 person, 2 vehicles · close-up view · 合肥市经开区'),
    '极近 · 1 位行人、2 辆车 · 特写画面 · 合肥市经开区'
);
assert.strictEqual(
    zh._localizeDisplayBody('Driver-door lock state is unlocked. Phone: iPhone 15. Stable arrival'),
    '主驾门锁状态已确认解锁。 手机：iPhone 15。 Stable arrival'
);
assert.strictEqual(
    zh._localizeDisplayBody('Driver-door lock state is locked. Key: Physical key fob.'),
    '主驾门锁状态已确认上锁。 钥匙：Physical key fob。'
);
// Unknown text with middle dot stays untouched
assert.strictEqual(zh._localizeDisplayBody('Foo · Bar'), 'Foo · Bar');
assert.strictEqual(zh._localizeDisplayBody('在驻车停放时'), '在驻车停放时');

// ---- English locale stays verbatim ----
assert.strictEqual(en._localizeDisplayTitle('Motion at left'), 'Motion at left');
assert.strictEqual(en._localizeDisplayBody('Motion recorded'), 'Motion recorded');

// ---- Category icon matching for Chinese groups & category prefixes ----
assert(zh._categoryIcon('哨兵监控', 'surveillance.motion.notice').includes('M12 22s8-4 8-10V5'),
    'surveillance icon must be shield');
assert(zh._categoryIcon('安全', 'vehicle.security.door.closed').includes('M7 11V7a5 5 0 0 1 10 0v4'),
    'security icon must be lock');
assert(zh._categoryIcon('充电', 'vehicle.charging.started').includes('M13 2 L4 14'),
    'charging icon must be bolt');
assert(zh._categoryIcon('车辆', 'vehicle.health.tyre.pressure').includes('M14 16.5a2.5'),
    'vehicle icon must be car');
assert(zh._categoryIcon('哨兵监控', '').includes('M12 22s8-4 8-10V5'),
    'Chinese group name fallback must match shield');
assert(zh._categoryIcon('充电', '').includes('M13 2 L4 14'),
    'Chinese group name fallback must match bolt');

console.log('notif_log_localization_harness: all checks passed');
