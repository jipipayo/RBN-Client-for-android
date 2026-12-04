# RBN Client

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

Download `cty.dat` from [country-files.com](https://www.country-files.com/) (by Jim Reisert, AD1C)
and save it as `app/src/main/assets/cty.dat`. Without it the app works, but shows no countries.

## License

GPLv3. `itu_iso_mapping.txt` comes from the original project.
