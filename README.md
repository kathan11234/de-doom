# de-doom

An Android app that gets you off your phone at night and out of bed in the morning.
Two partners keep each other accountable.

- **Night:** after your bedtime, chosen apps and sites lock and the screen turns black & white.
- **Morning:** a quiet alarm, then walk 60 steps to unlock.
- **Partner:** see each other's day, appeal broken rules, pick each other's penalties.

## Build

```
./gradlew assembleDebug
```

The APK is in `app/build/outputs/apk/debug/`. For partner sync, first add
`dedoom.server=https://your-server/dedoom` to `local.properties`.

On the phone, open **Setup** and finish every step. Black & white needs one command over USB:

```
adb shell pm grant com.dedoom.app android.permission.WRITE_SECURE_SETTINGS
```

## Server

`server/relay.py` syncs the two phones. Python 3.8+, standard library only, data in SQLite.
It only ever sees encrypted data (AES-256-GCM, keyed by the pairing code).

```
sudo mkdir -p /opt/dedoom && sudo cp server/relay.py /opt/dedoom/ && sudo cp server/dedoom-relay.service /etc/systemd/system/
sudo systemctl enable --now dedoom-relay
```

Caddy: `handle_path /dedoom/* { reverse_proxy 127.0.0.1:8770 }`. Test: `python3 server/test_relay.py`.
