# Scan-App

Android-App für den Dokumentenscanner Ricoh fi-8170: ein Tipp auf „Scannen“, und der ganze Stapel
liegt als PDF auf dem FTP-Server, zum Beispiel einer FRITZ!Box. Ein PC ist nicht nötig.
Eine iOS-App kann später denselben gemeinsamen Kern nutzen.

Stand: Version 0.1.0, bisher nur mit nachgestelltem Scanner und FTP-Server getestet.

## Funktionen

- Presets für Auflösung, Papier, Rückseiten, Drehung, Kontrast, Rand, Format, Ordner und Dateiname
- Scanner im Heimnetz suchen, Scanner und FTP-Zugang testen
- Fertige Scans werden zuerst auf dem Handy gespeichert und erst nach geprüftem Upload gelöscht.
  Schlägt der Upload fehl, lassen sie sich später senden.
- Das FTP-Passwort liegt verschlüsselt im Android Keystore, getrennt von den Presets.

Die App spricht direkt mit dem Scanner. Solange sie scannt, sollte sie im Vordergrund bleiben.

## Aufbau

| Ordner | Inhalt |
| --- | --- |
| `shared/` | Scanner-Protokoll, PDF, FTP, Presets und Oberfläche (Kotlin Multiplatform) |
| `androidApp/` | Android-Start, Passwortspeicher, Symbol |
| `docs/PROTOCOL.md` | Netzwerkprotokoll des Scanners |

## Bauen

Benötigt werden JDK 17 oder neuer und das Android SDK (Pfad in `local.properties` oder `ANDROID_HOME`).

```
./gradlew :androidApp:assembleDebug     # APK in androidApp/build/outputs/apk/debug
./gradlew :shared:desktopTest :androidApp:testDebugUnitTest   # Tests, Bildschirmfotos in shared/build/screenshots
```

Es gibt absichtlich keine automatischen Builds auf GitHub.

## Lizenzhinweis

Das Scanner-Protokoll stammt aus [Omascan](https://github.com/mattwolfgang/omascan) von Matt Wolfgang,
MIT-Lizenz, siehe [LICENSES/omascan-MIT.txt](LICENSES/omascan-MIT.txt).
