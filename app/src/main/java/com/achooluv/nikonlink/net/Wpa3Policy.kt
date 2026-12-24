package com.achooluv.nikonlink.net

/** Chooses the WPA security method without losing Android 10's WPA3 support. */
internal object Wpa3Policy {
    /** WifiNetworkSpecifier.setWpa3Passphrase() is available from Android 10 (API 29). */
    const val MIN_SDK = 29

    /**
     * true: scan shows SAE for this SSID; false: scan shows it without SAE;
     * null: scan results are unavailable or the SSID was not in the scan, so the
     * caller should try both passphrase types.
     */
    fun preference(sdk: Int, capabilities: List<String>?): Boolean? {
        if (sdk < MIN_SDK || capabilities.isNullOrEmpty()) return null
        return capabilities.any { it.contains("SAE", ignoreCase = true) }
    }
}
