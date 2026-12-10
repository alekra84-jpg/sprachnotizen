# Abgleich-Protokoll Rekorder ↔ Handy

Version 1. Gilt für USB (Phase 3) und Bluetooth (Phase 6) gleichermaßen.
Umsetzung: Firmware `firmware/main/core/sync_proto.c`, `sync_session.c`;
App `android/app/src/main/java/de/sprachnotizen/app/proto/Protocol.kt`, `sync/SyncClient.kt`.

## Transport

**USB:** Der Rekorder ist ein USB-Kombigerät mit VID `0x303A` (Espressif) und PID `0x4021`
(TinyUSB-Standard-PID für CDC + Vendor; nur für die eigene Nutzung, für eine Weitergabe des
Geräts bei Espressif eine eigene PID beantragen).

| Schnittstelle | Klasse | Zweck |
|---|---|---|
| CDC-ACM „Sprachnotizen Log“ | 0x02/0x0A | Logs, serielle Befehle (`status`, `settime`, …), Neustart zum Flashen |
| Vendor | 0xFF | Abgleich, je ein Bulk-Endpunkt IN/OUT (64 Byte, Full Speed) |

Die App erkennt den Rekorder an VID/PID (`res/xml/device_filter.xml`) und startet beim Anstecken.

**Bluetooth LE (Phase 6, ab Firmware 0.7.0):** derselbe Byte-Strom (gleiche Rahmen und Befehle) über GATT.

| | UUID | Eigenschaften |
|---|---|---|
| Dienst | `5e7d0001-8c3a-4b8e-9f2d-6a1c2b3d4e5f` | wird beworben, Name „Sprachnotizen“ |
| RX (Handy → Rekorder) | `5e7d0002-…` | Schreiben mit Antwort, nur verschlüsselt |
| TX (Rekorder → Handy) | `5e7d0003-…` | Benachrichtigen (CCCD 0x2902) |

- Der Rekorder wirbt **nur auf Anforderung**: Taste 1 (BOOT) doppelt oder „⟳ Abgleichen“ (ohne USB). Danach 2 min
  erreichbar; ohne Verbindung schaltet er Bluetooth ganz ab (Funk und Stack, keine Schlafsperre mehr).
  Nach `BYE` und Trennen: Abschalten nach 5 s. Getrennt ohne `BYE`: wirbt erneut bis zum Fensterende.
- Verbindung: 2M-PHY, Datenlänge 251, MTU 247 (Nutzlast je Benachrichtigung MTU − 3). Einmalige
  Bluetooth-Kopplung (LE Secure Connections, „Just Works“, Bonding) verschlüsselt die Verbindung; die
  Anmeldung per HMAC bleibt zusätzlich bestehen.
- **Koppeln eines neuen Handys nur per USB**: `PAIR_REQUEST`/`PAIR_STATUS` über Bluetooth werden mit
  `pair_usb_only` abgewiesen – das Geheimnis geht nie über Funk.
- Angemeldet, aber 150 s ohne Daten: der Rekorder trennt. Die App hält eine Sitzung, in der sie auf die
  Umwandlung wartet, mit `SET_TIME` alle 60 s wach und schickt die Texte danach in derselben Verbindung.
- Steckt USB, hat USB Vorrang: Bluetooth-Rahmen erhalten `busy`, umgekehrt ebenso.
- Android: Einrichtung über den Companion Device Manager (Auswahl-Dialog, kein Standort nötig); Android
  weckt die App (`RecorderPresenceService`), sobald der Rekorder wirbt.

## Rahmen

```
'S' 'N' | ver (1) | type (1) | seq (u16 LE) | flags (u16 LE, 0) | len (u32 LE) | payload[len] | crc32 (u32 LE)
```

- Kopf 12 Byte, `ver` = 1, Nutzdaten höchstens 64 KiB.
- `crc32`: CRC-32/IEEE (wie zlib, `java.util.zip.CRC32`) über Kopf + Nutzdaten.
- Antworttyp = Anfragetyp | `0x80`, gleiche `seq`. Fehler: Typ `0xFF`.
- Unlesbare Rahmen (CRC, Länge) werden verworfen; der Empfänger sucht den nächsten Rahmenanfang.
- Nutzdaten sind JSON (UTF-8), außer `AUDIO_DATA`.

