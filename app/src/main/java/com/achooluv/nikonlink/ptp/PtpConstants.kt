package com.achooluv.nikonlink.ptp

/**
 * PTP / PTP-IP wire constants used by NikonLink.
 *
 * Reference: ISO 15740 (PTP) and the PTP-IP transport spec, plus the Nikon
 * vendor operations documented in the open-source AeroShutter project (MIT).
 */
object Ptp {
    const val PORT = 15740

    // ---- PTP/IP packet types -------------------------------------------------
    const val PKT_INIT_COMMAND_REQUEST = 1
    const val PKT_INIT_COMMAND_ACK = 2
    const val PKT_INIT_EVENT_REQUEST = 3
    const val PKT_INIT_EVENT_ACK = 4
    const val PKT_INIT_FAIL = 5
    const val PKT_OPERATION_REQUEST = 6
    const val PKT_OPERATION_RESPONSE = 7
    const val PKT_EVENT = 8
    const val PKT_START_DATA = 9
    const val PKT_DATA = 10
    const val PKT_END_DATA = 12
    const val PKT_PROBE_REQUEST = 13
    const val PKT_PROBE_RESPONSE = 14

    const val HEADER_SIZE = 8

    // ---- Operation codes -----------------------------------------------------
    const val OP_GET_DEVICE_INFO = 0x1001
    const val OP_OPEN_SESSION = 0x1002
    const val OP_CLOSE_SESSION = 0x1003
    const val OP_GET_STORAGE_IDS = 0x1004
    const val OP_GET_STORAGE_INFO = 0x1005
    const val OP_GET_OBJECT_HANDLES = 0x1007
    const val OP_GET_OBJECT_INFO = 0x1008
    const val OP_GET_OBJECT = 0x1009
    const val OP_GET_THUMB = 0x100A
    const val OP_DELETE_OBJECT = 0x100B
    const val OP_GET_DEVICE_PROP_DESC = 0x1014
    const val OP_GET_DEVICE_PROP_VALUE = 0x1015
    const val OP_SET_DEVICE_PROP_VALUE = 0x1016
    const val OP_GET_PARTIAL_OBJECT = 0x101B

    /** Nikon vendor op: larger (~640px) JPEG preview. Optional per body. */
    const val OP_NIKON_GET_LARGE_THUMB = 0x90C4

    /** Nikon vendor op: lock/unlock the "send to smart device" queue. */
    const val OP_NIKON_SET_TRANSFER_LIST_LOCK = 0x9407

    /** Nikon vendor op: read the "send to smart device" handle list. */
    const val OP_NIKON_GET_TRANSFER_LIST = 0x9408

    /**
     * Nikon vendor op: enter (param 9) or leave (param 13) the SnapBridge-style
     * smart-device pairing mode. While in this mode the camera asks the user to
     * confirm the new device.
     */
    const val OP_NIKON_PAIRING_MODE = 0x9439

    /** Nikon vendor op: returns the one-time pairing code shown to the device. */
    const val OP_NIKON_GET_PAIRING_CODE = 0x952B

    /** Nikon vendor op: finish pairing (param 0x2001 accept, 0x2002 reject). */
    const val OP_NIKON_COMPLETE_PAIRING = 0x935A

    /**
     * Nikon vendor op: release the shutter. Params are (release mode, destination);
     * keep the AF flag at NIKON_CAPTURE_NO_AF for a plain shot.
     */
    const val OP_NIKON_CAPTURE_RELEASE = 0x9207

    /** Nikon vendor op: start live view on the body (0x9201). */
    const val OP_NIKON_START_LIVE_VIEW = 0x9201

    /** Nikon vendor op: hand live view to the host (0x90C2, param 0 body / 1 host). */
    const val OP_NIKON_CHANGE_CAMERA_MODE = 0x90C2

    /** Nikon vendor op: stop live view (0x9202). */
    const val OP_NIKON_END_LIVE_VIEW = 0x9202

    /** Nikon vendor op: cancel an in-flight AF drive (0x9206). */
    const val OP_NIKON_AF_DRIVE_CANCEL = 0x9206

    /**
     * Nikon vendor op: DeviceReady for InitiateCaptureRecInMedia (0x90C8). SnapBridge
     * always sends this before 0x9207; without it the body accepts the release but
     * does not actually expose.
     */
    const val OP_NIKON_DEVICE_READY_CAPTURE = 0x90C8

    /** Nikon vendor op: capture straight to SDRAM, one param (0xFFFFFFFF = no AF). */
    const val OP_NIKON_CAPTURE_TO_SDRAM = 0x90C0

    /** Nikon vendor op: storage IDs including the SDRAM slot that holds remote shots. */
    const val OP_NIKON_GET_VENDOR_STORAGE_IDS = 0x9209

    /** Nikon vendor op: GetLiveViewImage (0x9203) — legacy frame getter. */
    const val OP_NIKON_GET_LIVE_VIEW_IMAGE = 0x9203

    /** Nikon vendor op: GetLiveViewImageEx (0x9428) — Z bodies' frame getter. */
    /** Nikon AF drive (AF-ON): no params, no data. */
    const val OP_NIKON_AF_DRIVE = 0x90C1

    /** Nikon ChangeAfArea: two params, live-view x/y. */
    const val OP_NIKON_CHANGE_AF_AREA = 0x9205

