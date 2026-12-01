# AnodeH AI Messenger — Android app (Capacitor 8)

The app opens https://anodeh-ai-messenger.web.app inside a real Android app and adds
native extras the website can't do: **earpiece / speaker** in calls, **screen off at
your ear**, and **fingerprint / face unlock**. Every web update you deploy reaches the app.

## Set up (once) — in Command Prompt inside this folder
```
npm install
npm run setup
```
`npm run setup` creates the `android` folder, copies in AnodeH's native code
(`native/AnodehNativePlugin.java`, `native/MainActivity.java`), adds the call permissions
and the AnodeH icon.

## Build the APK
Build the same way you built the CrewLyft app, e.g.
```
cd android
gradlew assembleDebug
```
The APK is at `android/app/build/outputs/apk/debug/app-debug.apk`.

After changing anything in `native/`, run `npm run sync` and build again.

## Notes
- Sign in with email and password inside the app (Google blocks its sign-in page inside apps).
  Signed up with Google? Use **Forgot password?** with your Gmail to set a password first.
- In calls, 🔊 / 📱 switches speaker and earpiece. Voice calls start on the earpiece.
