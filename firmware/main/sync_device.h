/* Rekorder-Seite der Abgleich-Sitzung (SD, Notizen, Kopplung, Uhr, Anzeige) – für USB und später BLE. */
#pragma once
#include "core/sync_session.h"

/* Füllt ops mit den Gerätefunktionen; send/ctx setzt der Transport. */
void sync_device_ops(sync_ops_t *ops);
/* Nach Verbindungsende offene Dateien schließen */
void sync_device_close(void);
