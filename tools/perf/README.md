# Performance scripts

Seeded databases and timings behind the "keep the app fast as rides pile up" work (PR for
schema 12). They use desktop Python and SQLite, so treat the numbers as relative: a mid-range
phone is usually 2 to 4 times slower.

```
python3 tools/perf/seed.py data/local/schemas/dev.gdk.bumblebee.data.local.BumblebeeDb/11.json y3.db 3
cp y3.db copy.db && python3 tools/perf/bench.py copy.db
```

Seed with schema 11 to time the old way (every screen reads full tracks); `bench.py` also builds
a 300-point preview per ride to time the new way, writes a full pack and a one-week add-on, and
copies the database file for comparison.

Measured 21 Dec 2026 (3 years, heavy rider: 1,559 rides, 4.3 million GPS points):

| | Before | After |
|---|---|---|
| Open Discover (every ride's map) | 4.7 s | 11 ms from previews |
| Database size | 531 MB | 249 MB (older than 12 months thinned, time-only indexes dropped) |
| Weekly backup | 279 MB full pack | 2 to 4 MB add-on |

The app's own Kotlin preview and thinning code over the same database (JVM, sqlite-jdbc):
Discover 5.6 s to 75 ms; building every preview once 6.0 s; thinning 2.06 million points in
9.2 s; compacting 1.7 s; 531 MB to 278 MB.
