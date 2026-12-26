# Netzwerkprotokoll des Ricoh/Fujitsu fi-8170

Abgeleitet aus `privet_client.py` des Projekts [Omascan](https://github.com/mattwolfgang/omascan)
(Stand v0.4.0, Commit `5cfb414`). Der Autor hat das Protokoll aus einem Mitschnitt der
Windows-Software des Herstellers rekonstruiert. Dieses Dokument beschreibt nur, was in dessen Code
steht. Alles unter „Offen" ist nicht belegt.

## Transport

- HTTP/1.1 ohne TLS auf Port 80, eine dauerhaft offene Verbindung pro Scanvorgang
- keine Anmeldung, kein Scanner-Code
- keine Ankündigung per mDNS, SSDP oder WS-Discovery; Geräte findet man nur durch Abfragen von
  `/api/privet/info` auf jeder Adresse

| Methode | Pfad | Zweck |
|---|---|---|
| GET | `/api/privet/info` | Geräteinformationen als JSON (`manufacturer`, `model`, `serialNumber`, `firmwareVersion`) |
| POST | `/api/privet/session` | alle Befehle |
| GET | `/image/image_N.jpeg` | JPEG-Daten einer gescannten Seite |

## Befehlsrahmen

Anfrage (`Content-Type: application/json`):

```json
{"commandId": "Client001", "method": "<Befehl>", "parameters": { ... }, "commandTimeOut": "5"}
```

- `commandId`: fortlaufend `Client001`, `Client002`, ...
- `commandTimeOut`: Sekunden als Zeichenkette, fehlt bei `readImageBlock` und `getSession`
- fast alle Werte sind Zeichenketten, auch Zahlen und Wahrheitswerte

Antwort:

```json
{"status": "success", "results": {"session": {"sessionId": "..."}, ...}}
```

Alles andere als `"status": "success"` gilt als Fehler.

## Ablauf eines Scanvorgangs

```
createSession
sendTask
startCapturing
wiederhole, beginnend mit Block 1:
    readImageBlock(N)            -> Metadaten für Vorder- und Rückseite eines Blatts
    GET <uri> je Seite           -> JPEG
    releaseImageBlocks(N, N+1)
    N += 2
stopCapturing
closeSession
```

Ein Blockpaar entspricht einem Blatt. Der Scanner scannt in diesem Auftrag immer beidseitig.

## Befehle

| Befehl | Parameter (in dieser Reihenfolge) | commandTimeOut |
|---|---|---|
| `createSession` | `connect: "PSIP"`, `sendTo: [...]`, `sessionTimeOut: "1"`, `userId: "PFULimited"` | 5 |
| `getSession` | `operationCode: 1` (Zahl), `sessionId` | – |
| `sendTask` | `sessionId`, `task` | 5 |
| `startCapturing` | `ignore_mf_detection: "false"`, `restartCapturing: "false"`, `sessionId` | 70 |
| `readImageBlock` | `duplexMetadata: "enable"`, `imageBlockNum` (Zahl), `sessionId`, `withMetadata: "enable"` | – |
| `releaseImageBlocks` | `imageBlockNum` (Zahl), `lastImageBlockNum` (Zahl), `sessionId` | 60 |
| `stopCapturing` | `pauseScanning: "false"`, `sessionId` | 5 |
| `closeSession` | `sessionId` | 5 |

`sendTo` ist eine Liste aus 51 Einträgen der Form `{"id": "0", "locale": "0x0409", "name": "One Push Scan"}`;
die Einträge 1 bis 50 haben einen leeren Namen.

### Antwort auf readImageBlock

`results.metadata` ist eine Liste mit einem Eintrag je Seite (Aufbau aus dem Code, Werte als Beispiel):

```json
{
  "address": {"source": "front", "uri": "/image/image_1.jpeg", "sheetNumber": 0},
  "image":   {"size": 366279, "pixelWidth": 2480, "pixelHeight": 3508, "resolution": 300},
  "status":  {"endOfScan": "false"}
}
```

- `source`: `front` oder `back`
- `sheetNumber` ist laut Omascan immer 0 und unbrauchbar
- Ob die Zahlen als Zahl oder Zeichenkette kommen, geht aus dem Code nicht hervor; die App akzeptiert beides

### Ende des Stapels

- `status.endOfScan == "true"` an einer Seite, oder
- leere `metadata`, oder
- der Scanner beantwortet `readImageBlock` nicht mehr (Zeitüberschreitung). Omascan wertet auch jeden
  Fehler an dieser Stelle als Stapelende, ein Papierstau sieht deshalb genauso aus.

## Scanauftrag (sendTask)

Struktur: `task.actions.streams.sources` mit den Gruppen unten. Jedes Attribut hat die Form
`{"attribute": "<Name>", "values": {"value": "<Wert>"}}`.

| Gruppe | Attribut | Wert im Mitschnitt |
|---|---|---|
| `docAnnotations.verticalLine` | `verticalLine` | `disable` |
| `feedControls.background` | `bgColor` | `forceWhite` |
| `feedControls.doubleFeed` | `overlap`, `length`, `deviceSpecification` | `disable` |
| | `response` | `notify` |
| | `iOMFLength` | `0` |
| `feedControls.ejection` | `synchronousEjection`, `synchronousNextFeed` | `disable` |
| `feedControls.noSeparation` | `noSeparationControl` | `deviceSpecification` |
| `feedControls.numberOfSheets` | `sheetCounts` | `0` |
| `feedControls.paperProtection` | `paperProtection`, `soundJam`, `paperProtection3` | `deviceSpecification` |
| `feedControls.prePick` | `prePickControl` | `enable` |
| `pixelFormats` | `resolution` | dpi, z. B. `300` |
| | `width`, `height`, `paperWidth`, `paperLength` | in 1/1200 Zoll |
| | `automaticSize`, `automaticDeskew` | `disable` |
| | `offsetWidth`, `offsetHeight` | `0` |
| | `compression` | `jpeg` |
| | `jpegQuality` | 0–100 |
| | `jpgSubSampling` | `422` |
| | `dropoutColor` | `green` |
| | `endOfPageDetection`, `overscan`, `tabCropping` | `on` |
| | `cropMargin` | `0.0` |
| | `highSpeedMode` | `off` |
| | `sRGBPattern`, `moireRemoval` | `deviceSpecification` |
| `pixelFormats.pixelFormat` | (kein Attribut, direktes Feld) | `rgb24` |
| `readControls.imageCacheMode` | `imageCacheMode` | `scannerMemory` |
| `readControls.imageTransferMethod` | `imageTransferMethod` | `alternate` |
| `source` | (direktes Feld) | `feeder` |

Maße in 1/1200 Zoll: A4 = 9921 × 14031, Letter = 10200 × 13200. Der Einzug ist laut Omascan
höchstens 8,5 Zoll (10200) breit.

## Beobachtungen am echten Gerät

fi-8170, Firmware `0T00`, Dezember 2026:

- `/api/privet/info` liefert deutlich mehr als die vier oben genannten Felder, unter anderem
  `api` (Liste der beiden Schnittstellen), `deviceState` (`noSession` im Ruhezustand), `inUse`,
  `id`, `deviceName`, Zählerstände (`count`) und Rohdatenfelder (`eeprom`, `vitalProductData`).
- Mit angeschlossenem USB-Kabel: `inUse: "true"`, `id: "other user"`. Ohne: `inUse: "false"`,
  `id: "unknown"`.
- Ein Scan mit Höhe 14031 (A4) bei 300 dpi liefert 2480 × 3504 Pixel, also etwas weniger als
  die rechnerischen 3508 Zeilen.
- Mit `overscan: on` beginnt das Bild rund 190 Zeilen (16 mm, etwa 760 Einheiten) vor der
  Papiervorderkante. Bei Höhe 14031 fehlen deshalb die letzten 16 mm des Blatts.
- Horizontal liegt das Blatt bis auf etwa 1 mm im Bildfenster.
- Papierweiß liegt bei etwa 245 von 255, der Hintergrund im Vorlauf bei 208 bis 215. Die von
  Omascan beschriebene starke Abdunklung war bei Dokumenten nicht zu sehen.

## Offen

- **Scan-Taste am Gerät:** `sendTo` mit „One Push Scan" und der im Scanablauf ungenutzte Befehl
  `getSession` deuten darauf, dass der Windows-Treiber so den Tastendruck abfragt. Nicht belegt.
- **Graustufen, Schwarzweiß, einseitig:** Welche anderen Werte `pixelFormat` und die Attribute
  annehmen, ist unbekannt.
- **Helligkeit:** Die JPEGs sind laut Omascan deutlich dunkler als die Ausgabe von PaperStream.
  Omascan korrigiert nachträglich mit `out = 1 - exp(-k * in)`, k ≈ 3,08 / 3,14 / 3,14 für R/G/B.
  Ob `sRGBPattern` damit zusammenhängt, ist ungeprüft.
- **Leerer Einzug:** Wie `startCapturing` ohne Papier antwortet, steht nicht im Code.
