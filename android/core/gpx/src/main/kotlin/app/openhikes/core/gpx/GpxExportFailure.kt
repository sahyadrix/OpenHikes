package app.openhikes.core.gpx

/**
 * Why a hike did not become a file. Copy uses American spelling and the typographic apostrophe, as
 * [GpxImportFailure] does. Nothing here names a path, a coordinate or a file's contents.
 */
enum class GpxExportFailure(val message: String, val recovery: String) {
    /** The hike has no route points at all. */
    NO_POINTS(
        "This hike has no track points to export.",
        "A hike needs at least two points to be exported.",
    ),

    /** One point only: no length, nothing to draw (Swift disables the share at `pointCount <= 1`). */
    TOO_SHORT(
        "This hike has only one track point.",
        "A hike needs at least two points to be exported.",
    ),

    /** A coordinate, time or OpenStreetMap link is malformed. The data is never repaired or dropped. */
    INVALID_DATA(
        "This hike contains data that can’t be written to a GPX file.",
        "Nothing was exported. The hike itself wasn’t changed.",
    ),

    /** Past the point limit, or the file would be bigger than OpenHikes itself can import. */
    TOO_LARGE(
        "This hike is too large to export as one GPX file.",
        "Nothing was exported. The hike itself wasn’t changed.",
    ),

    /** The hike is no longer in the library. */
    NOT_FOUND(
        "This hike is no longer in your library.",
        "Refresh the library and try again.",
    ),

    /** The database could not deliver the hike. */
    READ_FAILED(
        "This hike couldn’t be read.",
        "Restart OpenHikes and try again.",
    ),

    /** The Rust library could not be loaded, so there is no writer. Nothing else stands in for it. */
    ENGINE_UNAVAILABLE(
        "The GPX writer isn’t available on this device.",
        "Restart OpenHikes. If this keeps happening, reinstall the app.",
    ),

    /** The writer refused the hike, or produced nothing usable. Also the answer to anything unexpected. */
    SERIALIZATION_FAILED(
        "This hike couldn’t be turned into a GPX file.",
        "Nothing was exported. Try again.",
    ),

    /** The system no longer lets this app write to the chosen destination. */
    ACCESS_DENIED(
        "OpenHikes isn’t allowed to write to that location.",
        "Choose another location and try again.",
    ),

    /** The destination failed while writing. A partial file may remain if it could not be removed. */
    WRITE_FAILED(
        "The file couldn’t be written.",
        "Check that there is enough storage and try another location.",
    ),

    /** The private staging file for a share could not be created or written. Nothing was shared. */
    SHARE_STAGING_FAILED(
        "The GPX file couldn’t be prepared for sharing.",
        "Check that there is enough storage and try again. Nothing was shared.",
    ),

    /**
     * Temporary sharing storage is at its fixed limit (50 files or 256 MiB) and nothing in it has
     * expired yet. Recent files are never deleted to make room.
     */
    SHARE_CACHE_FULL(
        "There are too many temporary GPX files to prepare another one.",
        "Wait for earlier shares to expire, or clear temporary GPX files in Privacy & Storage. Nothing was shared.",
    ),

    /** The device itself has too little free storage for the file, whatever OpenHikes' own limit says. */
    SHARE_DEVICE_STORAGE_LOW(
        "This device doesn’t have enough free storage to prepare the GPX file.",
        "Free up some space and try again. Nothing was shared.",
    ),
}

/**
 * A typed export failure. [cause] is kept for diagnosis, but [message] never carries coordinates or
 * file contents, so it is safe to log.
 */
class GpxExportException(
    val failure: GpxExportFailure,
    cause: Throwable? = null,
) : Exception(failure.name, cause)
