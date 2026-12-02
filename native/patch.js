// Copies AnodeH's native code into the Android project and adds the permissions calls need.
const fs = require('fs'), path = require('path');
const root = path.join(__dirname, '..');
const javaDir = path.join(root, 'android/app/src/main/java/com/anodeh/messenger');
if (!fs.existsSync(path.join(root, 'android'))) { console.error('Run "npx cap add android" first.'); process.exit(1); }
fs.mkdirSync(javaDir, { recursive: true });
for (const f of ['MainActivity.java', 'AnodehNativePlugin.java', 'AnodehMessagingService.java', 'AnodehWhatsAppListener.java']) fs.copyFileSync(path.join(__dirname, f), path.join(javaDir, f));
// SOS emergency siren sound: made here during the build (wail + yelp), so no sound file needs uploading
{
  const raw = path.join(root, 'android/app/src/main/res/raw'); fs.mkdirSync(raw, { recursive: true });
  for (const f of ['sos_siren.ogg', 'sos_siren.wav']) { try { fs.unlinkSync(path.join(raw, f)); } catch (e) {} }
  const ogg = path.join(__dirname, 'sos_siren.ogg');
  if (fs.existsSync(ogg)) fs.copyFileSync(ogg, path.join(raw, 'sos_siren.ogg'));
  else {
    const sr = 22050, seg = 3.2, n = Math.round(sr * seg);
    const freqs = [];
    const wail = () => { for (let i = 0; i < n; i++) { const t = i / sr, h = seg / 2; const x = t < h ? Math.pow(Math.sin((t / h) * Math.PI / 2), 1.2) : 1 - Math.pow((t - h) / h, 1.5); freqs.push(650 + 850 * x); } };
    const yelp = () => { for (let i = 0; i < n; i++) { const p = ((i / sr) * 3.6) % 1; const x = p < 0.85 ? p / 0.85 : 1 - (p - 0.85) / 0.15; freqs.push(650 + 850 * x); } };
    wail(); wail(); yelp(); yelp();
    const N = freqs.length, buf = Buffer.alloc(44 + N * 2);
    buf.write('RIFF', 0); buf.writeUInt32LE(36 + N * 2, 4); buf.write('WAVEfmt ', 8); buf.writeUInt32LE(16, 16); buf.writeUInt16LE(1, 20); buf.writeUInt16LE(1, 22);
    buf.writeUInt32LE(sr, 24); buf.writeUInt32LE(sr * 2, 28); buf.writeUInt16LE(2, 32); buf.writeUInt16LE(16, 34); buf.write('data', 36); buf.writeUInt32LE(N * 2, 40);
    let ph = 0, ph2 = 0; const fade = Math.round(0.015 * sr); const out = new Float32Array(N); let peak = 0;
    for (let i = 0; i < N; i++) {
      ph += 2 * Math.PI * freqs[i] / sr; ph2 += 2 * Math.PI * freqs[i] * 1.005 / sr;
      let v = 0; for (const k of [1, 2, 3, 5, 7]) v += Math.sin(k * ph) / Math.pow(k, 1.1);
      v = Math.tanh(1.8 * v) + 0.15 * Math.sin(ph2);
      if (i < fade) v *= i / fade; if (i > N - fade) v *= (N - i) / fade;
      out[i] = v; peak = Math.max(peak, Math.abs(v));
    }
    for (let i = 0; i < N; i++) buf.writeInt16LE(Math.round(out[i] / peak * 0.97 * 32767), 44 + i * 2);
    fs.writeFileSync(path.join(raw, 'sos_siren.wav'), buf);
  }
}
const mf = path.join(root, 'android/app/src/main/AndroidManifest.xml');
let xml = fs.readFileSync(mf, 'utf8');
const perms = ['USE_FULL_SCREEN_INTENT', 'RECORD_AUDIO', 'CAMERA', 'MODIFY_AUDIO_SETTINGS', 'BLUETOOTH_CONNECT', 'ACCESS_FINE_LOCATION', 'ACCESS_COARSE_LOCATION', 'POST_NOTIFICATIONS', 'VIBRATE', 'WAKE_LOCK', 'USE_BIOMETRIC', 'ACCESS_NETWORK_STATE'];
const add = perms.filter(p => !xml.includes('android.permission.' + p)).map(p => `    <uses-permission android:name="android.permission.${p}" />`).join('\n');
if (add) xml = xml.replace('</manifest>', add + '\n    <uses-feature android:name="android.hardware.camera" android:required="false" />\n</manifest>');
if (!xml.includes('android.intent.action.SEND"')) {
  xml = xml.replace(/(<activity[^>]*MainActivity[\s\S]*?)(<\/activity>)/, (m, a, b) => a + `
            <intent-filter android:label="AnodeH">
                <action android:name="android.intent.action.SEND" />
                <category android:name="android.intent.category.DEFAULT" />
                <data android:mimeType="text/plain" />
                <data android:mimeType="image/*" />
                <data android:mimeType="video/*" />
                <data android:mimeType="application/pdf" />
            </intent-filter>
            <intent-filter android:label="AnodeH">
                <action android:name="android.intent.action.SEND_MULTIPLE" />
                <category android:name="android.intent.category.DEFAULT" />
                <data android:mimeType="image/*" />
                <data android:mimeType="video/*" />
            </intent-filter>
        ` + b);
}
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
if (!xml.includes('AnodehMessagingService')) {
  xml = xml.replace('</application>', `    <service android:name=".AnodehMessagingService" android:exported="false">
            <intent-filter><action android:name="com.google.firebase.MESSAGING_EVENT" /></intent-filter>
        </service>
    </application>`);
}
// WhatsApp inbox: only when ANODEH_WA=1 (Play Protect blocks normal APK installs of apps that read notifications)
if (process.env.ANODEH_WA === '1' && !xml.includes('AnodehWhatsAppListener')) {
  xml = xml.replace('</application>', `    <service android:name=".AnodehWhatsAppListener" android:label="AnodeH WhatsApp inbox" android:exported="true" android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE">
            <intent-filter><action android:name="android.service.notification.NotificationListenerService" /></intent-filter>
        </service>
    </application>`);
}
// No advertising ID: make sure no library sneaks the AD_ID permission in (Play "Advertising ID" declaration = No)
if (!xml.includes('permission.AD_ID')) {
  if (!xml.includes('xmlns:tools=')) xml = xml.replace('<manifest ', '<manifest xmlns:tools="http://schemas.android.com/tools" ');
  xml = xml.replace('</manifest>', '    <uses-permission android:name="com.google.android.gms.permission.AD_ID" tools:node="remove" />\n</manifest>');
}
fs.writeFileSync(mf, xml);
// Firebase push (incoming-call ringing): config file + library
const gs = path.join(root, 'google-services.json');
if (fs.existsSync(gs)) fs.copyFileSync(gs, path.join(root, 'android/app/google-services.json'));
else console.warn('google-services.json not found: calls will not ring when the app is closed.');
const bg = path.join(root, 'android/app/build.gradle');
let g = fs.readFileSync(bg, 'utf8');
if (!g.includes('firebase-messaging')) {
  g = g.replace(/dependencies\s*\{/, "dependencies {\n    implementation platform('com.google.firebase:firebase-bom:33.7.0')\n    implementation 'com.google.firebase:firebase-messaging'\n");
  fs.writeFileSync(bg, g);
}
// File sharing for "open documents": make sure the FileProvider can share the app's cache folder
const fp = path.join(root, 'android/app/src/main/res/xml/file_paths.xml');
if (fs.existsSync(fp)) {
  let x = fs.readFileSync(fp, 'utf8');
  if (!x.includes('cache-path')) { x = x.replace('</paths>', '    <cache-path name="anodeh_cache" path="." />\n</paths>'); fs.writeFileSync(fp, x); }
} else {
  fs.mkdirSync(path.dirname(fp), { recursive: true });
  fs.writeFileSync(fp, '<?xml version="1.0" encoding="utf-8"?>\n<paths xmlns:android="http://schemas.android.com/apk/res/android">\n    <cache-path name="anodeh_cache" path="." />\n</paths>\n');
}
if (!xml.includes('androidx.core.content.FileProvider')) {
  xml = xml.replace('</application>', `    <provider android:name="androidx.core.content.FileProvider" android:authorities="\${applicationId}.fileprovider" android:exported="false" android:grantUriPermissions="true">
            <meta-data android:name="android.support.FILE_PROVIDER_PATHS" android:resource="@xml/file_paths" />
        </provider>
    </application>`);
  fs.writeFileSync(mf, xml);
}
// App icon (adaptive icon with background, foreground and themed monochrome layers)
const icons = path.join(__dirname, 'icons');
const res = path.join(root, 'android/app/src/main/res');
if (fs.existsSync(icons)) {
  for (const d of fs.readdirSync(icons)) {
    fs.mkdirSync(path.join(res, d), { recursive: true });
    for (const f of fs.readdirSync(path.join(icons, d))) fs.copyFileSync(path.join(icons, d, f), path.join(res, d, f));
  }
  const xmlIcon = '<?xml version="1.0" encoding="utf-8"?>\n<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n    <background android:drawable="@mipmap/ic_launcher_background" />\n    <foreground android:drawable="@mipmap/ic_launcher_foreground" />\n    <monochrome android:drawable="@mipmap/ic_launcher_monochrome" />\n</adaptive-icon>\n';
  const any = path.join(res, 'mipmap-anydpi-v26');
  fs.mkdirSync(any, { recursive: true });
  fs.writeFileSync(path.join(any, 'ic_launcher.xml'), xmlIcon);
  fs.writeFileSync(path.join(any, 'ic_launcher_round.xml'), xmlIcon);
  // the old background colour resource may be referenced elsewhere: keep it dark
  const bgv = path.join(res, 'values/ic_launcher_background.xml');
  if (fs.existsSync(bgv)) fs.writeFileSync(bgv, '<?xml version="1.0" encoding="utf-8"?>\n<resources>\n    <color name="ic_launcher_background">#0B0F14</color>\n</resources>\n');
}

// Release builds for Google Play: sign with the upload key from GitHub secrets, and number each version
{
  const bgp = path.join(root, 'android/app/build.gradle');
  let gr = fs.readFileSync(bgp, 'utf8');
  if (!gr.includes('ANODEH_KEYSTORE')) {
    gr = gr.replace(/android\s*\{/, `android {
    signingConfigs {
        release {
            if (System.getenv('ANODEH_KEYSTORE')) {
                storeFile file(System.getenv('ANODEH_KEYSTORE'))
                storePassword System.getenv('ANODEH_KEYSTORE_PASS')
                keyAlias System.getenv('ANODEH_KEY_ALIAS')
                keyPassword System.getenv('ANODEH_KEY_PASS')
            }
        }
    }`);
    gr = gr.replace(/buildTypes\s*\{\s*release\s*\{/, m => m + `
            if (System.getenv('ANODEH_KEYSTORE')) signingConfig signingConfigs.release`);
    gr = gr.replace(/versionCode\s+\d+/, "versionCode((System.getenv('ANODEH_VERSION_CODE') ?: '1') as Integer)");
    gr = gr.replace(/versionName\s+"[^"]*"/, "versionName(System.getenv('ANODEH_VERSION_NAME') ?: '1.0')");
    fs.writeFileSync(bgp, gr);
  }
}
console.log('AnodeH native code and permissions added.');
