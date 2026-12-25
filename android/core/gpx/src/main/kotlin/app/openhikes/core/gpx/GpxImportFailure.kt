package app.openhikes.core.gpx

/**
 * Why a file did not become a hike. The first four mirror the Swift `GPXImport.ImportFailure`
 * (and the Rust `GpxError`); the rest are what Android adds around the parser. Copy uses American
 * spelling and the typographic apostrophe, as the Swift copy does.
 */
enum class GpxImportFailure(val message: String, val recovery: String) {
    /** Parsed, but nothing carried a coordinate this app can project (an HTML page lands here too). */
    NO_USABLE_POINTS(
        "No track points were found in this file.",
        "It may not be a GPX file, or its points are missing coordinates or out of range.",
    ),

    /** Past the byte, point or track limit. */
    TOO_LARGE(
        "This GPX file is too large to import.",
        "Try a smaller file, or one with fewer tracks.",
    ),

    /** One usable point only: no length, nothing to draw. */
    TOO_SHORT(
        "This GPX file has only one track point.",
        "A hike needs at least two points to have a route.",
    ),

    /** Empty, not UTF-8, not well-formed, unsafe XML, or the provider could not deliver it. */
    UNREADABLE(
        "This file couldn’t be read.",
        "Check that it’s a .gpx file and isn’t damaged.",
    ),

    /** The system no longer lets this app read the document (revoked or never granted). */
    ACCESS_DENIED(
        "OpenHikes isn’t allowed to read this file.",
        "Pick the file again, or share it to OpenHikes again.",
    ),

    /** The Rust library could not be loaded, so there is no parser. Nothing else stands in for it. */
    ENGINE_UNAVAILABLE(
        "The GPX reader isn’t available on this device.",
        "Restart OpenHikes. If this keeps happening, reinstall the app.",
    ),

    /** The parser answered with something that is not a valid route (never expected). */
    INVALID_DATA(
        "This file contains data OpenHikes can’t use.",
        "Check that the file isn’t damaged and try again.",
    ),

    /** The route was read and the database refused it. Nothing was kept. */
    NOT_SAVED(
        "This hike couldn’t be saved.",
        "The file wasn’t changed. Check that the device has storage available, then import it again.",
    ),
}

/**
 * A typed import failure. [cause] is kept for diagnosis, but [message] never carries file contents
 * or paths, so it is safe to log.
 */
class GpxImportException(
    val failure: GpxImportFailure,
    cause: Throwable? = null,
) : Exception(failure.name, cause)
