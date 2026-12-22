"""Seeds a VstromDash database with years of made-up rides around Hosur, to time the slow paths.

Usage: python3 seed.py data/local/schemas/dev.gdk.bumblebee.data.local.BumblebeeDb/12.json out.db 3

Profile (a heavy rider): two commutes most weekdays, a Sunday ride of about 2.5 hours and a
6-hour trip most months; GPS at 1 point a second, bike data every 5 seconds. About 22,000 km and
400 riding hours a year.
"""
import json, sqlite3, random, math, sys, time, datetime as dt
schema, out, years = sys.argv[1], sys.argv[2], float(sys.argv[3])
random.seed(7)
con = sqlite3.connect(out)
db = json.load(open(schema))["database"]
for e in db["entities"]:
    con.execute(e["createSql"].replace("${TABLE_NAME}", e["tableName"]))
    for i in e.get("indices", []):
        con.execute(i["createSql"].replace("${TABLE_NAME}", e["tableName"]))
# Schema 12 added rides.trackThinned (NOT NULL, no default in Room's table).
THIN = ",trackThinned" if db["version"] >= 12 else ""
THIN_V = ",0" if db["version"] >= 12 else ""
con.execute("PRAGMA journal_mode=WAL")
IST = dt.timezone(dt.timedelta(hours=5, minutes=30))
start = dt.datetime(2026, 12, 21, tzinfo=IST) - dt.timedelta(days=int(365*years))
day = start
odo = 1200
HOME = (12.74, 77.83)  # Hosur area
rides = tracks = tels = 0
def ride(t0, minutes, kind):
    global odo, rides, tracks, tels
    secs = int(minutes*60)
    lat, lng = HOME[0]+random.uniform(-.05,.05), HOME[1]+random.uniform(-.05,.05)
    brg = random.uniform(0, 360); alt = 880.0
    pts = []; dist = 0.0; moving = 0; vmax = 0
    for s in range(secs):
        v = max(0.0, min(33.0, random.gauss(14 if kind=='commute' else 20, 6)))
        if random.random() < 0.05: v = 0.0
        brg += random.gauss(0, 4)
        dlat = v*math.cos(math.radians(brg))/111111; dlng = v*math.sin(math.radians(brg))/(111111*math.cos(math.radians(lat)))
        lat += dlat; lng += dlng; dist += v; alt += random.gauss(0, .4)
        if v > 1: moving += 1
        vmax = max(vmax, int(v*3.6))
        pts.append((t0+s*1000, lat, lng, alt, brg % 360, v, random.uniform(3, 12)))
    km = dist/1000
    o0 = odo; odo += int(round(km)) or 0
    cur = con.execute("INSERT INTO rides(startTs,endTs,odoStartKm,odoEndKm,gpsDistanceM,movingSec,idleSec,maxSpeedKmh,avgMovingSpeedKmh,fuelBarsStart,fuelBarsEnd,isDemo,gpsOnly,rideState,startPlace,endPlace,climbM"+THIN+") VALUES(?,?,?,?,?,?,?,?,?,?,?,0,0,'FINISHED','Hosur','Bengaluru',?"+THIN_V+")",
        (t0, t0+secs*1000, o0, odo, dist, moving, secs-moving, vmax, km/(max(moving,1)/3600), 6, 5, 120.0))
    rid = cur.lastrowid
    con.executemany("INSERT INTO track_points(rideId,ts,lat,lng,altitudeM,bearingDeg,speedMps,accuracyM) VALUES(?,?,?,?,?,?,?,?)", [(rid,)+p for p in pts])
    tel = [(rid, t0+s*1000, int(pts[s][5]*3.6), o0+int(s*km/secs), 12.3, 45.6, 5, 32.1) for s in range(0, secs, 5)]
    con.executemany("INSERT INTO telemetry_samples(rideId,ts,speedKmh,odometerKm,tripAKm,tripBKm,fuelBars,fuelEconKml) VALUES(?,?,?,?,?,?,?,?)", tel)
    con.execute("INSERT INTO ride_segments(rideId,startTs,endTs,odoStartKm,odoEndKm) VALUES(?,?,?,?,?)", (rid,t0,t0+secs*1000,o0,odo))
    rides += 1; tracks += len(pts); tels += len(tel)
end = dt.datetime(2026, 12, 21, tzinfo=IST)
t = time.time(); lastfill = odo
while day < end:
    ms = lambda h, m: int((day.replace(hour=h, minute=m)).timestamp()*1000)
    wd = day.weekday()
    if wd < 5 and random.random() < 0.9:
        ride(ms(8, random.randint(30,59)), random.gauss(30,6), 'commute')
        ride(ms(18, random.randint(0,40)), random.gauss(32,7), 'commute')
    elif wd == 6 and random.random() < 0.8:
        ride(ms(6, random.randint(0,40)), random.gauss(150,40), 'weekend')
    if day.day == 15 and random.random() < 0.8:
        ride(ms(5, 30), random.gauss(360, 60), 'trip')
    if odo - lastfill > 280:
        con.execute("INSERT INTO fuel_events(ts,rideId,odometerKm,barsBefore,barsAfter,type,source,litres,cost,isFullTank,outlierConfirmed,timeSet) VALUES(?,NULL,?,1,6,'REFUEL','RIDER',9.5,1020,1,0,1)", (ms(19,30), odo))
        lastfill = odo
    day += dt.timedelta(days=1)
# daily rollups
con.execute("INSERT INTO daily_rollups SELECT date(startTs/1000,'unixepoch','+330 minutes'), SUM((odoEndKm-odoStartKm)*1.0), COUNT(*), SUM(movingSec), MAX(maxSpeedKmh), 0 FROM rides GROUP BY 1")
con.commit()
print(f"years={years} rides={rides} track_points={tracks} telemetry={tels} km={odo-1200} seed_s={time.time()-t:.0f}")
