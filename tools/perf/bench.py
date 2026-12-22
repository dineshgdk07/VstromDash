"""Times what the screens and the pack do, on a database from seed.py (it adds a table: use a copy).

Usage: python3 bench.py copy.db
Desktop SQLite; a mid-range phone is usually 2 to 4 times slower.
"""
import sqlite3, sys, time, json, zipfile, os, io, struct, statistics, datetime as dt
db = sys.argv[1]
c = sqlite3.connect(db)
c.execute("PRAGMA cache_size=-8000")  # ~8 MB page cache, closer to a phone than desktop default
def timeit(fn, n=3):
    ts = []
    for _ in range(n):
        t = time.perf_counter(); r = fn(); ts.append(time.perf_counter() - t)
    return statistics.median(ts) * 1000, r
FIN = "endTs IS NOT NULL AND mergedIntoId IS NULL AND isDemo = 0"
def finished(): return c.execute(f"SELECT * FROM rides WHERE {FIN} ORDER BY startTs DESC").fetchall()
def track(rid):
    kids = c.execute("SELECT * FROM rides WHERE mergedIntoId = ? ORDER BY startTs", (rid,)).fetchall()
    out = []
    for i in [rid] + [k[0] for k in kids]:
        out += c.execute("SELECT * FROM track_points WHERE rideId = ? ORDER BY ts", (i,)).fetchall()
    return out
def tele(rid): return c.execute("SELECT * FROM telemetry_samples WHERE rideId = ? ORDER BY ts", (rid,)).fetchall()
res = {}
rides = finished()
res['rides'] = len(rides)
res['track_points'] = c.execute("SELECT COUNT(*) FROM track_points").fetchone()[0]
res['db_mb'] = round(c.execute('PRAGMA page_count').fetchone()[0]*4096/1e6)
res['finished_rides_ms'], _ = timeit(finished)
now = rides[0][1]
def today():
    return c.execute(f"SELECT * FROM rides WHERE {FIN} AND startTs >= ? AND startTs < ? ORDER BY startTs", (now-86400000, now+86400000)).fetchall()
res['cockpit_refresh_ms'], _ = timeit(lambda: (finished(), today()))
longest = max(rides, key=lambda r: r[2]-r[1])
res['one_long_ride_detail_ms'], pts = timeit(lambda: (track(longest[0]), tele(longest[0])))
def discover():
    n = 0
    for r in rides: n += len(track(r[0]))
    return n
res['discover_all_tracks_ms'], n = timeit(discover, 1)
res['discover_points_loaded'] = n
def explorer():
    n = 0
    for r in rides[:50]: n += len(track(r[0]))   # routeStats
    month = [r for r in rides if r[1] >= now - 30*86400000]
    for r in month: n += len(track(r[0]))      # month thumbnails
    return n
res['explorer_reload_ms'], res['explorer_points_loaded'] = timeit(explorer, 1)
yr = [r for r in rides if r[1] >= now - 365*86400000]
res['year_recap_ms'], res['year_recap_points'] = timeit(lambda: sum(len(track(r[0])) for r in yr), 1)
# --- alternatives
c.execute("DROP TABLE IF EXISTS track_previews")
c.execute("CREATE TABLE track_previews(rideId INTEGER PRIMARY KEY, points BLOB NOT NULL)")
t = time.perf_counter()
for r in rides:
    p = c.execute("SELECT lat,lng FROM track_points WHERE rideId=? ORDER BY ts", (r[0],)).fetchall()
    step = max(1, len(p)//300)
    s = p[::step][:300]
    c.execute("INSERT INTO track_previews VALUES(?,?)", (r[0], b''.join(struct.pack('<ff', a, b) for a, b in s)))
c.commit()
res['build_previews_once_ms'] = (time.perf_counter()-t)*1000
def load_prev():
    n = 0
    for rid, blob in c.execute("SELECT rideId, points FROM track_previews"):
        n += len(struct.unpack(f'<{len(blob)//4}f', blob))//2
    return n
res['discover_with_previews_ms'], res['preview_points'] = timeit(load_prev)
res['previews_mb'] = round(c.execute("SELECT SUM(LENGTH(points)) FROM track_previews").fetchone()[0]/1e6, 2)
res['month_totals_sql_ms'], _ = timeit(lambda: c.execute(f"SELECT strftime('%Y-%m', startTs/1000,'unixepoch','+330 minutes') m, COUNT(*), SUM(gpsDistanceM)/1000.0, SUM(movingSec), MAX(maxSpeedKmh) FROM rides WHERE {FIN} GROUP BY m").fetchall())
# backup: stream every row as JSON lines into a zip (like the streamed pack)
def backup(path, where=""):
    with zipfile.ZipFile(path, 'w', zipfile.ZIP_DEFLATED) as z:
        for tbl in ['rides', 'ride_segments', 'fuel_events', 'telemetry_samples', 'track_points']:
            cols = [d[1] for d in c.execute(f"PRAGMA table_info({tbl})")]
            with z.open(f"{tbl}.json", 'w') as f:
                w = io.TextIOWrapper(f, 'utf-8')
                w.write('[')
                first = True
                q = f"SELECT * FROM {tbl}" + (where.format(t=tbl) if where else "")
                for row in c.execute(q):
                    if not first: w.write(',')
                    w.write(json.dumps(dict(zip(cols, row)))); first = False
                w.write(']'); w.flush(); w.detach()
    return os.path.getsize(path)
t = time.perf_counter(); size = backup('/tmp/full_'+os.path.basename(db)+'.zip')
res['full_backup_s'] = round(time.perf_counter()-t, 1); res['full_backup_mb'] = round(size/1e6)
cut = now - 7*86400000
wk = " WHERE {t}.%s >= %d" 
def wk_where(): return None
t = time.perf_counter()
with zipfile.ZipFile('/tmp/week_'+os.path.basename(db)+'.zip', 'w', zipfile.ZIP_DEFLATED) as z:
    for tbl, col in [('rides','startTs'),('telemetry_samples','ts'),('track_points','ts')]:
        rows = c.execute(f"SELECT * FROM {tbl} WHERE {col} >= ?", (cut,)).fetchall()
        z.writestr(f"{tbl}.json", json.dumps(rows))
res['week_increment_s'] = round(time.perf_counter()-t, 2); res['week_increment_mb'] = round(os.path.getsize('/tmp/week_'+os.path.basename(db)+'.zip')/1e6, 1)
if os.path.exists('/tmp/copy_'+os.path.basename(db)+'.db'): os.remove('/tmp/copy_'+os.path.basename(db)+'.db')
t = time.perf_counter(); c.execute("VACUUM INTO ?", ('/tmp/copy_'+os.path.basename(db)+'.db',))
with zipfile.ZipFile('/tmp/dbcopy_'+os.path.basename(db)+'.zip', 'w', zipfile.ZIP_DEFLATED) as z: z.write('/tmp/copy_'+os.path.basename(db)+'.db', 'db.sqlite')
res['db_file_backup_s'] = round(time.perf_counter()-t, 1); res['db_file_backup_mb'] = round(os.path.getsize('/tmp/dbcopy_'+os.path.basename(db)+'.zip')/1e6)
print(json.dumps(res))
