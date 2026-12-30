# Lebensleistung

Deutschsprachige Android-App für die vier festgelegten Körpergewichtsübungen. Kotlin, Jetpack Compose, Room, DataStore, Coroutines, Navigation Compose und WorkManager. Die App hat keine `INTERNET`-Berechtigung und implementiert keinen eigenen Netzwerkzugriff. Es gibt kein Konto, keine Werbung und kein Tracking.

Trainingsdaten und Einstellungen liegen lokal in der App. Androids automatische Gerätesicherung kann App-Daten sichern, wenn sie auf dem Gerät aktiviert ist; Ziel und Verhalten richten sich nach Android und den Geräteeinstellungen. Zusätzlich bietet die App einen bewusst gestarteten JSON-Export und -Import.

Der Quellcode dieses Projekts steht unter der MIT-Lizenz. Siehe [LICENSE](LICENSE).

## Projektstand

Enthalten sind:

- Viererrotation mit Tagesziel 2–5; unvollständige Tage tragen nichts vor. Neue Übung wird am Folgetag nach erfülltem Ziel aktiv. Tageszieländerungen gelten ab morgen.
- Wiederholungs- und Haltezeiteingabe, persistenter Timer mit monotone Zeitquelle während desselben Geräteboots und Wiederherstellung nach Prozessabbruch.
- Separate Lebensleistung, Bestwerte, Eintragsbearbeitung und bestätigtes Löschen sowie Verlaufskurven je Übung.
- Pause/Fortsetzen, Tagesabschluss mit freiwilliger Notiz und tägliche WorkManager-Erinnerung mit Android-13-Benachrichtigungsberechtigung.
- Versionierter JSON-Export/Import. Vor einem Import wird eine interne Sicherung angelegt; die gewählte Sicherung ersetzt Einträge und Einstellungen erst nach Bestätigung und vollständiger Validierung.
- Kurze Einführung, Übungsanleitungen und lokale Room-Migrationen für bestehende Installationen.

Der Build verwendet Android Gradle Plugin 9.4.1, Kotlin 2.5.0 (AGP-integriert), Gradle Wrapper 9.9.4, Android API 37 und Compose BOM 2026.09.00. Das Mindest-Android ist API 26. `testDebugUnitTest assembleDebug lintDebug` war erfolgreich: acht Unit-Tests bestanden und Lint meldet keine Findings. In dieser Umgebung war kein Android-Gerät oder Emulator für eine Installationsprüfung verfügbar. Debug-APK: `app/build/outputs/apk/debug/app-debug.apk`.

## Projekt öffnen und bauen

1. Android Studio installieren und starten.
2. **Open** auswählen und den Ordner `Lebensleistung` öffnen.
3. Gradle synchronisieren lassen. Beim ersten Start lädt Gradle gegebenenfalls Abhängigkeiten herunter.
4. Für den Build **Build → Build Bundle(s) / APK(s) → Build APK(s)** wählen.
5. Android Studio zeigt danach **Locate**. Die APK liegt unter `app/build/outputs/apk/debug/app-debug.apk`.

Alternativ im Projektordner im Terminal `./gradlew testDebugUnitTest assembleDebug` ausführen. Beim ersten Wrapper-Aufruf ist eine Internetverbindung für die Gradle-Distribution und Bibliotheken nötig.

## APK installieren

Die APK per USB oder einer selbst gewählten Dateiübertragung auf das Android-Gerät kopieren und öffnen. Falls Android fragt, darf die Datei-App für diesen Vorgang Apps aus unbekannten Quellen installieren. Diese Freigabe lässt sich danach wieder ausschalten. Eine Release-APK für dauerhafte Verteilung benötigt eine eigene Signatur.

## Testen

Die Tests decken 2–5 Einheiten, Tageswechsel, unvollständige Tage, Zielwechsel ab morgen, Viererrotation und Dauerformatierung ab. In Android Studio **Run Tests** wählen oder `./gradlew testDebugUnitTest` ausführen. Lint läuft mit `./gradlew lintDebug`. Die App wurde nicht auf Gerätevarianten und Android-Versionen manuell durchgetestet.

## Datenexport und Import

In **Einstellungen** eine JSON-Datei exportieren oder eine Sicherungsdatei auswählen. Ein Import ersetzt die aktuellen Daten nach einer Bestätigung. Vorher legt die App im privaten Speicher eine Sicherung `before-import-*.json` an. Beschädigte und nicht unterstützte Dateien werden vor dem Ersetzen abgewiesen.

## Öffentliche APK auf GitHub

Die APK sollte als Asset eines GitHub Releases veröffentlicht werden, nicht im Quellcode-Repository. Dafür in Android Studio **Build → Generate Signed Bundle / APK → APK → release** wählen und einen Release-Schlüssel erstellen oder auswählen. Der aktuelle Projektstand enthält noch keine Release-Signatur.

Den privaten Schlüssel und seine Passwörter außerhalb des Repositorys sicher aufbewahren und sichern. Jede spätere APK muss mit demselben Schlüssel signiert sein, damit Android sie als Update installieren kann. Die Debug-APK unter `app/build/outputs/apk/debug/` ist nur zum Testen gedacht und nicht die reguläre öffentliche Release-APK.
