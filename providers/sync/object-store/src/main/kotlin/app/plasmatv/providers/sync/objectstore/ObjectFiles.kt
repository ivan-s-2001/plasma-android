package app.plasmatv.providers.sync.objectstore

import java.util.UUID

/**
 * File names of a path-addressed storage. A repeated name would replace an object, so every file gets a UUID of
 * its own. A user can put anything into the app folder: only files named this way are objects.
 */
object ObjectFiles {
    const val SUFFIX = ".json"
    private val PATTERN = Regex("[a-zA-Z0-9_-]{1,100}_[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.json")
    fun create(name: String) = "${name}_${UUID.randomUUID()}$SUFFIX"
    fun isObject(fileName: String) = fileName.matches(PATTERN)
    fun logicalName(fileName: String) = if (isObject(fileName))
        fileName.removeSuffix(SUFFIX).substringBeforeLast('_') else fileName
}
