package vade.android.integration

// A browser-only checkout stays buildable before tools/build-android-noise.sh.
// No cookie fallback is allowed for callers asking for a device pairing.
internal val nativeBackend: NativeBackend? = null
