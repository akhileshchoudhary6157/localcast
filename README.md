# LocalCast

Cast any video, and send any file, from an Android phone to an Android TV or another phone, straight over Wi-Fi. No account and no internet needed.

The same app does both jobs:

1. On the TV or other phone, open LocalCast and tap **Receive**. A QR code appears.
2. On the phone with the video, tap **Send**, then **Scan code**.
3. Pick a video. It plays on the other device, and your phone becomes the remote.
4. On the receiving device, tap **Save to this device** to keep a copy in `Movies/LocalCast`.

## iPhone, iPad and computers

These need no app, only a web browser on the same Wi-Fi.

- **From an iPhone to a TV or Android device:** tap **Receive** there, then point the iPhone's Camera app at the code and open the link. Choose a video to play, or files to send.
- **From Android to an iPhone:** tap **Send**, then **iPhone or computer**, and scan that code with the iPhone. Videos play on the page, and files can be downloaded.

The page must stay open while it plays or sends. Its connection isn't encrypted, so the browser may call it "Not secure".

## Send files

Connect the same way, then tap **Choose files** under **Send files**. Pick as many as you like. The other device saves them without asking, in `LocalCast` folders inside `Movies`, `Pictures`, `Music` and `Download`. Both devices need the latest version.

## Chromecast

TVs with Chromecast show up under **Or use Chromecast**, and play videos without LocalCast installed. They play mostly MP4 files, and can't receive files.

## Other ways in

You can also share videos and files to LocalCast from the gallery or a file manager, or type the address and code if a device has no camera.

## Get the app

Open the latest run under **Actions**, download **LocalCast** at the bottom of the page and unzip it. Needs Android 8 or later.

## Good to know

- Both devices must be on the same Wi-Fi, or one connected to the other's hotspot. Guest networks usually block devices from reaching each other.
- LocalCast can be installed on Android TV, Google TV and Fire TV, but not on Samsung or LG TVs. Those need a Chromecast.
- Videos are not converted. If the receiver can't play a format, it can still save the file.
- Each code works once. Traffic on your Wi-Fi is not encrypted, so use a network you trust.

## Code

- `core/`: servers, pairing and downloads in plain Kotlin, covered by unit tests (`./gradlew test`)
- `send/`, `receive/`: Android parts of each role
- `ui/`: screens