## Befehle

| Typ | Name | Anfrage | Antwort | Anmeldung nötig |
|---|---|---|---|---|
| 0x01 | HELLO | `{proto, app, device_id}` | `{proto, device, fw, serial, paired, profile?, max_chunk}` | nein |
| 0x02 | PAIR_REQUEST | `{device_id, profile, name, secret}` | `{status:"pending"}` | nein |
| 0x03 | PAIR_STATUS | `{device_id}` | `{status: none\|pending\|accepted\|rejected}` | nein |
| 0x04 | AUTH_BEGIN | `{device_id}` | `{nonce}` | nein |
| 0x05 | AUTH | `{device_id, nonce, mac}` | `{ok, mac, profile}` | nein |
| 0x06 | SET_TIME | `{unix}` | `{ok}` | ja |
| 0x10 | LIST_PENDING | `{}` | `{notes:[{id, profile, created, duration, size}]}` | ja |
| 0x11 | GET_AUDIO | `{id, offset, max}` | `AUDIO_DATA` (0x91), binär | ja |
| 0x12 | ACK_AUDIO | `{id}` | `{ok}` | ja |
| 0x20 | PUT_TEXT | `{id, text, category}` | `{ok}` | ja |
| 0x21 | PUT_UPDATE | `{id, text, category}` | `{ok}` | ja |
| 0x22 | DELETE | `{id}` | `{ok}` | ja |
| 0x23 | LIST_DELETED | `{}` | `{ids:[…]}` | ja |
| 0x24 | ACK_DELETED | `{id}` | `{ok}` | ja |
| 0x30 | BYE | `{}` | `{ok}`, Sitzung endet | nein |

`profile` ist `"work"` oder `"private"`. `secret`, `nonce`, `mac` sind Base64 (Standardalphabet).
`profile` je Notiz ab Firmware 0.3.8: Die App lehnt Notizen eines fremden Profils ab (doppelte Absicherung).
`created` Unix-Zeit (UTC), `duration` in ms, `size` in Byte.

Ab Firmware 0.5.0 (Phase 5):
- **PUT_TEXT / PUT_UPDATE**: Text (UTF-8, höchstens 4000 Byte) und Kategorie (`idee`, `aufgabe`, `einkauf`,
  `termin`, `erinnerung`, `notiz` (ab 0.6.0), `sonstiges`; Groß-/Kleinschreibung egal, leer = keine, Unbekanntes = sonstiges). Der Rekorder
  speichert den Text, setzt die Notiz auf „fertig“ (ungelesen) und **löscht erst danach sein Audio**.
  Die App löscht ihre WAV-Kopie erst nach dieser Bestätigung. Beide Befehle verhalten sich gleich.
- **DELETE**: Am Handy gelöschte Notiz auch am Rekorder löschen (ohne Grabstein).
- **LIST_DELETED / ACK_DELETED**: Am Rekorder gelöschte, schon übertragene Notizen
  (Grabsteine in `/sdcard/deleted.txt`, nur das eigene Profil). Die App löscht sie und bestätigt jede einzeln.
- Fremdes Profil oder unbekannte ID: `not_found`. Für die App heißt das „dort schon weg“ – erledigt.

**AUDIO_DATA** (0x91): `offset (u32 LE) | total (u32 LE) | Daten`. Höchstens 16 KiB je Block.
Ein leerer Block bedeutet: Ende erreicht.

**Fehler** (0xFF): `{error, message, request}`. Codes: `bad_frame`, `bad_version`, `bad_request`,
`unknown_command`, `not_paired`, `auth_required`, `auth_failed`, `not_found`, `pair_full`, `busy`,
`io_error`, `not_implemented`.

