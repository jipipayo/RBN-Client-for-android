<p align="center">
  <img src="docs/play/icon-512.png" alt="RBN Client logo: a turtle with a beret next to a radio" width="160">
</p>

# RBN Client

**User guide / Guía de uso:** [wiki](https://github.com/jipipayo/RBN-Client-for-android/wiki) (Español · English)

Android client for the [Reverse Beacon Network](https://www.reversebeacon.net/).
A rewrite in Kotlin and Jetpack Compose of
[ReverseBeaconClient](https://github.com/camilstaps/ReverseBeaconClient) by Camil Staps.

## Layout

- `core`: plain Kotlin (parser, connection, filters, country lookup) with unit tests.
- `app`: Android UI.

## Build

    ./gradlew :core:test :app:assembleDebug

GitHub Actions builds a debug APK on every push.

## Country data

`app/src/main/assets/cty.dat` is the country file by Jim Reisert, AD1C, from
[country-files.com](https://www.country-files.com/) (version 20261130). Replace it
with a newer download to update it.

## Privacy

See [PRIVACY.md](PRIVACY.md).

## License

GPLv3. `itu_iso_mapping.txt` comes from the original project.
