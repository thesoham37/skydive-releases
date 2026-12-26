package com.soham.skydive.storage

import android.content.Context
import android.os.StatFs
import com.soham.skydive.security.PathSafetyValidator
import com.soham.skydive.security.ValidationResult
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Controlled app-private model storage root with strict canonical path enforcement.
 * All persisted model file paths are stored relative to [rootDir] and validated before
 * reading, writing, moving, or deleting.
 */
class ModelRootStorage(
    val rootDir: File,
) {
    constructor(context: Context) : this(File(context.filesDir, ROOT_DIR_NAME))

    init {
        ensureDirectory(rootDir)
    }

    private val canonicalRoot: File
        get() = rootDir.canonicalFile

    fun stagingRootDir(): File {
        val dir = File(rootDir, STAGING_DIR_NAME)
        ensureDirectory(dir)
        return dir
    }

    fun stagingJobDir(jobId: String): File {
        val safeId = PathSafetyValidator.validateModelKey(jobId)
        require(safeId is ValidationResult.Valid) { "Invalid staging jobId: ${(safeId as ValidationResult.Invalid).reason}" }
        val dir = File(stagingRootDir(), jobId)
        verifyInsideRoot(dir)
        ensureDirectory(dir)
        return dir
    }

    fun modelDir(modelKey: String): File {
        val check = PathSafetyValidator.validateModelKey(modelKey)
        require(check is ValidationResult.Valid) { "Invalid modelKey: ${(check as ValidationResult.Invalid).reason}" }
        val dir = File(File(rootDir, INSTALLED_DIR_NAME), modelKey)
        verifyInsideRoot(dir)
        return dir
    }

    /**
     * Resolves a relative path safely inside [rootDir].
     * Rejects `..`, absolute paths, null bytes, backslashes, invalid filenames,
     * and symlinks escaping the canonical model root.
     */
    @Throws(SecurityException::class, IllegalArgumentException::class)
    fun resolveSafeRelativePath(
        relativePath: String,
        requireAllowedModelExtension: Boolean = false,
    ): File {
        val validation = PathSafetyValidator.validateRelativePath(
            relativePath = relativePath,
            requireAllowedModelExtension = requireAllowedModelExtension,
        )
        if (validation is ValidationResult.Invalid) {
            throw SecurityException("Rejected unsafe relative path: ${validation.reason}")
        }

        val candidate = File(rootDir, relativePath)
        verifyInsideRoot(candidate)
        return candidate
    }

    fun verifyInsideRoot(target: File) {
        val rootCanonicalPath = canonicalRoot.path
        val targetCanonical = target.canonicalFile
        val rootPrefix = if (rootCanonicalPath.endsWith(File.separator)) {
            rootCanonicalPath
        } else {
            rootCanonicalPath + File.separator
        }

        val isExactRoot = targetCanonical.path == rootCanonicalPath
        val isDescendant = targetCanonical.path.startsWith(rootPrefix)
        if (!isExactRoot && !isDescendant) {
            throw SecurityException("Path escapes controlled model root directory")
        }

        // Extra check for symbolic link components pointing outside root
        var cursor: File? = target
        while (cursor != null && cursor.path != rootDir.path) {
            if (Files.isSymbolicLink(cursor.toPath())) {
                val realTarget = cursor.canonicalFile
                if (realTarget.path != rootCanonicalPath && !realTarget.path.startsWith(rootPrefix)) {
                    throw SecurityException("Symlink escapes controlled model root directory")
                }
            }
            cursor = cursor.parentFile
        }
    }

    fun atomicMoveFromStaging(stagingFile: File, relativeDestPath: String): File {
        verifyInsideRoot(stagingFile)
        val dest = resolveSafeRelativePath(relativeDestPath, requireAllowedModelExtension = true)
        val parent = dest.parentFile ?: throw IOException("Destination has no parent directory")
        ensureDirectory(parent)
        verifyInsideRoot(parent)

        try {
            Files.move(
                stagingFile.toPath(),
                dest.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: IOException) {
            Files.move(
                stagingFile.toPath(),
                dest.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
        return dest
    }

    fun deleteSafely(relativePath: String): Boolean {
        val target = resolveSafeRelativePath(relativePath)
        return if (target.exists()) target.deleteRecursively() else false
    }

    fun getFreeSpaceBytes(): Long {
        return try {
            ensureDirectory(rootDir)
            StatFs(rootDir.absolutePath).availableBytes
        } catch (_: RuntimeException) {
            rootDir.usableSpace
        }
    }

    fun hasEnoughSpace(requiredBytes: Long, safetyReserveBytes: Long = DEFAULT_SAFETY_RESERVE_BYTES): Boolean {
        if (requiredBytes < 0L) return false
        val free = getFreeSpaceBytes()
        return free >= requiredBytes + safetyReserveBytes
    }

    fun clearStagingDirectory(): Boolean {
        val dir = File(rootDir, STAGING_DIR_NAME)
        if (!dir.exists()) return true
        verifyInsideRoot(dir)
        val deleted = dir.deleteRecursively()
        ensureDirectory(dir)
        return deleted
    }

    private fun ensureDirectory(dir: File) {
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("Unable to create controlled storage directory: ${dir.name}")
        }
    }

    companion object {
        const val ROOT_DIR_NAME = "models"
        const val STAGING_DIR_NAME = "staging"
        const val INSTALLED_DIR_NAME = "installed"
        const val DEFAULT_SAFETY_RESERVE_BYTES = 256L * 1024L * 1024L
    }
}
