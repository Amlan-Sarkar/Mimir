import os
import re
import sys


def main() -> None:
    tag = sys.argv[1] if len(sys.argv) > 1 else "v1.1.0"
    ver = tag.lstrip("v")

    notes = ""
    candidates = [
        "CHANGELOG.md",
        os.path.join(os.path.dirname(os.path.dirname(__file__)), "CHANGELOG.md"),
    ]
    for cand in candidates:
        if os.path.exists(cand):
            with open(cand, "r", encoding="utf-8") as f:
                content = f.read()
            pattern = rf"##\s*\[?{re.escape(ver)}\]?[^\n]*\n(.*?)(?=\n##|\Z)"
            match = re.search(pattern, content, re.DOTALL)
            if match:
                notes = match.group(1).strip()
                break

    if not notes:
        notes = "- Official **Mimir** desktop release featuring local-first knowledge vault, hybrid semantic search, OCR, and Whisper audio transcription."

    checksums_block = ""
    sums_path = os.path.join("release-assets", "SHA256SUMS.txt")
    if os.path.exists(sums_path):
        rows = []
        with open(sums_path, "r", encoding="utf-8") as sf:
            for line in sf:
                parts = line.strip().split(maxsplit=1)
                if len(parts) == 2:
                    digest, fname = parts[0], os.path.basename(parts[1])
                    rows.append(f"| `{fname}` | `{digest}` |")
        if rows:
            checksums_block = (
                "\n---\n\n### Verification Checksums (SHA-256)\n\n"
                "| File | SHA-256 Digest |\n"
                "| :--- | :--- |\n"
                + "\n".join(rows)
                + f"\n\n*Full checksums file also attached: [SHA256SUMS.txt](https://github.com/Amlan-Sarkar/Mimir/releases/download/{tag}/SHA256SUMS.txt)*\n"
            )

    has_apk = (
        os.path.exists("Mimir-Android.apk")
        or os.path.exists(os.path.join("release-assets", "Mimir-Android.apk"))
    )
    android_link = (
        f"[Download Mimir-Android.apk](https://github.com/Amlan-Sarkar/Mimir/releases/download/{tag}/Mimir-Android.apk)"
        if has_apk
        else "*APK artifact not attached to this build.*"
    )

    body = f"""### What's New in Mimir {tag}
{notes}

---

### Windows Desktop Packages (x64)

| Package | Format | Download |
| :--- | :--- | :--- |
| **Mimir Setup *(Recommended)*** | `.exe` Per-User Installer | [Download Mimir-Setup.exe](https://github.com/Amlan-Sarkar/Mimir/releases/download/{tag}/Mimir-Setup.exe) |
| **Mimir Portable** | Standalone `.zip` | [Download Mimir-Windows-x64.zip](https://github.com/Amlan-Sarkar/Mimir/releases/download/{tag}/Mimir-Windows-x64.zip) |

---

### Android Native Edition (Kotlin + Jetpack Compose)

| Platform | Package | Direct Link |
| :--- | :--- | :--- |
| **Android 7.0+ (`minSdk 24`)** | Signed Release APK | {android_link} |

*Local-first SQLite FTS5 + semantic RRF retrieval, offline heuristic extraction, ML Kit OCR (Latin + Devanagari), PdfBox PDFs, live mic & `.m4a` recording, Android Share Sheet integration, and optional Gemini / OpenAI / Ollama BYOK.*
{checksums_block}
"""
    with open("release_body.md", "w", encoding="utf-8") as f:
        f.write(body)
    print(f"Generated release_body.md for {tag} successfully.")


if __name__ == "__main__":
    main()
