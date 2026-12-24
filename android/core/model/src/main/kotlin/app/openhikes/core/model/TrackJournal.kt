package app.openhikes.core.model

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Real-time stationary detection matching OpenHikes AutoPauseWatch.
 */
class AutoPauseWatch(
    private val speedThresholdMps: Float = 0.4f,
    private val stationaryWindowSeconds: Double = 15.0
) {
    enum class State {
        RECORDING,
        PAUSED
    }

    private var currentState: State = State.RECORDING
    private var stationaryStartTimestamp: Double? = null

    val state: State get() = currentState

    /**
     * Evaluates a new GPS fix and determines whether to transition between RECORDING and PAUSED.
     * Returns true if a state transition occurred.
     */
    fun evaluate(fix: RouteCoordinate): Boolean {
        val speed = fix.speedMps ?: 0.0f
        val ts = fix.timestampSeconds ?: return false

        if (currentState == State.RECORDING) {
            if (speed < speedThresholdMps) {
                if (stationaryStartTimestamp == null) {
                    stationaryStartTimestamp = ts
                } else if (ts - stationaryStartTimestamp!! >= stationaryWindowSeconds) {
                    currentState = State.PAUSED
                    return true
                }
            } else {
                stationaryStartTimestamp = null
            }
        } else if (currentState == State.PAUSED) {
            if (speed >= speedThresholdMps) {
                currentState = State.RECORDING
                stationaryStartTimestamp = null
                return true
            }
        }
        return false
    }

    /**
     * Resets internal state to active recording.
     */
    fun reset() {
        currentState = State.RECORDING
        stationaryStartTimestamp = null
    }
}

/**
 * Append-only binary journal for zero-loss live GPS tracking.
 */
class TrackJournal(private val journalFile: File) {

    companion object {
        private const val MAGIC: Int = 0x4F484A52 // 'OHJR'
        private const val VERSION: Short = 1
        private const val HEADER_SIZE = 6L

        const val TYPE_GPS_FIX: Byte = 0x01
        const val TYPE_PAUSE: Byte = 0x02
        const val TYPE_RESUME: Byte = 0x03
    }

    init {
        // A file shorter than the header holds no record (the header is written first), so a
        // missing, empty or truncated-header file all start a fresh journal. Without this an
        // empty file would receive records at offset 0 and read back as corrupt.
        if (!journalFile.exists() || journalFile.length() < HEADER_SIZE) {
            journalFile.parentFile?.mkdirs()
            RandomAccessFile(journalFile, "rw").use { raf ->
                raf.setLength(0)
                val buffer = ByteBuffer.allocate(HEADER_SIZE.toInt()).order(ByteOrder.LITTLE_ENDIAN)
                buffer.putInt(MAGIC)
                buffer.putShort(VERSION)
                raf.write(buffer.array())
            }
        }
    }

    @Synchronized
    fun appendFix(coord: RouteCoordinate) {
        RandomAccessFile(journalFile, "rw").use { raf ->
            raf.seek(raf.length())
            val buffer = ByteBuffer.allocate(33).order(ByteOrder.LITTLE_ENDIAN)
            buffer.put(if (coord.isPauseBoundary) TYPE_PAUSE else TYPE_GPS_FIX)
            buffer.putDouble(coord.timestampSeconds ?: (System.currentTimeMillis() / 1000.0))
            buffer.putDouble(coord.latitude)
            buffer.putDouble(coord.longitude)
            buffer.putFloat((coord.altitudeMeters ?: 0.0).toFloat())
            buffer.putFloat(coord.speedMps ?: 0.0f)
            raf.write(buffer.array())
        }
    }

    @Synchronized
    fun readAll(): List<RouteCoordinate> {
        if (!journalFile.exists() || journalFile.length() < 6) return emptyList()

        val coordinates = mutableListOf<RouteCoordinate>()
        RandomAccessFile(journalFile, "r").use { raf ->
            val header = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN)
            raf.readFully(header.array())
            val magic = header.getInt()
            val version = header.getShort()

            if (magic != MAGIC || version != VERSION) return emptyList()

            val record = ByteBuffer.allocate(33).order(ByteOrder.LITTLE_ENDIAN)
            while (raf.filePointer + 33 <= raf.length()) {
                record.clear()
                raf.readFully(record.array())
                val type = record.get()
                val ts = record.getDouble()
                val lat = record.getDouble()
                val lon = record.getDouble()
                val alt = record.getFloat().toDouble()
                val speed = record.getFloat()

                coordinates.add(
                    RouteCoordinate(
                        latitude = lat,
                        longitude = lon,
                        altitudeMeters = alt,
                        timestampSeconds = ts,
                        speedMps = speed,
                        isPauseBoundary = (type == TYPE_PAUSE)
                    )
                )
            }
        }
        return coordinates
    }
}
