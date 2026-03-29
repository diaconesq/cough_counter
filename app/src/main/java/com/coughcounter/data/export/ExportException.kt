package com.coughcounter.data.export

/**
 * Thrown by [ExportManager] when a labeled-data ZIP export cannot be completed.
 *
 * Possible causes:
 * - No labeled events exist in the repository.
 * - ZIP construction fails (I/O error, staging directory unavailable).
 * - MediaStore insert or stream write fails.
 */
class ExportException(message: String) : Exception(message)
