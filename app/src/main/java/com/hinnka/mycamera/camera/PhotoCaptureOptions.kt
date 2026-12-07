package com.hinnka.mycamera.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CaptureRequest
import androidx.annotation.StringRes
import com.hinnka.mycamera.R

enum class PhotoCaptureTemplate(val camera2Value: Int, @get:StringRes val labelRes: Int) {
    STILL_CAPTURE(CameraDevice.TEMPLATE_STILL_CAPTURE, R.string.settings_photo_capture_option_still_capture),
    PREVIEW(CameraDevice.TEMPLATE_PREVIEW, R.string.settings_photo_capture_option_preview),
    RECORD(CameraDevice.TEMPLATE_RECORD, R.string.settings_photo_capture_option_video_record),
    VIDEO_SNAPSHOT(CameraDevice.TEMPLATE_VIDEO_SNAPSHOT, R.string.settings_photo_capture_option_video_snapshot),
    ZERO_SHUTTER_LAG(CameraDevice.TEMPLATE_ZERO_SHUTTER_LAG, R.string.settings_photo_capture_option_zero_shutter_lag),
    MANUAL(CameraDevice.TEMPLATE_MANUAL, R.string.settings_photo_capture_option_manual),
}

enum class PhotoCaptureIntent(val camera2Value: Int?, @get:StringRes val labelRes: Int) {
    DEFAULT(null, R.string.settings_photo_capture_option_default),
    STILL_CAPTURE(CaptureRequest.CONTROL_CAPTURE_INTENT_STILL_CAPTURE, R.string.settings_photo_capture_option_still_capture),
    PREVIEW(CaptureRequest.CONTROL_CAPTURE_INTENT_PREVIEW, R.string.settings_photo_capture_option_preview),
    VIDEO_RECORD(CaptureRequest.CONTROL_CAPTURE_INTENT_VIDEO_RECORD, R.string.settings_photo_capture_option_video_record),
    VIDEO_SNAPSHOT(CaptureRequest.CONTROL_CAPTURE_INTENT_VIDEO_SNAPSHOT, R.string.settings_photo_capture_option_video_snapshot),
    ZERO_SHUTTER_LAG(CaptureRequest.CONTROL_CAPTURE_INTENT_ZERO_SHUTTER_LAG, R.string.settings_photo_capture_option_zero_shutter_lag),
    MANUAL(CaptureRequest.CONTROL_CAPTURE_INTENT_MANUAL, R.string.settings_photo_capture_option_manual),
    MOTION_TRACKING(CaptureRequest.CONTROL_CAPTURE_INTENT_MOTION_TRACKING, R.string.settings_photo_capture_option_motion_tracking),
    CUSTOM(CaptureRequest.CONTROL_CAPTURE_INTENT_CUSTOM, R.string.settings_photo_capture_option_custom),
}

data class PhotoCaptureOptions(
    val template: PhotoCaptureTemplate = PhotoCaptureTemplate.STILL_CAPTURE,
    val intent: PhotoCaptureIntent = PhotoCaptureIntent.DEFAULT,
)

data class PhotoCaptureCapabilities(
    val templates: Set<PhotoCaptureTemplate> = standardTemplates,
    val intents: Set<PhotoCaptureIntent> = standardIntents,
) {
    companion object {
        private val standardTemplates = setOf(
            PhotoCaptureTemplate.STILL_CAPTURE,
            PhotoCaptureTemplate.PREVIEW,
            PhotoCaptureTemplate.RECORD,
        )
        private val standardIntents = setOf(
            PhotoCaptureIntent.DEFAULT,
            PhotoCaptureIntent.STILL_CAPTURE,
            PhotoCaptureIntent.PREVIEW,
            PhotoCaptureIntent.VIDEO_RECORD,
            PhotoCaptureIntent.VIDEO_SNAPSHOT,
            PhotoCaptureIntent.CUSTOM,
        )

        fun fromCamera(hardwareLevel: Int, capabilities: IntArray): PhotoCaptureCapabilities {
            val supportsReprocessing =
                CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_PRIVATE_REPROCESSING in capabilities ||
                    CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_YUV_REPROCESSING in capabilities
            val supportsManualSensor = CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in capabilities
            val templates = buildSet {
                addAll(standardTemplates)
                if (hardwareLevel != CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY) {
                    add(PhotoCaptureTemplate.VIDEO_SNAPSHOT)
                }
                if (supportsReprocessing) add(PhotoCaptureTemplate.ZERO_SHUTTER_LAG)
                if (supportsManualSensor) add(PhotoCaptureTemplate.MANUAL)
            }
            val intents = buildSet {
                addAll(standardIntents)
                if (supportsReprocessing) add(PhotoCaptureIntent.ZERO_SHUTTER_LAG)
                if (supportsManualSensor) add(PhotoCaptureIntent.MANUAL)
                if (CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MOTION_TRACKING in capabilities) {
                    add(PhotoCaptureIntent.MOTION_TRACKING)
                }
            }
            return PhotoCaptureCapabilities(templates, intents)
        }
    }
}
