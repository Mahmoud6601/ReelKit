# ReelKit Android Workspace

This is a lightweight Android workspace baseline. The host toolchain is installed outside the repository:

- Temurin JDK 21: D:\Android\jdk-21
- Android SDK (ANDROID_HOME and ANDROID_SDK_ROOT): D:\Android\Sdk
- Android CLI: C:\Users\mahmoud.saleh\AppData\AndroidCLI\android.exe
- Official SDK ADB: D:\Android\Sdk\platform-tools\adb.exe
- MuMu Player: 127.0.0.1:16384 (Android 15 / API 35, x86_64)

Run powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-env.ps1 before building to check the JDK, SDK components, command-line tools, and connected devices. Run powershell -NoProfile -ExecutionPolicy Bypass -File scripts/connect-mumu.ps1 to connect to MuMu using the official SDK ADB.

For a physical Android phone, enable Developer options by tapping **Build number** seven times in **Settings > About phone**, then open **Settings > Developer options**, turn on **USB debugging**, connect with a data-capable USB cable, and accept the debugging authorization prompt on the phone.

Use Neon to work in this repository and Codex to plan, implement, and review changes. Keep the workspace checks handy, make focused edits, and verify toolchain readiness before Android builds.
