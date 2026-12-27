package com.fpvdroid.app

/** Converts the documented HDZero VTX status packet fields into discoverable telemetry values. */
object HdzeroTelemetryAdapter {
    fun fields(link: RadioStatus.HdzeroLink): List<TelemetryField> {
        if (!link.statusAvailable) return emptyList()
        return buildList {
            link.flightController?.let { add(TelemetryField("hdzero.fc", "Flight controller", it)) }
            link.videoFormat?.let { add(TelemetryField("hdzero.video_format", "VTX video format code", it.toString())) }
            link.temperatureLevel?.let { add(TelemetryField("hdzero.temperature_level", "VTX temperature level", it.toString())) }
            link.fontId?.let { add(TelemetryField("hdzero.font_id", "OSD font ID", it.toString())) }
            link.cameraId?.let { add(TelemetryField("hdzero.camera_id", "Camera ID", it.toString())) }
            link.flightControllerLock?.let { add(TelemetryField("hdzero.fc_lock", "FC lock status code", it.toString())) }
            link.aspectRatioCode?.let {
                add(TelemetryField("hdzero.aspect_ratio_code", "Camera aspect-ratio code", "0x%02X".format(it)))
            }
            link.firmware?.let { add(TelemetryField("hdzero.firmware", "VTX firmware version", it)) }
        }
    }
}
