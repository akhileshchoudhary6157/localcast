# LocalCast

Cast any video from an Android phone to an Android TV or another phone, straight over Wi-Fi. No account and no internet needed.

The same app does both jobs:

1. On the TV or other phone, open LocalCast and tap **Receive**. A QR code appears.
2. On the phone with the video, tap **Send**, then **Scan code**.
3. Pick a video. It plays on the other device, and your phone becomes the remote.
4. On the receiving device, tap **Save to this device** to keep a copy in `Movies/LocalCast`.

You can also share a video to LocalCast from the gallery, or type the address and code if a device has no camera.

## Get the app

Open the latest run under **Actions**, download **LocalCast** at the bottom of the page and unzip it. Needs Android 8 or later.

## Good to know

- Both devices must be on the same Wi-Fi, or one connected to the other's hotspot. Guest networks usually block devices from reaching each other.
- The receiver needs LocalCast installed, so this works on Android TV, Google TV and Fire TV, but not on Samsung or LG TVs.
- Videos are not converted. If the receiver can't play a format, it can still save the file.
- Each code works once. Traffic on your Wi-Fi is not encrypted, so use a network you trust.

## Code

- `core/`: servers, pairing and downloads in plain Kotlin, covered by unit tests (`./gradlew test`)
- `send/`, `receive/`: Android parts of each role
- `ui/`: screens
