package com.danielealbano.androidremotecontrolmcp.data.model

/** Controls how the MCP server reads the Android accessibility screen state. */
enum class ScreenStateMode(
    val wireValue: String,
) {
    FAST("fast"),
    FULL("full"),
    AUTO("auto"),
    ;

    companion object {
        fun fromWireValue(value: String?): ScreenStateMode? =
            entries.firstOrNull {
                it.wireValue == value?.lowercase()
            }
    }
}
