# Rebuilding the SPAKE2 binding

The project distributes the Java binding in `local-pairing/src/main/java/io/github/muntashirakon/crypto/spake2`. Its corresponding JNI and C sources are in `local-pairing/third_party/spake2-native`. The APK loads a separate `libspake2.so` for the device ABI. See the [copyright, license and binary notices](assets/local-pairing-notices/NOTICE.txt).

Use the Android NDK (r28 or later includes default support for 16 KiB pages), CMake, and Ninja. From the repository root, set `ANDROID_NDK_HOME` to your NDK and `SPAKE_BUILD` to a writable build directory. For example, run in PowerShell:

```powershell
$nativeSrc = (Resolve-Path 'local-pairing/third_party/spake2-native').Path
foreach ($abi in 'arm64-v8a','armeabi-v7a','x86','x86_64') {
    $buildDir = Join-Path $env:SPAKE_BUILD $abi
    $outputDir = (Join-Path $buildDir 'lib') -replace '\\', '/'
    cmake -S $nativeSrc -B $buildDir -G Ninja "-DCMAKE_TOOLCHAIN_FILE=$env:ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" "-DANDROID_ABI=$abi" -DANDROID_PLATFORM=android-26 -DCMAKE_BUILD_TYPE=Release "-DCMAKE_LIBRARY_OUTPUT_DIRECTORY=$outputDir"
    if ($LASTEXITCODE) { throw 'CMake configuration failed' }
    cmake --build $buildDir
    if ($LASTEXITCODE) { throw 'Native build failed' }
    Copy-Item -LiteralPath "$outputDir/libspake2.so" -Destination "local-pairing/src/main/jniLibs/$abi/libspake2.so"
}
.\gradlew.bat :app:assembleDebug
```

Keep the JNI class and native method names compatible or update the Java binding, JNI registration and consumer rules together. The regular app build compiles the Java binding and packages the replacement libraries. The debug build is signed with your local debug key. A personal release can use your own signing key. Android requires matching signatures for in-place upgrades. A fresh emulator or test profile with a separate installation permits testing the replacement without disturbing existing collections.
