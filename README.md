# CBZ to PDF Converter

This is still a work in progress. The objective of this code is to successfully convert any type of manga/comic compressed file (`.cbz, .cbr, .zip, etc...`) to a pdf.

A cbz file normally consists of all the pages of the comic and a xml file which contains all the metadata about it, like:
- Author
- Penciller
- Title
- Series
- Chapter
- Genre (normally includes a lot of tags)
- some other informations... (like where you downloaded it)

This metadata does not apply very well to the pdf, so you have to convert it.

## Instructions

To initialize the project, make sure you have:
- A `bash terminal`
- [`python >= 3.14`](https://www.python.org/downloads/)
- The [`make`](https://www.gnu.org/software/make/) command

Then all you have to do is create the enviroment and run the program, which can be done by using the following commands:

```bash
    make venv
    make run
```
Or just use `make all` to do both of those commands. Just **be careful** to not use this all the time, use just `make run` after you created the enviroment. 

## Android app

<img src="android/icon.png" alt="CBZ to PDF icon" width="96">

The `android/` folder holds an Android version of the converter (Kotlin, Android 7.0+), made by ItzCrynix. **Download the APK from the [Releases](https://github.com/ItzCrynix/CBZ-to-PDF-converter/releases) page.**

It follows the same rules as the Python script:

- pages are the `.jpg`, `.jpeg`, `.png` and `.webp` files of the archive, in name order (`page2` comes before `page10`);
- the `ComicInfo.xml` metadata goes into the PDF with the same conversion table (`Series` → Title, `Title` → Subject, `Writer`/`Penciller` → Author, `Genre` → Keywords, the other tags as custom fields);
- the PDF is saved as `<Series>/<Series> - Capitulo <Number>.pdf` in the folder you choose. An archive without a series or a number keeps its own file name.

In the app you choose the folder where PDFs are saved, then convert one or more files, or every `.cbz` / `.zip` of a folder. You can also open or share a `.cbz` with the app from a file manager. JPEG pages go into the PDF as they are, without re-encoding them.

### Building

You need JDK 17 or newer and the Android SDK (or Android Studio, which brings both: open the `android/` folder in it).

```bash
    cd android
    ./gradlew assembleRelease             # APK in app/build/outputs/apk/release/
    ./gradlew testDebugUnitTest           # unit tests
    ./gradlew connectedDebugAndroidTest   # conversion tests, on a connected device or emulator
```

The APK is named `cbz-to-pdf-v<version>-release.apk`; the version is set at the top of `android/app/build.gradle.kts`.

To sign it with the release key, so that it installs as an update of the published versions, set these in `~/.gradle/gradle.properties` (or as environment variables) before building:

```properties
CBZ_KEYSTORE_FILE=/path/to/cbz-to-pdf-release.jks
CBZ_KEYSTORE_PASSWORD=...
CBZ_KEY_ALIAS=cbz-to-pdf
CBZ_KEY_PASSWORD=...
```

Without them the APK is signed with the debug key: fine for testing, but Android will not install it over a published release. Never commit the keystore.

Each push that changes `android/` also builds the APK with GitHub Actions: download it from the run's **Artifacts**.
