"""Download the input-event logs of the Minecraft PvP sessions in markov-ai/gaming-500-hours
(Hugging Face, CC BY-NC 4.0) for markov_timing.py. Only events.json and the session metadata are
fetched, never the videos. Files go to human-data/markov/ (git-ignored; do not commit them).

Usage: python -I fetch_markov.py [outdir]
"""
import json
import os
import sys
import time
import urllib.request

REPO = "markov-ai/gaming-500-hours"
BASE = f"https://huggingface.co/datasets/{REPO}/resolve/main/"
API = f"https://huggingface.co/api/datasets/{REPO}/tree/main/minecraft?recursive=true"
WORDS = ("pvp", "combat", "bedwars", "duel", "practice", "ffa", "lifesteal", "mace", "crystal")


def get(url: str) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": "research-client"})
    with urllib.request.urlopen(req, timeout=300) as resp:
        return resp.read()


def main() -> None:
    out = sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(os.path.abspath(__file__)), "markov")
    os.makedirs(out, exist_ok=True)
    rows = [json.loads(line) for line in get(BASE + "metadata.jsonl").decode("utf-8").splitlines() if line.strip()]
    tree = json.loads(get(API).decode("utf-8"))
    paths = {x["path"].split("/")[1]: x["path"] for x in tree if x["path"].endswith("/events.json")}
    picked = []
    for r in rows:
        if r.get("game", "").lower() != "minecraft":
            continue
        text = (" ".join(r.get("tags") or []) + " " + (r.get("title") or "") + " " + (r.get("description") or "")).lower()
        if any(w in text for w in WORDS):
            picked.append(r)
    print(len(picked), "sessions")
    for r in picked:
        wid = r["workflow_id"]
        p = paths.get(wid)
        if p is None:
            continue
        with open(os.path.join(out, wid + ".meta.json"), "w", encoding="utf-8") as f:
            json.dump({k: r.get(k) for k in ("workflow_id", "title", "description", "tags", "duration_min")}, f)
        dst = os.path.join(out, wid + ".events.json")
        if os.path.exists(dst) and os.path.getsize(dst) > 0:
            continue
        for _ in range(3):
            try:
                data = get(BASE + p)
                with open(dst + ".part", "wb") as f:
                    f.write(data)
                os.replace(dst + ".part", dst)
                print("ok", wid, len(data))
                break
            except Exception as e:  # noqa: BLE001
                print("retry", wid, e)
                time.sleep(5)


if __name__ == "__main__":
    main()
