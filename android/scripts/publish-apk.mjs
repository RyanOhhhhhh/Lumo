#!/usr/bin/env node
/**
 * 把打好的 App 包同步到 NAS（Ryan 的 NAS = \\192.168.31.5，归档在「团队文件-可乐」）。
 *
 * 注意：Z:（团队文件-年糕）对办公机是只读的，写不进去，所以默认目标改成可写的 Y:。
 *
 * 用法：
 *   node android/scripts/publish-apk.mjs                 # 同步 debug 包
 *   node android/scripts/publish-apk.mjs --release       # 同步 release 包（如有）
 *   node android/scripts/publish-apk.mjs --dir X:\某处    # 临时换个目标目录
 *
 * 目标目录优先级：--dir > 环境变量 LUMO_NAS_APK > 默认 Y:\留光\apk
 *
 * 做的事：
 *   1. 从 android/app/build.gradle 读 versionName / versionCode（App 版本独立于项目版本）；
 *   2. 拷成 liuguang-<versionName>-<debug|release>.apk，再覆盖一份 liuguang-latest.apk；
 *   3. 往 版本记录.txt 追加一行（日期、版本、大小、sha256 前 16 位）。
 *
 * 没找到 APK 或 NAS 不在线时**直接报错退出**，不会静默跳过——同步失败要立刻知道。
 */
import { createHash } from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(here, '..', '..');

const args = process.argv.slice(2);
const isRelease = args.includes('--release');
const dirArg = (() => {
  const i = args.indexOf('--dir');
  if (i >= 0 && args[i + 1]) return args[i + 1];
  const eq = args.find((a) => a.startsWith('--dir='));
  return eq ? eq.slice('--dir='.length) : null;
})();

const buildGradle = path.join(repoRoot, 'android', 'app', 'build.gradle');
const gradleText = fs.readFileSync(buildGradle, 'utf8');
const versionName = /versionName\s+"([^"]+)"/.exec(gradleText)?.[1];
const versionCode = /versionCode\s+(\d+)/.exec(gradleText)?.[1];
if (!versionName || !versionCode) {
  console.error(`读不到 App 版本号，检查 ${buildGradle}`);
  process.exit(1);
}

const variant = isRelease ? 'release' : 'debug';
const apkPath = path.join(
  repoRoot,
  'android',
  'app',
  'build',
  'outputs',
  'apk',
  variant,
  isRelease ? 'app-release.apk' : 'app-debug.apk',
);
if (!fs.existsSync(apkPath)) {
  console.error(`找不到 APK：${apkPath}\n先跑 npm run apk:debug（或 gradlew assembleRelease）再同步。`);
  process.exit(1);
}

const destDir = dirArg || process.env.LUMO_NAS_APK || 'Y:\\留光\\apk';
const destDrive = path.parse(path.resolve(destDir)).root;
if (!fs.existsSync(destDrive)) {
  console.error(
    `目标盘不在线：${destDrive}\nNAS 没连上时无法同步。连上后重跑，或用 --dir 指定本地目录。`,
  );
  process.exit(1);
}

const buf = fs.readFileSync(apkPath);
const sha = createHash('sha256').update(buf).digest('hex');
const sizeMB = (buf.length / 1024 / 1024).toFixed(2);

fs.mkdirSync(destDir, { recursive: true });
const versionedName = `liuguang-${versionName}-${variant}.apk`;
const versionedPath = path.join(destDir, versionedName);
const latestPath = path.join(destDir, 'liuguang-latest.apk');
fs.writeFileSync(versionedPath, buf);
fs.writeFileSync(latestPath, buf);

for (const p of [versionedPath, latestPath]) {
  const got = fs.statSync(p).size;
  if (got !== buf.length) {
    console.error(`写入不完整：${p}（${got} != ${buf.length}）`);
    process.exit(1);
  }
}

const stamp = new Date().toLocaleString('zh-CN', { hour12: false });
const logLine = `${stamp}  App ${versionName}（versionCode ${versionCode}，${variant}，${sizeMB} MB，sha256 ${sha.slice(0, 16)}）→ ${versionedName} + liuguang-latest.apk\n`;
// 同一个包重复同步（改完脚本再跑一次之类）不留重复行：内容一致就跳过
const logPath = path.join(destDir, '版本记录.txt');
const prevLog = fs.existsSync(logPath) ? fs.readFileSync(logPath, 'utf8') : '';
const lastLine = prevLog.trimEnd().split(/\r?\n/).pop() ?? '';
const samePayload = lastLine.includes(`sha256 ${sha.slice(0, 16)}`);
if (!samePayload) fs.appendFileSync(logPath, logLine, 'utf8');

console.log(`已同步到 NAS：${destDir}`);
console.log(`  ${versionedName}  ${sizeMB} MB`);
console.log(`  liuguang-latest.apk（同一份，方便固定链接）`);
console.log(`  sha256 ${sha}`);
