---
path: /de/google-workspace-archivierte-nutzer-lizenz
lang: de
type: TechArticle
title: Archivierte Nutzer in Google Workspace: Lizenzkosten ({{AS_OF_YEAR}})
description: Archivierte Nutzer kosten weiter Geld: jeden Monat eine eigene Lizenz. Gesperrte kosten eine volle Lizenz. Wo Sie Ihren Preis sehen, und wann Löschen lohnt.
cta: Gesperrte Nutzer mit voller Lizenz kostenlos finden
updated: 2026-11-17
published: 2026-11-03
alternate-en: /google-workspace-archived-user-license
alternate-de: /de/google-workspace-archivierte-nutzer-lizenz
alternate-x-default: /google-workspace-archived-user-license
---

# Lizenz für archivierte Nutzer in Google Workspace: was sie kostet und wie sie funktioniert

**Ja, ein archivierter Nutzer kostet weiter Geld:** Google berechnet dafür jeden Monat eine Lizenz für
archivierte Nutzer, bis Sie das Konto löschen, und ein gesperrter Nutzer kostet mehr, eine volle Lizenz.
Eine **Lizenz für archivierte Nutzer** bewahrt Gmail, Drive und die übrigen Workspace-Daten
ehemaliger Mitarbeitender auf, ohne volle Lizenz: Das Konto kann sich nicht mehr anmelden,
verschwindet aus dem Adressbuch, und seine volle Lizenz kann nach 24 Stunden jemand anderes
bekommen. **Google nennt dafür keinen Preis.** Im flexiblen Tarif kommt die Lizenz für archivierte
Nutzer beim Archivieren auf die nächste Monatsrechnung; im Jahresvertrag kaufen Sie unter
**Abrechnung > Abos** das Abo „Google Workspace [Version] – Archivierter Nutzer“, und dort steht
sein Preis. Eine volle Business-Lizenz kostet im Jahresvertrag {{PRICE:starter:annual}} bis
{{PRICE:plus:annual}} pro Nutzer und Monat; was Sie durch Archivieren sparen, ist dieser Betrag
abzüglich dessen, was Ihr Abo für archivierte Nutzer berechnet, in jedem Monat, in dem Sie das Konto
behalten.

## Was die Lizenz für archivierte Nutzer kostet

