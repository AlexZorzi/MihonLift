// Ported from mihon_img_upscale (Apache-2.0). Package and object names must stay as-is: the JNI symbols in waifu2x_jni.cpp are named after them.
package eu.kanade.tachiyomi.util.npu

import java.io.File

sealed interface NpuModelStatus {
    data object Preparing : NpuModelStatus
    data class Ready(val file: File) : NpuModelStatus
    data class Failed(val message: String) : NpuModelStatus
}
