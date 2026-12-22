# yamabiko for Android

A minimal Android `VpnService` client powered by yamabiko's built-in TUN and
gVisor core (`yamabiko.RunTunnel`) via direct TUN file-descriptor I/O.

## How it works

- `mobile/tunnel_fd.go` adds `StartTunnelDeferred` and `AttachTunnelFd` so Go
  reads and writes the Android TUN file descriptor directly (`os.NewFile` in
  non-blocking mode) without per-packet JNI copying.
- `YamabikoVpnService` configures the system VPN interface from the settings
  returned by `StartTunnelDeferred`, calls `addDisallowedApplication(packageName)`
  to prevent routing loops, and hands the detached fd to Go.
- `route.split = "client"` is recommended in the TOML configuration so direct
  networks are split inside yamabiko's userspace stack across all Android
  versions.

## Building with GitHub Actions

Push changes or trigger the **android** workflow manually from the Actions
tab. The workflow builds `yamabiko.aar` with `gomobile` (`arm64-v8a` and
`armeabi-v7a`) and compiles a signed installable APK (`yamabiko-android-apk`
artifact).

By default the release APK is signed with Gradle's debug keystore so it can be
installed immediately. To sign with your own keystore, add these repository
secrets:

- `KEYSTORE_BASE64`: base64-encoded `.jks` / `.keystore` file
- `KEYSTORE_PASSWORD`: keystore password
- `KEY_ALIAS`: key alias
- `KEY_PASSWORD`: key password
