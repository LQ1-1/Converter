Hallo Leute, ich bin Anfänger für Deutsch. In letzter Zeit bereite ich mich für die Goethe-Prüfung vor. Auf der Website von Goethe-Instituts habe ich nur wenige Übungsmaterialien gefunden. Auf Youtube habe ich viele Videos mit Prüfungsaufgaben entdeckt, z.B. Guru Talks, Grenzenlosci u.s.w. Beim Üben am Computer oder auf dem Handy fand ich es ein bisschen umständlich, mit den Aufgaben im Video zu arbeiten. Besonders auf dem Handy fiel es mir schwer, die Bilder zu bearbeiten. Deshalb habe ich  diese Tool gemacht, von Video zu PDF zu wechseln. Dann mann kann auf die Aufgaben mit dem S-Pen schreiben und sie zum Lesen mit zwei Fingern vergrößern.

Vielen Dank an Guru Talks, Grenzenlosci und alle anderen YouTube-Kanäle, die solche Übungsvideos zur Verfügung stellen. Eure Videos helfen mir sehr bei der Prüfungsvorbereitung!



# Converter

Converter turns exam papers shown in social media videos into PDFs that you can write on with an S Pen on a Samsung phone.

| App | What it does |
| --- | --- |
| [Mac app (Swift)](Converter-PC/README.md) | Extracts stable frames from a local video and lets you preview and organize the pages before exporting them as a PDF. |
| [Android app (Kotlin)](Converter-Android/README.md) | Lets you browse PDFs, write your answers by hand, and save your annotations manually. |

## How to use Converter

1. On your Mac, drag a local video into the app, confirm the crop area, and start extraction. For best results, choose a video that shows each page in full and keeps the exam paper at a consistent position and size.
2. Review the page order in the thumbnail view, remove unwanted pages, and add any missing frames from the timeline. By default, the app saves the PDF in the same folder as the video, with the question and answer pages in their original order.
3. Transfer the PDF to your phone and tap **Browse PDF files** (浏览 PDF 文件) on the Converter home screen to open it. Write with the S Pen, swipe with one finger to browse, and pinch with two fingers to zoom. When you finish, tap **Save** (保存) in the tool drawer. For listening exercises, play the audio separately.

## Testing

On the Mac, frame extraction and PDF export were tested with two videos from the local `Example Exam Material/` folder. The Goethe A1 sample produced a 28-page PDF, and the B1 sample produced an 11-page PDF. Git ignores this folder.

The Android app built successfully, and a local check confirmed that saved PDF annotations could be read back. S Pen input and permission to save changes back to files opened through Samsung My Files still need to be tested on a Galaxy S24 Ultra.

## Project documentation

- [Design decisions](docs/design/DESIGN_DECISIONS.md)
- [Project handoff](docs/handoff/HANDOFF.md)
