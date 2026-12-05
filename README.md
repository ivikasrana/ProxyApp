# ProxyApp

[![license](https://img.shields.io/badge/license-MIT%20%2B%20Commercial-blue.svg)](#license)

**Share your Android phone's mobile data as a proxy, or use another phone's proxy as a VPN.**

ProxyApp is a small Android app (Kotlin, Jetpack Compose) with two modes in one APK:

- **Server**: shares the phone's mobile data with devices on its hotspot, USB tethering or the same Wi-Fi,
  through an HTTP/HTTPS proxy and a SOCKS5 proxy. Outgoing traffic is always sent over cellular.
- **Client**: connects another Android device to a ProxyApp server, either as a full-device VPN or as a
  system HTTP proxy.

It is also the phone side of [**DualLink**](https://github.com/ivikasrana/DualLink), a Windows app that merges
a PC's own internet with the phone's mobile data.

## Features

- HTTP/HTTPS proxy on port `8080` (also serves `/proxy.pac`) and SOCKS5 on port `1080`, with UDP ASSOCIATE.
- Outgoing sockets bound to the cellular network, and only LAN clients accepted.
- Optional **Only paired devices**: a pairing key is required (SOCKS5 user/pass and HTTP Basic, user `proxyapp`).
- Pairing by QR code, by **Find server** (`GET http://<gateway>:8080/proxyapp/info`) or by typing the address and key.
- Client **VPN mode** using [hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel) (all apps, TCP + UDP, DNS mapped).
- Client **Proxy mode** (Android 10+): VpnService HTTP proxy chained to the server's SOCKS5.
- Keeps sharing with the screen off (foreground service, Wi-Fi lock, battery-optimisation prompt).
- Built for low-end phones too: minSdk 26, armeabi-v7a included, release APK about 3 MB.

## Use

### Share mobile data (server)

1. Turn on mobile data and the hotspot (or USB tethering).
2. Open ProxyApp > **Server** > **Start sharing**. Allow notifications and, on Android 17+, **local network access**,
   otherwise devices on the hotspot cannot reach the proxy.
3. Set the proxy shown under "Proxy address" on the other device, scan the QR code, or pair from DualLink.
4. On phones with aggressive battery savers, allow ProxyApp to run in the background.

### Use another phone's data (client)

1. Join the server phone's hotspot.
2. Open ProxyApp > **Client** > **Find server** (or scan its QR code), choose VPN or Proxy mode, and connect.

## Build

Needs JDK 17+, Android SDK and NDK `29.0.14206865` (the native tunnel is built with ndk-build).

```sh
./gradlew :app:assembleDebug        # or assembleRelease
```

On Windows, `build.ps1` builds and copies the APK to `dist\` (`-Release`, `-All`, `-Install` to install with adb).

`app/src/main/jni/hev-socks5-tunnel` is a vendored copy of hev-socks5-tunnel and its submodules, with git
symlinks replaced by real files so it builds on Windows.

## Permissions

| Permission | Why |
| --- | --- |
| `INTERNET`, `ACCESS_NETWORK_STATE`, `CHANGE_NETWORK_STATE` | Run the proxy and use mobile data |
| `ACCESS_WIFI_STATE`, `CHANGE_WIFI_STATE`, `NEARBY_WIFI_DEVICES`, location | Hotspot / Wi-Fi details and the optional local-only hotspot |
| `ACCESS_LOCAL_NETWORK` (Android 17+) | Accept connections from devices on the hotspot / LAN |
| `FOREGROUND_SERVICE` (+ `CONNECTED_DEVICE`), `POST_NOTIFICATIONS` | Keep sharing in the background with a notification |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `WAKE_LOCK` | Keep working with the screen off |
| `BIND_VPN_SERVICE` | Client VPN mode |
| `CAMERA` | Scan a pairing QR code (optional) |

## Third-party

- [hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel) and its submodules (MIT; see their LICENSE files).
- ZXing and CameraX for QR scanning.

## License

ProxyApp is dual licensed:

- **[MIT License](LICENSE)**: free for personal, open source and commercial use, with
  attribution and no warranty.
- **[Commercial License](COMMERCIAL-LICENSE.md)**: for use without attribution, with
  warranty, support or custom terms.

Third-party components keep their own licenses (see above). Contributions are accepted under the MIT License.
