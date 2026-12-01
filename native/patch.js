// Copies AnodeH's native code into the Android project and adds the permissions calls need.
const fs = require('fs'), path = require('path');
const root = path.join(__dirname, '..');
const javaDir = path.join(root, 'android/app/src/main/java/com/anodeh/messenger');
if (!fs.existsSync(path.join(root, 'android'))) { console.error('Run "npx cap add android" first.'); process.exit(1); }
fs.mkdirSync(javaDir, { recursive: true });
for (const f of ['MainActivity.java', 'AnodehNativePlugin.java']) fs.copyFileSync(path.join(__dirname, f), path.join(javaDir, f));
const mf = path.join(root, 'android/app/src/main/AndroidManifest.xml');
let xml = fs.readFileSync(mf, 'utf8');
const perms = ['RECORD_AUDIO', 'CAMERA', 'MODIFY_AUDIO_SETTINGS', 'BLUETOOTH_CONNECT', 'ACCESS_FINE_LOCATION', 'ACCESS_COARSE_LOCATION', 'POST_NOTIFICATIONS', 'VIBRATE', 'WAKE_LOCK', 'USE_BIOMETRIC', 'ACCESS_NETWORK_STATE'];
const add = perms.filter(p => !xml.includes('android.permission.' + p)).map(p => `    <uses-permission android:name="android.permission.${p}" />`).join('\n');
if (add) xml = xml.replace('</manifest>', add + '\n    <uses-feature android:name="android.hardware.camera" android:required="false" />\n</manifest>');
if (!xml.includes('android:scheme="anodeh"')) {
  xml = xml.replace(/(<activity[^>]*MainActivity[\s\S]*?)(<\/activity>)/, (m, a, b) => a + `
            <intent-filter>
                <action android:name="android.intent.action.VIEW" />
                <category android:name="android.intent.category.DEFAULT" />
                <category android:name="android.intent.category.BROWSABLE" />
                <data android:scheme="anodeh" android:host="auth" />
            </intent-filter>
        ` + b);
  if (!/launchMode=/.test(xml)) xml = xml.replace(/(<activity[^>]*?android:name="\.?MainActivity")/, '$1 android:launchMode="singleTask"');
}
fs.writeFileSync(mf, xml);
// App icon from the AnodeH logo
const icon = path.join(__dirname, 'icon-512.png');
if (fs.existsSync(icon)) {
  const res = path.join(root, 'android/app/src/main/res');
  for (const d of fs.readdirSync(res).filter(d => d.startsWith('mipmap-') && !d.includes('anydpi'))) {
    for (const n of ['ic_launcher.png', 'ic_launcher_round.png', 'ic_launcher_foreground.png']) {
      const t = path.join(res, d, n); if (fs.existsSync(t)) fs.copyFileSync(icon, t);
    }
  }
}
console.log('AnodeH native code and permissions added.');