- **Google veröffentlicht keinen Listenpreis.** Weder die Preisseite noch die Admin-Hilfe zu
  [archivierten Konten ehemaliger Mitarbeiter](https://knowledge.workspace.google.com/admin/users/archive-former-employee-accounts?hl=de)
  oder zum [Hinzufügen von Lizenzen für archivierte Nutzer](https://knowledge.workspace.google.com/admin/billing/add-archived-user-licenses?hl=de)
  nennen eine Zahl (geprüft am 3. November 2026). Blogs von Drittanbietern nennen wenige Dollar im
  Monat pro archiviertem Nutzer; das sind keine Preise von Google, und diese Seite übernimmt keinen davon.
- **Wo Sie Ihren Preis sehen.** Im **flexiblen Tarif** kaufen Sie Lizenzen für archivierte Nutzer
  nicht separat: Google fügt beim Archivieren eine hinzu und berechnet sie mit der nächsten
  Monatszahlung. Im **Jahresvertrag** steht das Abo unter Abrechnung > Abos; zusätzliche Lizenzen
  erhöhen die monatliche Zahlung, und nachkaufen können Sie erst, wenn alle vorhandenen zugewiesen
  sind. Über einen Reseller nennt der Reseller den Preis.
- **Sie passt zu Ihrer Edition.** Ein Business-Plus-Kunde kauft Lizenzen „Business Plus –
  Archivierter Nutzer“. Wechselt Ihr Haupt-Abo die Edition, muss das Abo für archivierte Nutzer
  mitwechseln, bevor Sie weitere Nutzer archivieren können.
- **Die Ersparnis ist eine monatliche Differenz, über Jahre.** Ein fünf Jahre lang archiviertes
  Konto sind sechzig Zahlungen. Vergleichen Sie den Preis für archivierte Nutzer mit dem vollen
  Preis oben, und mit den Kosten dafür, die Daten zu exportieren und das Konto zu löschen: null.

## Welche Editionen Nutzer archivieren können

Google nennt Business Starter, Business Standard und Business Plus, Enterprise Standard und
Enterprise Plus sowie Education Fundamentals, Education Standard und Education Plus. In den
Education-Editionen sind die Lizenzen für archivierte Nutzer im Abo enthalten; Business und
Enterprise zahlen dafür.

## Was ein archiviertes Konto behält und was es verliert

| | Archivierter Nutzer |
|---|---|
| Daten in Gmail, Drive, Kalender und den übrigen Diensten | Bleiben erhalten, am festgelegten Speicherort |
| Vault | Aufbewahrungsregeln und Holds gelten, wenn Sie Vault haben; berechtigte Admins können suchen und exportieren |
| Speicher | Zählt zum gemeinsamen Speicherpool der Organisation |
| Add-ons (Vault, Google Voice) | Bleiben beim Nutzer, bis Sie sie entfernen |
| Anmeldung | Nicht mehr möglich, auf keinem System |
| Neue E-Mails und Kalendereinladungen | Werden blockiert |
| Adressbuch | Aus der globalen Adressliste entfernt; im Verzeichnis als archiviert angezeigt |
| Statuswechsel | Löschen oder wieder aktivieren geht, sperren nicht |

Soll die Adresse weiter E-Mails empfangen, geben Sie sie vor dem Archivieren an eine Google-Gruppe
oder als Alias an das Konto einer aktuellen Mitarbeiterin oder eines Mitarbeiters: beides kostet nichts.

## So archivieren Sie einen Nutzer in der Admin-Konsole

1. Öffnen Sie **Verzeichnis > Nutzer** und zeigen Sie auf den Nutzer.
2. Klicken Sie auf **Weitere Optionen**. In den Business-Editionen wählen Sie **Nutzer löschen** und
   dann **Nutzer archivieren**; in den Enterprise-Editionen direkt **Nutzer archivieren**.
3. Klicken Sie auf **Fertig**.

Für viele Nutzer auf einmal laden Sie die Nutzer-CSV mit **Archived** in der Spalte
**New Status [Upload Only]** hoch, oder setzen das Flag `archived` über die Admin SDK Directory API.
Im Jahresvertrag brauchen Sie vorher eine freie Lizenz für archivierte Nutzer; neu gekaufte Lizenzen
können bis zu 48 Stunden brauchen, bis sie verfügbar sind. Die volle Lizenz des Nutzers lässt sich
nach 24 Stunden neu zuweisen.

**Wieder aktivieren** geht nur mit einer freien vollen Lizenz der passenden Edition; ohne sie
schlägt der Schritt fehl und der Nutzer bleibt archiviert. Danach weisen Sie die Workspace-Lizenz
von Hand zu.

## Sperren, archivieren oder löschen: was jede Variante kostet

| | Gesperrt | Archiviert | Gelöscht |
|---|---|---|---|
| Berechnete Lizenz | Die volle Lizenz | Die Lizenz für archivierte Nutzer | Keine |
| Daten | Bleiben | Bleiben; Vault gilt | Weg nach Googles kurzer Wiederherstellungsfrist |
| Anmeldung | Blockiert | Blockiert | Konto existiert nicht mehr |
| Rückgängig | Ja | Ja, mit freier Lizenz | Nur kurz |

Sperren ist die teure Variante: Google berechnet gesperrte Nutzer wie aktive, ein „nur gesperrter“
Ex-Mitarbeiter kostet auf Business Standard also weiter {{PRICE:standard:annual}} im Monat. Sperren
ist der richtige Zustand für ein paar Tage, bis Sie entschieden haben, nicht für ein Jahr.

{{CTA}}

## Wann sich Archivieren lohnt und wann Löschen günstiger ist

- **Sie müssen das Postfach aufbewahren**, wegen eigener Aufbewahrungsregeln, einer Prüfung oder
  eines Legal Hold: archivieren, und mit Vault eine Aufbewahrungsregel darauf legen, wenn Sie Vault haben.
- **Sie müssen gelegentlich in den E-Mails suchen:** archivieren. Ein exportiertes Postfach ist
  schwerer zu durchsuchen als ein archiviertes in Vault.
- **Sie brauchen nur die Dateien:** Drive-Eigentum an eine Kollegin oder einen Kollegen übertragen
  (die Admin-Konsole bietet das beim Löschen an), die Adresse über Gruppe oder Alias weiterleiten,
  dann löschen.
- **Sie brauchen nichts:** exportieren, was Gesetz oder Team brauchen, dann löschen. Keine
  monatliche Zahlung.
- **Noch unklar:** jetzt archivieren. Im Jahresvertrag klären Sie die Liste vor der Verlängerung,
  dann lässt sich auch die Zahl der Lizenzen für archivierte Nutzer senken.

Archivierte Konten geraten leicht in Vergessenheit. Zählen Sie sie in derselben Durchsicht wie Ihre
ungenutzten Lizenzen: [Ungenutzte Google Workspace Lizenzen finden](/de/ungenutzte-google-workspace-lizenzen)
beschreibt die Routine, [Google Workspace Lizenzmanagement](/de/google-workspace-lizenzmanagement),
wo jeder Schritt in der Admin-Konsole liegt.

{{CTA}}

## Häufige Fragen

**Kostet ein archivierter Nutzer weiter Geld?**
Ja: die Lizenz für archivierte Nutzer, jeden Monat, bis Sie das Konto löschen. Sie kostet weniger
als eine volle Lizenz, ist in Business und Enterprise aber nicht kostenlos.

**Ist Sperren günstiger als Archivieren?**
Nein. Ein gesperrter Nutzer wird als volle Lizenz berechnet. Archivieren ist der günstigere Weg,
die Daten zu behalten.

**Kann ein archivierter Nutzer noch E-Mails empfangen?**
Nein, neue E-Mails und Kalendereinladungen werden blockiert. Richten Sie vor dem Archivieren eine
Gruppe oder einen Alias ein, wenn an der Adresse weiter Post ankommen soll.

**Zählen die Daten archivierter Nutzer zu unserem Speicher?**
Ja, zum gemeinsamen Speicherpool der Organisation.

**Wie schnell kann ich die freie Lizenz neu vergeben?**
Nach 24 Stunden.

**Muss ich Lizenzen für archivierte Nutzer kaufen, bevor ich jemanden archivieren kann?**
Im flexiblen Tarif nicht: Beim Archivieren kommt eine hinzu und wird ab der nächsten Zahlung
berechnet. Im Jahresvertrag brauchen Sie ein Abo für archivierte Nutzer mit einer freien Lizenz,
gekauft unter Abrechnung > Abos.

Quellen: Google Workspace Admin-Hilfe,
[Konten ehemaliger Mitarbeiter archivieren](https://knowledge.workspace.google.com/admin/users/archive-former-employee-accounts?hl=de)
und [Lizenzen für archivierte Nutzer hinzufügen](https://knowledge.workspace.google.com/admin/billing/add-archived-user-licenses?hl=de).
