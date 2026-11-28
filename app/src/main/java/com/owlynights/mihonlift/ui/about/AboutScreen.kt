package com.owlynights.mihonlift.ui.about

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material3.Icon
import com.owlynights.mihonlift.Links
import com.owlynights.mihonlift.ui.onboarding.DonationButtons
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.foundation.clickable
import androidx.compose.ui.unit.dp
import com.owlynights.mihonlift.BuildConfig
import com.owlynights.mihonlift.ui.BackButton
import com.owlynights.mihonlift.ui.components.PreferenceHeader

private data class Credit(val name: String, val what: String, val license: String, val url: String)

private val credits = listOf(
    Credit("mihon_img_upscale", "On-device upscaling engine (JNI, tiling, monochrome and screentone guards, shaders) by HaoweiLi97", "Apache-2.0", "https://github.com/HaoweiLi97/mihon_img_upscale"),
    Credit("ncnn", "Neural network inference with Vulkan, by Tencent", "BSD-3-Clause", "https://github.com/Tencent/ncnn"),
    Credit("Real-CUGAN (SE and Pro)", "Models by bilibili AI Lab; ncnn port by nihui", "MIT", "https://github.com/nihui/realcugan-ncnn-vulkan"),
    Credit("2xNomosUni SPAN multijpg ldl", "Model by Philip Hofmann (SPAN architecture by Wan et al.); ncnn conversion from mihon_img_upscale", "CC BY 4.0", "https://openmodeldb.info/models/2x-NomosUni-span-multijpg-ldl"),
    Credit("Real-ESRGAN animevideov3", "Models by Xintao Wang et al.", "BSD-3-Clause", "https://github.com/xinntao/Real-ESRGAN"),
    Credit("waifu2x", "CUnet models by nagadomi; ncnn port by nihui", "MIT", "https://github.com/nihui/waifu2x-ncnn-vulkan"),
    Credit("LiteRT", "MediaTek and Google Tensor NPU runtime by Google (with the MediaTek NeuroPilot and Google Tensor dispatch plugins)", "Apache-2.0", "https://github.com/google-ai-edge/LiteRT"),
    Credit("Qualcomm AI Runtime (QNN) 2.52", "Qualcomm NPU runtime. Proprietary; redistributed under the Qualcomm license", "Qualcomm AI Runtime license", "https://www.qualcomm.com/developer/software/qualcomm-ai-engine-direct-sdk"),
    Credit("NPU model exports", "FP16 DLC / TFLite conversions of the models above, from mihon_img_upscale", "Same as the source models", "https://github.com/HaoweiLi97/mihon_img_upscale"),
    Credit("Mihon", "Storage layout and design language", "Apache-2.0", "https://github.com/mihonapp/mihon"),
    Credit("AndroidX / Jetpack Compose / Material 3", "UI, Room, WorkManager, DataStore", "Apache-2.0", "https://developer.android.com/jetpack"),
)

@Composable
fun AboutScreen(onBack: () -> Unit) {
    val uri = LocalUriHandler.current
    Scaffold(topBar = { TopAppBar(title = { Text("About") }, navigationIcon = { BackButton(onBack) }) }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item {
                ListItem(
                    headlineContent = { Text("MihonLift") },
                    supportingContent = { Text("Version ${BuildConfig.VERSION_NAME} (${BuildConfig.BUILD_TYPE})") },
                )
                Text(
                    "Upscales Mihon downloads on device and writes them back in place. " +
                        "Unofficial: not made by, affiliated with, or endorsed by Mihon or its developers.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                ListItem(
                    headlineContent = { Text("Source code") },
                    supportingContent = { Text(Links.SOURCE_CODE.removePrefix("https://")) },
                    leadingContent = { Icon(Icons.Outlined.Code, null) },
                    modifier = Modifier.padding(top = 8.dp).clickable { uri.openUri(Links.SOURCE_CODE) },
                )
                HorizontalDivider()
                PreferenceHeader("Support MihonLift")
                Text(
                    "Free and without ads. If it makes your manga look better, a small donation helps keep it going.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                DonationButtons(onOpen = { uri.openUri(it) }, modifier = Modifier.padding(16.dp))
                HorizontalDivider()
                PreferenceHeader("Open source licenses")
            }
            items(credits) { c ->
                ListItem(
                    headlineContent = { Text(c.name) },
                    supportingContent = { Text("${c.what}\n${c.license}") },
                    modifier = Modifier.clickable { uri.openUri(c.url) },
                )
            }
        }
    }
}
