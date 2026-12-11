package com.akasend.app.protocol

/**
 * Hard limits of AKAsend wire protocol v1. Every value read from the network is checked
 * against these bounds before any buffer is allocated or any file is written.
 */
object Limits {
    const val PROTOCOL_VERSION: Int = 1

    /** Largest DATA payload a sender may emit. */
    const val MAX_CHUNK: Int = 64 * 1024

    /** Chunk size the sender actually uses. */
    const val SEND_CHUNK: Int = 32 * 1024

    /** Largest control frame (anything that is not DATA or OFFER). */
    const val MAX_CONTROL_FRAME: Int = 4 * 1024

    /** Largest OFFER frame. 1000 files x (255 name + 127 mime + 12 bytes) fits comfortably. */
    const val MAX_OFFER_FRAME: Int = 512 * 1024

    const val MAX_FILES: Int = 1000
    const val MAX_NAME_BYTES: Int = 255
    const val MAX_MIME_BYTES: Int = 127
    const val MAX_DEVICE_NAME_BYTES: Int = 64

    /** 1 TiB per file. A sender may also declare the size as unknown (-1). */
    const val MAX_FILE_SIZE: Long = 1L shl 40

    /** 4 TiB per batch (sum of known sizes). Actual acceptance is further bounded by free space. */
    const val MAX_BATCH_SIZE: Long = 4L shl 40

    const val TOKEN_BYTES: Int = 24
    const val DIGEST_BYTES: Int = 32
    const val FINGERPRINT_BYTES: Int = 32

    const val UNKNOWN_SIZE: Long = -1L
}
