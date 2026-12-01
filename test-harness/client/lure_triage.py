"""
Triage of GitHub repositories that advertise free Minecraft cheat clients, from metadata only: the
repository record, its file list, its release assets (names, sizes, uploaders) and the README text.
Nothing is downloaded apart from the README; no asset, archive or linked file is fetched.

  python -I client/lure_triage.py owner/repo [owner/repo ...] [--json out.json]

The signs it scores are those of the 2024-2026 "free cheat" malware campaigns on GitHub (fake
clients and mods whose release is an archive with a Windows loader, repositories with no source,
SEO-stuffed descriptions and bought stars):
* no Java/Kotlin sources, or only a README, while releases or the README offer a download;
* release assets that are archives or Windows executables (.zip .rar .7z .exe .msi .scr .bat);
* the README pointing at archives, file hosts or link shorteners, asking to disable antivirus,
  giving an archive password, or offering a "loader"/"injector"/"launcher";
* SEO wording ("free download", "2026", "undetected", long keyword lists) and random-looking owner
  names (letters plus long digit runs);
* stars without forks, issues or history (stars per day of age).
A high score means "do not run, report"; a low score is not a clearance (read the source).
"""
from __future__ import annotations

import json
import re
import sys
import urllib.error
import urllib.request
from datetime import datetime, timezone

UA = {"User-Agent": "augur-research", "Accept": "application/vnd.github+json"}
ARCHIVE = re.compile(r"\.(zip|rar|7z|exe|msi|scr|bat|cmd|ps1|vbs|lnk|iso|img)$", re.I)
README_SIGNS = [
    (3, "asks to disable antivirus / add an exclusion", re.compile(r"(disable|turn off|deactivate)[^.\n]{0,40}(antivirus|defender|av\b)|"
                                                                   r"add[^.\n]{0,20}exclusion|false positive", re.I)),
    (3, "archive password given", re.compile(r"pass(word)?\s*[:=]\s*\S{2,}|password[^.\n]{0,20}(is|:)\s*\S+", re.I)),
    (2, "links to an archive or executable", re.compile(r"https?://\S+\.(zip|rar|7z|exe|msi)\b", re.I)),
    (2, "file host or link shortener", re.compile(r"mediafire|mega\.nz|gofile|anonfiles|dropbox\.com/s|drive\.google|"
                                                  r"bit\.ly|tinyurl|cutt\.ly|shorturl|is\.gd|t\.ly|linktr\.ee|sites\.google", re.I)),
    (2, "loader / injector / launcher download", re.compile(r"\b(loader|injector|launcher)\.(exe|zip|rar)|download (the )?(loader|injector)", re.I)),
    (1, "SEO wording", re.compile(r"free download|undetected|no ban|2026 (edition|version)|best (free )?(hack|cheat)|"
                                  r"for windows\b|all features unlocked", re.I)),
    (1, "download badge / button", re.compile(r"img\.shields\.io/badge/download|\[!\[download", re.I)),
]


def get(url: str):
    try:
        return json.load(urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=30))
    except urllib.error.HTTPError as e:
        return {"_error": e.code}


def readme(repo: str, branch: str) -> str:
    for name in ("README.md", "readme.md", "README.MD", "README"):
        try:
            with urllib.request.urlopen(urllib.request.Request(
                    f"https://raw.githubusercontent.com/{repo}/{branch}/{name}", headers={"User-Agent": "augur-research"}),
                    timeout=30) as r:
                return r.read(200_000).decode("utf-8", "replace")
        except urllib.error.HTTPError:
            continue
    return ""