    const val OP_NIKON_GET_LIVE_VIEW_IMAGE_EX = 0x9428

    /** Nikon vendor op: ChangeApplicationMode (0x9435); Z bodies need mode 1 for remote writes. */
    const val OP_NIKON_CHANGE_APPLICATION_MODE = 0x9435


    /** Nikon vendor op: ClearEvent (0x9461) — drop stale events after a reconnect. */
    const val OP_NIKON_CLEAR_EVENT = 0x9461

    /** LiveViewImageSize (0xD1AC): 1=QVGA, 2=VGA, 3=XGA. */
    const val PROP_LIVE_VIEW_IMAGE_SIZE = 0xD1AC

    /** LiveViewImageCompression (0xD1BC): 0=Basic…5=Fine quality priority. */
    const val PROP_LIVE_VIEW_IMAGE_COMPRESSION = 0xD1BC

    /** CameraLiveViewStatus (0xD1B8). */
    const val PROP_CAMERA_LIVE_VIEW_STATUS = 0xD1B8

    /** LiveViewImageStatus (0xD1BB). */
    const val PROP_LIVE_VIEW_IMAGE_STATUS = 0xD1BB

    /** LiveViewSelector (0xD1A6): 0=still image, 1=video. */
    const val PROP_LIVE_VIEW_SELECTOR = 0xD1A6
    /** Nikon vendor op: pull one queued event (0x90C7). Modern bodies use this. */
    const val OP_NIKON_GET_EVENT = 0x90C7
    /** Nikon vendor op: delete an SDRAM image (0x0 clears all) to free the buffer. */
    const val OP_NIKON_DELETE_SDRAM_IMAGE = 0x90C3

    // ---- 0x9207 parameters (see libgphoto2 ptp.h) ---------------------------
    /** No autofocus before the release. */
    const val NIKON_CAPTURE_NO_AF = -1
    /** Run autofocus, then release. */

    // ---- Capture release parameters (op 0x9207) ------------------------------
    const val NIKON_RELEASE_TO_CARD = 0
    const val NIKON_RELEASE_TO_SDRAM = 1

    // ---- Response codes ------------------------------------------------------
    const val RESP_OK = 0x2001
    const val RESP_GENERAL_ERROR = 0x2002
    const val RESP_SESSION_NOT_OPEN = 0x2003
    const val RESP_OPERATION_NOT_SUPPORTED = 0x2005
    const val RESP_INCOMPLETE_TRANSFER = 0x2007
    const val RESP_INVALID_STORAGE_ID = 0x2008
    const val RESP_INVALID_OBJECT_HANDLE = 0x2009
    const val RESP_ACCESS_DENIED = 0x200F
    const val RESP_DEVICE_BUSY = 0x2019
    const val RESP_INVALID_PARAMETER = 0x201D
    const val RESP_SESSION_ALREADY_OPEN = 0x201E

    // ---- Events --------------------------------------------------------------
    const val EVENT_OBJECT_ADDED = 0x4002

    /**
     * Nikon event fired when a remote capture lands in SDRAM. The new object handle
     * is in the event parameters and is NOT listed by GetObjectHandles.
     */
    const val EVENT_OBJECT_ADDED_IN_SDRAM = 0xC101

    // ---- Object formats ------------------------------------------------------
    const val FORMAT_ASSOCIATION = 0x3001
    const val FORMAT_UNDEFINED = 0x3000
    const val FORMAT_NEF = 0xB101
    const val FORMAT_JPEG = 0x3801
    const val FORMAT_MOV = 0x300D

    // ---- Device properties ---------------------------------------------------
    const val PROP_BATTERY_LEVEL = 0x5001

    // ---- Storage selectors ---------------------------------------------------
    const val ALL_FORMATS = 0
    const val ALL_HANDLES = 0
}

/** Thrown when the camera answers a request with a non-OK PTP response code. */
class PtpException(
    val operation: Int,
    val code: Int,
    message: String = "PTP ${opName(operation)} failed: ${responseName(code)}",
) : java.io.IOException(message)

/** Thrown when the PTP/IP link itself fails (socket closed, framing error...). */
class PtpLinkException(message: String, cause: Throwable? = null) : java.io.IOException(message, cause)

internal fun opName(op: Int): String = "0x%04X".format(op)

internal fun responseName(code: Int): String = when (code) {
    Ptp.RESP_OK -> "OK"
    Ptp.RESP_GENERAL_ERROR -> "GeneralError"
    Ptp.RESP_SESSION_NOT_OPEN -> "SessionNotOpen"
    Ptp.RESP_OPERATION_NOT_SUPPORTED -> "OperationNotSupported"
    Ptp.RESP_INCOMPLETE_TRANSFER -> "IncompleteTransfer"
    Ptp.RESP_INVALID_STORAGE_ID -> "InvalidStorageID"
    Ptp.RESP_INVALID_OBJECT_HANDLE -> "InvalidObjectHandle"
    Ptp.RESP_ACCESS_DENIED -> "AccessDenied"
    Ptp.RESP_DEVICE_BUSY -> "DeviceBusy"
    Ptp.RESP_INVALID_PARAMETER -> "InvalidParameter"
    Ptp.RESP_SESSION_ALREADY_OPEN -> "SessionAlreadyOpen"
    else -> "ResponseCode(0x%04X)".format(code)
}
