package com.hinnka.mycamera.raw

object DcpNativeBridge {
    init {
        System.loadLibrary("my-native-lib")
    }

    external fun parseDcpToJson(filePath: String): String

    external fun decodeBigTableToJson(encodedTable: String): String

    external fun solveToneCurve(points: FloatArray, sampleCount: Int): FloatArray
}
