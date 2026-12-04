package app.gripbridge.sessions

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.UUID
import java.util.concurrent.Executors

internal data class Ride(val id: String, val started: Long, val ended: Long?, val interrupted: Boolean)
internal data class RideFix(val time: Long, val latitude: Double, val longitude: Double, val elevation: Double?,
    val speed: Float?, val accuracy: Float?, val segment: Int)
internal data class RideTrack(val ride: Ride, val fixes: List<RideFix>, val markers: List<Long>)

internal class RideStore private constructor(context: Context) :
    SQLiteOpenHelper(context, "rides.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE rides (id TEXT PRIMARY KEY, started INTEGER NOT NULL, ended INTEGER, interrupted INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE fixes (seq INTEGER PRIMARY KEY, ride TEXT NOT NULL, time INTEGER NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL, elevation REAL, speed REAL, accuracy REAL, segment INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX fixes_ride ON fixes(ride, seq)")
        db.execSQL("CREATE TABLE markers (seq INTEGER PRIMARY KEY, ride TEXT NOT NULL, time INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX markers_ride ON markers(ride, seq)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
        error("Unsupported ride database upgrade")

    fun recover() {
        writableDatabase.execSQL(
            """UPDATE rides SET interrupted=1, ended=max(started,
                coalesce((SELECT max(time) FROM fixes WHERE ride=rides.id), started),
                coalesce((SELECT max(time) FROM markers WHERE ride=rides.id), started))
                WHERE ended IS NULL"""
        )
    }

    fun begin(now: Long): Ride {
        val ride = Ride(UUID.randomUUID().toString(), now, null, false)
        writableDatabase.insertOrThrow("rides", null, ContentValues().apply {
            put("id", ride.id)
            put("started", now)
        })
        return ride
    }

    fun finish(ride: Ride, now: Long, interrupted: Boolean) {
        writableDatabase.update("rides", ContentValues().apply {
            put("ended", maxOf(now, ride.started))
            put("interrupted", interrupted)
        }, "id=? AND ended IS NULL", arrayOf(ride.id))
    }

    fun addFix(ride: Ride, fix: RideFix) {
        writableDatabase.insertOrThrow("fixes", null, ContentValues().apply {
            put("ride", ride.id)
            put("time", fix.time)
            put("lat", fix.latitude)
            put("lon", fix.longitude)
            put("elevation", fix.elevation)
            put("speed", fix.speed)
            put("accuracy", fix.accuracy)
            put("segment", fix.segment)
        })
    }

    fun addMarker(ride: Ride, time: Long) {
        writableDatabase.insertOrThrow("markers", null, ContentValues().apply {
            put("ride", ride.id)
            put("time", time)
        })
    }

    fun finished(): List<Ride> = readableDatabase.rawQuery(
        "SELECT id, started, ended, interrupted FROM rides WHERE ended IS NOT NULL ORDER BY started DESC", null
    ).use { cursor ->
        buildList { while (cursor.moveToNext()) add(Ride(cursor.getString(0), cursor.getLong(1), cursor.getLong(2), cursor.getInt(3) != 0)) }
    }

    fun track(ride: Ride): RideTrack {
        check(ride.ended != null)
        val fixes = readableDatabase.rawQuery(
            "SELECT time, lat, lon, elevation, speed, accuracy, segment FROM fixes WHERE ride=? ORDER BY seq", arrayOf(ride.id)
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(RideFix(cursor.getLong(0), cursor.getDouble(1), cursor.getDouble(2),
                    if (cursor.isNull(3)) null else cursor.getDouble(3),
                    if (cursor.isNull(4)) null else cursor.getFloat(4),
                    if (cursor.isNull(5)) null else cursor.getFloat(5), cursor.getInt(6)))
            }
        }
        val markers = readableDatabase.rawQuery("SELECT time FROM markers WHERE ride=? ORDER BY time, seq", arrayOf(ride.id)).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) }
        }
        return RideTrack(ride, fixes, markers)
    }

    companion object {
        val worker = Executors.newSingleThreadExecutor()
        private var instance: RideStore? = null

        @Synchronized fun get(context: Context): RideStore = instance ?: RideStore(context.applicationContext)
            .also { it.recover(); instance = it }
    }
}