Unbekannte Befehle werden mit `unknown_command` abgelehnt, unbekannte JSON-Felder ignoriert.
`proto` in HELLO erlaubt spätere Erweiterungen (z. B. Kalender-Termine an den Rekorder).

## Ablauf eines Abgleichs

```
HELLO ─► paired?
  nein: PAIR_REQUEST ─► Rekorder zeigt „Neues Handy: Arbeit – koppeln?“ + Code
        PAIR_STATUS (jede Sekunde) bis accepted / rejected (Zeitlimit 120 s)
AUTH_BEGIN ─► nonce_dev
AUTH (nonce_app, mac_app) ─► mac_dev (App prüft: Rekorder kennt das Geheimnis)
SET_TIME
LIST_DELETED ─► je ID: hier löschen ─► ACK_DELETED
DELETE (Warteschlange der App)
PUT_TEXT (fertige Texte), PUT_UPDATE (am Handy geänderte Texte)
LIST_PENDING
für jede Notiz: GET_AUDIO (offset 0, 16 KiB …) ─► vollständig gespeichert ─► ACK_AUDIO
BYE
```

Robustheit:
- Jeder Befehl ist wiederholbar. Ein wiederholtes `ACK_AUDIO` ändert nichts.
- Die App speichert Teil-Downloads (`<id>.wav.part`) und setzt beim nächsten Mal am Ende fort.
- Nach `ACK_AUDIO` gilt die Notiz auf dem Rekorder als „übertragen“. **Das Audio bleibt auf dem
  Rekorder**, bis der Text angekommen ist (`PUT_TEXT`).
- Ältere Firmware antwortet auf die Phase-5-Befehle mit `not_implemented`/`unknown_command`:
  Die App lässt ihre Warteschlangen dann einfach liegen.
- Bricht die Verbindung ab, setzt der Rekorder die Sitzung zurück (USB getrennt oder 60 s ohne Daten).

## Kopplung und Anmeldung

- Die App erzeugt einmalig eine Geräte-ID (UUID) und ein 32-Byte-Geheimnis.
- Kopplungscode (6 Ziffern, auf beiden Seiten berechnet, nicht übertragen):
  `HMAC-SHA256(secret, "SN-PAIR" ‖ device_id)`, erste 4 Byte big-endian, mod 1 000 000.
- Der Rekorder speichert höchstens 2 Handys (Geräte-ID, Geheimnis, Profil-Typ, Name) im NVS.
  Ein drittes wird mit `pair_full` abgewiesen. Entkoppeln: Menü → Gekoppelte Handys.
- Anmeldung, gegenseitig:
  - App: `mac_app = HMAC(secret, "SN-AUTH-APP" ‖ nonce_dev ‖ nonce_app ‖ device_id)`
  - Rekorder: `mac_dev = HMAC(secret, "SN-AUTH-DEV" ‖ nonce_app ‖ nonce_dev ‖ device_id)`
  - Jede `nonce_dev` gilt nur für einen Versuch.

## Profiltrennung

Nach der Anmeldung kennt der Rekorder den Profil-Typ des Handys. Er listet nur Notizen dieses
Typs. `GET_AUDIO` und `ACK_AUDIO` für Notizen eines anderen Profils antworten mit `not_found`:
Die Notizen sind für dieses Handy unsichtbar, nicht nur verboten.

## Testvektoren

Geheimnis `00 01 02 … 1f`, Geräte-ID `test-device-0001`, `nonce_dev = 10 11 … 1f`, `nonce_app = 20 21 … 2f`:

| Wert | Ergebnis |
|---|---|
| Kopplungscode | `516942` |
| `mac_app` | `3433ca4c6387716e1176b65505f6690bcc7b35023b875a3b1db05633faf5f614` |
| `mac_dev` | `86dd4c6a605ef1566fe4ed0f57001ff213d2e56c05183ffdcb7bf611e9357ab1` |
| HELLO, seq 7, Nutzdaten `{}` | `534e010107000000020000007b7dfb8efada` |

Geprüft in `firmware/test_host/test_sync.c` und `android/app/src/test/.../ProtocolTest.kt`.
