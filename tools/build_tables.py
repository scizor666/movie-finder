#!/usr/bin/env python3
"""Rebuilds the two tables the app ships with, from Wikidata (CC0), using the QLever query service.

imdb_links.bin        sorted big-endian (key, IMDb number) pairs; key = TMDB ID * 2, plus 1 for series
dark_comedy_ids.txt   TMDB IDs of movies whose Wikidata genre is black comedy
"""
import pathlib, struct, urllib.parse, urllib.request

ASSETS = pathlib.Path(__file__).parent.parent / "app/src/main/assets"
PREFIX = "PREFIX wdt: <http://www.wikidata.org/prop/direct/> PREFIX wd: <http://www.wikidata.org/entity/> "

def query(sparql):
    r = urllib.request.Request("https://qlever.dev/api/wikidata", data=urllib.parse.urlencode({"query": PREFIX + sparql}).encode(),
                               headers={"Accept": "text/tab-separated-values", "User-Agent": "MovieFinder build script"})
    lines = urllib.request.urlopen(r, timeout=120).read().decode().splitlines()[1:]
    return [[c.strip('"').split('"')[0] for c in l.split("\t")] for l in lines]

links = {}
for prop, series in (("P4947", 0), ("P4983", 1)):
    for tmdb, imdb in query(f"SELECT ?t ?i WHERE {{ ?x wdt:{prop} ?t; wdt:P345 ?i }}"):
        if tmdb.isdigit() and imdb.startswith("tt") and imdb[2:].isdigit() and int(tmdb) < 2**30:
            key, n = int(tmdb) * 2 + series, int(imdb[2:])
            links[key] = min(n, links.get(key, n))
dark = {int(t[0]) for t in query("SELECT ?t WHERE { ?x wdt:P4947 ?t; wdt:P136 ?g . VALUES ?g { wd:Q53094 wd:Q5778924 } }") if t[0].isdigit()}
if len(links) < 300_000 or len(dark) < 400:
    raise SystemExit(f"Too few results ({len(links)} links, {len(dark)} dark comedies); nothing was changed")
(ASSETS / "imdb_links.bin").write_bytes(b"".join(struct.pack(">ii", *p) for p in sorted(links.items())))
(ASSETS / "dark_comedy_ids.txt").write_text("".join(f"{i}\n" for i in sorted(dark)))
print(f"{len(links)} links, {len(dark)} dark comedies")
