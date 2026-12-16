# Foto-Sicherung

Android-App, die am letzten Tag jedes Monats die Bilder dieses Monats vom Handy
auf den USB-Stick der Fritzbox (SMB/FRITZ.NAS) kopiert.

- nur im WLAN und nur, wenn die Fritzbox im Heimnetz erreichbar ist
- klappt es am Stichtag nicht, wird beim naechsten Mal nachgeholt
- am 1. des Folgemonats wird der Vormonat noch einmal nachgezogen (Bilder vom spaeten letzten Tag)
- Bilder werden nur kopiert, nie geloescht, auf dem Stick wird nie etwas ueberschrieben oder geloescht
- Ablage: `<Zielordner>/<Name>/<yyyy-MM>/<Datei>`

## APK bauen

Push auf `main` startet den Workflow (Actions, "APK bauen").
Die APK liegt danach unter dem Lauf als Artifact `Foto-Sicherung-APK`.

Die APK wird immer mit demselben Schluessel (`keystore/fotobackup.jks`) signiert,
neue Versionen koennen deshalb ohne Deinstallation drueberinstalliert werden.