def triage(repo: str) -> dict:
    info = get(f"https://api.github.com/repos/{repo}")
    if "_error" in info:
        return {"repo": repo, "error": info["_error"], "score": None}
    branch = info.get("default_branch", "main")
    tree = get(f"https://api.github.com/repos/{repo}/git/trees/{branch}?recursive=1")
    files = [e["path"] for e in tree.get("tree", []) if e.get("type") == "blob"] if isinstance(tree, dict) else []
    rels = get(f"https://api.github.com/repos/{repo}/releases?per_page=10")
    rels = rels if isinstance(rels, list) else []
    text = readme(repo, branch)
    signs: list[tuple[int, str]] = []
    sources = [f for f in files if f.endswith((".java", ".kt", ".gradle", ".gradle.kts"))]
    assets = [(a["name"], a["size"], (a.get("uploader") or {}).get("login"), a.get("download_count"))
              for r in rels for a in r.get("assets", [])]
    bad_assets = [a for a in assets if ARCHIVE.search(a[0])]
    if not sources:
        signs.append((3, f"no Java/Kotlin sources or build files ({len(files)} files)"))
    if bad_assets:
        signs.append((3, f"archive/executable release assets: {', '.join(a[0] for a in bad_assets[:4])}"))
    # The Gradle wrapper script, CI workflows and build scripts are normal in a source repository.
    committed = [f for f in files if ARCHIVE.search(f) and not re.search(
        r"(^|/)gradlew(\.bat)?$|(^|/)\.github/|(^|/)build\.(bat|cmd|ps1)$|third_party/", f, re.I)]
    if committed:
        signs.append((2, f"archives/executables committed to the repo: {', '.join(committed[:4])}"))
    for w, what, rx in README_SIGNS:
        m = rx.search(text)
        if m:
            signs.append((w, f"README: {what} ({m.group(0)[:60]!r})"))
    owner = info.get("owner", {}).get("login", "")
    if re.search(r"[a-z]{3,}\d{5,}|^[a-z]+\d{4,}-[a-z]+$|-(pixel|oss|svg|alt|ux|create)$", owner, re.I):
        signs.append((1, f"generated-looking owner name {owner!r}"))
    desc = info.get("description") or ""
    if re.search(r"free|2026|undetected|best", desc, re.I) and re.search(r"client|hack|cheat|mod", desc, re.I):
        signs.append((1, f"SEO description {desc[:80]!r}"))
    created = datetime.fromisoformat(info["created_at"].replace("Z", "+00:00"))
    age = max(1.0, (datetime.now(timezone.utc) - created).days)
    stars = info.get("stargazers_count", 0)
    if stars >= 20 and info.get("forks_count", 0) <= 2 and info.get("open_issues_count", 0) == 0:
        signs.append((2, f"{stars} stars ({stars / age:.1f} a day since creation) with {info.get('forks_count')} "
                         f"forks and no issues (bought stars?)"))
    score = sum(w for w, _ in signs)
    return {"repo": repo, "score": score, "verdict": "LURE (do not run)" if score >= 6 else "suspicious" if score >= 3 else "no lure signs",
            "signs": [s for _, s in signs], "stars": stars, "forks": info.get("forks_count"), "created": info["created_at"],
            "pushed": info.get("pushed_at"), "license": (info.get("license") or {}).get("spdx_id"), "files": len(files),
            "source_files": len(sources), "assets": assets[:10], "description": desc[:200], "readme_chars": len(text)}


def main() -> int:
    args = sys.argv[1:]
    out = None
    if "--json" in args:
        i = args.index("--json")
        out = args[i + 1]
        args = args[:i] + args[i + 2:]
    results = []
    for repo in args:
        r = triage(repo)
        results.append(r)
        print(f"{r['repo']:52s} score {r['score']!s:>4} {r.get('verdict', 'error ' + str(r.get('error')))}")
        for s in r.get("signs", []):
            print(f"      - {s}")
        if r.get("assets"):
            print(f"      assets: {r['assets'][:4]}")
    if out:
        with open(out, "w", encoding="utf-8") as f:
            json.dump(results, f, indent=1)
    return 0


if __name__ == "__main__":
    sys.exit(main())
