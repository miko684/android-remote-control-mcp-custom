package com.danielealbano.androidremotecontrolmcp.mcp.tools

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import com.danielealbano.androidremotecontrolmcp.data.model.BuiltinStorageLocation
import com.danielealbano.androidremotecontrolmcp.mcp.McpToolException
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Waits for new image rows in a built-in MediaStore location.
 *
 * The tool takes a snapshot of visible image IDs before registering a
 * ContentObserver. On each change it re-queries MediaStore after a short
 * debounce and returns only IDs that were not in the initial snapshot.
 * This makes a single call usable as a completion signal after a browser
 * download, without repeatedly opening the same image URL or saving it again.
 */
class WaitForNewImagesHandler(
    private val context: Context,
) {
    suspend fun execute(arguments: kotlinx.serialization.json.JsonObject?): CallToolResult {
        val locationId = McpToolUtils.optionalString(arguments, "location_id", BuiltinStorageLocation.DOWNLOADS.locationId)
        val path = McpToolUtils.optionalString(arguments, "path", "")
        val timeoutSeconds =
            McpToolUtils.optionalInt(arguments, "timeout_seconds", DEFAULT_TIMEOUT_SECONDS)
                .coerceIn(MIN_TIMEOUT_SECONDS, MAX_TIMEOUT_SECONDS)
        val minNewFiles =
            McpToolUtils.optionalInt(arguments, "min_new_files", DEFAULT_MIN_NEW_FILES)
                .coerceIn(1, MAX_MIN_NEW_FILES)
        val expectedPreviousCount =
            arguments?.get("baseline_count")?.let { element ->
                element.toString().toIntOrNull()?.takeIf { it >= 0 }
            }

        val scope = resolveScope(locationId, path)
        val baseline = queryImages(scope)
        val baselineCount = expectedPreviousCount ?: baseline.size
        val detected =
            waitForNewImages(
                scope = scope,
                baselineIds = baseline.mapTo(HashSet()) { it.key },
                baselineCount = baselineCount,
                minNewFiles = minNewFiles,
                timeoutMillis = timeoutSeconds * MILLIS_PER_SECOND,
            )
        val current = detected ?: queryImages(scope)
        val newImages =
            current
                .asSequence()
                .filter { it.key !in baseline.mapTo(HashSet()) { image -> image.key } }
                .take(MAX_RETURNED_FILES)
                .toList()

        val timedOut = detected == null
        val result =
            buildJsonObject {
                put("detected", !timedOut)
                put("timed_out", timedOut)
                put("location_id", locationId)
                put("path", path)
                put("previous_count", baselineCount)
                put("current_count", current.size)
                put("new_count", newImages.size)
                put("min_new_files", minNewFiles)
                put("timeout_seconds", timeoutSeconds)
                put(
                    "files",
                    buildJsonArray {
                        newImages.forEach { image ->
                            add(
                                buildJsonObject {
                                    put("name", image.name)
                                    put("path", image.path)
                                    put("mime_type", image.mimeType)
                                    put("size", image.size)
                                    put("last_modified", image.lastModified)
                                    put("media_id", image.key)
                                },
                            )
                        }
                    },
                )
            }
        return McpToolUtils.untrustedTextResult(result.toString())
    }

    fun register(
        registrar: LoggedToolRegistrar,
        toolNamePrefix: String,
    ) {
        registrar.addTool(
            toolName = TOOL_NAME,
            name = "$toolNamePrefix$TOOL_NAME",
            description =
                "Waits for new image files in a built-in MediaStore location. " +
                    "It records the current image IDs, listens for MediaStore changes, " +
                    "debounces the event, and returns only newly created files. " +
                    "Use this as a completion signal after a browser download to avoid duplicate saves.",
            inputSchema =
                ToolSchema(
                    properties =
                        buildJsonObject {
                            putJsonObject("location_id") {
                                put("type", "string")
                                put(
                                    "description",
                                    "Built-in location: builtin:downloads, builtin:pictures, or builtin:dcim",
                                )
                                put("default", BuiltinStorageLocation.DOWNLOADS.locationId)
                            }
                            putJsonObject("path") {
                                put("type", "string")
                                put("description", "Optional relative subdirectory within the location")
                                put("default", "")
                            }
                            putJsonObject("baseline_count") {
                                put("type", "integer")
                                put(
                                    "description",
                                    "Optional count observed before starting the external action",
                                )
                            }
                            putJsonObject("timeout_seconds") {
                                put("type", "integer")
                                put("description", "How long to wait, from 1 to 300 seconds")
                                put("default", DEFAULT_TIMEOUT_SECONDS)
                            }
                            putJsonObject("min_new_files") {
                                put("type", "integer")
                                put("description", "Minimum number of new images required")
                                put("default", DEFAULT_MIN_NEW_FILES)
                            }
                        },
                    required = listOf(),
                ),
        ) { request -> execute(request.arguments) }
    }

    private suspend fun waitForNewImages(
        scope: ImageScope,
        baselineIds: Set<String>,
        baselineCount: Int,
        minNewFiles: Int,
        timeoutMillis: Long,
    ): List<ObservedImage>? {
        val resolver = context.contentResolver
        val changes = Channel<Unit>(capacity = Channel.CONFLATED)
        val observer =
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean, uri: Uri?) {
                    changes.trySend(Unit)
                }
            }

        scope.observedUris.forEach { uri -> resolver.registerContentObserver(uri, true, observer) }
        try {
            val afterRegistration = queryImages(scope)
            if (hasEnoughNewImages(afterRegistration, baselineIds, baselineCount, minNewFiles)) {
                return afterRegistration
            }

            return withTimeoutOrNull(timeoutMillis) {
                while (true) {
                    changes.receive()
                    // MediaStore may notify when a row is first inserted and again
                    // when the browser has finished writing the bytes.
                    delay(DEBOUNCE_MILLIS)
                    val current = queryImages(scope)
                    if (hasEnoughNewImages(current, baselineIds, baselineCount, minNewFiles)) {
                        return@withTimeoutOrNull current
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                null
            }
        } finally {
            resolver.unregisterContentObserver(observer)
            changes.close()
        }
    }

    private fun hasEnoughNewImages(
        current: List<ObservedImage>,
        baselineIds: Set<String>,
        baselineCount: Int,
        minNewFiles: Int,
    ): Boolean {
        val newCount = current.count { it.key !in baselineIds }
        return newCount >= minNewFiles && current.size >= baselineCount + minNewFiles
    }

    private suspend fun queryImages(scope: ImageScope): List<ObservedImage> =
        withContext(Dispatchers.IO) {
            val result = mutableListOf<ObservedImage>()
            for (collection in scope.collections) {
                val projection =
                    arrayOf(
                        MediaStore.MediaColumns._ID,
                        MediaStore.MediaColumns.DISPLAY_NAME,
                        MediaStore.MediaColumns.RELATIVE_PATH,
                        MediaStore.MediaColumns.SIZE,
                        MediaStore.MediaColumns.MIME_TYPE,
                        MediaStore.MediaColumns.DATE_MODIFIED,
                    )
                val selection =
                    "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? ESCAPE '\\'" +
                        " AND ${MediaStore.MediaColumns.MIME_TYPE} LIKE ?" +
                        " AND ${MediaStore.MediaColumns.IS_PENDING} = 0"
                val selectionArgs = arrayOf("${escapeLikePattern(scope.relativePath)}%", "image/%")
                try {
                    context.contentResolver
                        .query(collection.uri, projection, selection, selectionArgs, null)
                        ?.use { cursor ->
                            val idIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                            val nameIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                            val relativePathIndex =
                                cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
                            val sizeIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                            val mimeIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                            val modifiedIndex =
                                cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                            while (cursor.moveToNext()) {
                                val id = cursor.getLong(idIndex)
                                val name = cursor.getString(nameIndex) ?: continue
                                val relativePath = cursor.getString(relativePathIndex) ?: continue
                                val mimeType = cursor.getString(mimeIndex) ?: "image/*"
                                val key = "${collection.uri}/$id"
                                result +=
                                    ObservedImage(
                                        key = key,
                                        name = name,
                                        path = buildVirtualPath(scope.locationId, scope.relativePath, relativePath, name),
                                        mimeType = mimeType,
                                        size = cursor.getLong(sizeIndex),
                                        lastModified = cursor.getLong(modifiedIndex) * MILLIS_PER_SECOND,
                                    )
                            }
                        }
                } catch (e: SecurityException) {
                    throw McpToolException.PermissionDenied(
                        "MediaStore image access is not granted for '$collection'",
                    )
                }
            }
            result.distinctBy { it.key }.sortedWith(compareByDescending<ObservedImage> { it.lastModified }.thenBy { it.name })
        }

    private fun resolveScope(
        locationId: String,
        path: String,
    ): ImageScope {
        val builtin = BuiltinStorageLocation.fromLocationId(locationId)
            ?: throw McpToolException.InvalidParams(
                "location_id must be builtin:downloads, builtin:pictures, or builtin:dcim",
            )
        if (builtin !in SUPPORTED_LOCATIONS) {
            throw McpToolException.InvalidParams(
                "Image monitoring is supported only for builtin:downloads, builtin:pictures, or builtin:dcim",
            )
        }
        BuiltinStorageLocation.validatePath(path)
        val relativePath =
            if (path.isEmpty()) builtin.baseRelativePath
            else builtin.baseRelativePath + path.trim('/').split('/').joinToString("/") + "/"
        val collections = builtin.collections.filter { it.mimeTypePrefix == null || it.mimeTypePrefix == "image/" }
        return ImageScope(
            locationId = locationId,
            relativePath = relativePath,
            collections = collections,
            observedUris = collections.map { it.uri },
        )
    }

    private fun buildVirtualPath(
        locationId: String,
        requestedRelativePath: String,
        actualRelativePath: String,
        name: String,
    ): String {
        val relative = actualRelativePath.removePrefix(requestedRelativePath).trim('/')
        return if (relative.isEmpty()) "$locationId/$name" else "$locationId/$relative/$name"
    }

    private fun escapeLikePattern(value: String): String =
        value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    private data class ImageScope(
        val locationId: String,
        val relativePath: String,
        val collections: List<com.danielealbano.androidremotecontrolmcp.data.model.MediaCollection>,
        val observedUris: List<Uri>,
    )

    private data class ObservedImage(
        val key: String,
        val name: String,
        val path: String,
        val mimeType: String,
        val size: Long,
        val lastModified: Long,
    )

    companion object {
        const val TOOL_NAME = "wait_for_new_images"
        private const val DEFAULT_TIMEOUT_SECONDS = 30
        private const val MIN_TIMEOUT_SECONDS = 1
        private const val MAX_TIMEOUT_SECONDS = 300
        private const val DEFAULT_MIN_NEW_FILES = 1
        private const val MAX_MIN_NEW_FILES = 100
        private const val MAX_RETURNED_FILES = 100
        private const val DEBOUNCE_MILLIS = 300L
        private const val MILLIS_PER_SECOND = 1000L
        private val SUPPORTED_LOCATIONS =
            setOf(
                BuiltinStorageLocation.DOWNLOADS,
                BuiltinStorageLocation.PICTURES,
                BuiltinStorageLocation.DCIM,
            )
    }
}

fun registerMediaChangeTools(
    registrar: LoggedToolRegistrar,
    context: Context,
    toolNamePrefix: String,
    perms: com.danielealbano.androidremotecontrolmcp.data.model.ToolPermissionsConfig,
) {
    if (perms.isToolEnabled(WaitForNewImagesHandler.TOOL_NAME)) {
        WaitForNewImagesHandler(context).register(registrar, toolNamePrefix)
    }
}
