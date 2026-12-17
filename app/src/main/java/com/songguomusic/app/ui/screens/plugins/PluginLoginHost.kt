package com.songguomusic.app.ui.screens.plugins

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.songguomusic.app.data.plugins.MusicPluginRepository
import com.songguomusic.app.data.plugins.PluginLoginRequest
import com.songguomusic.app.FollowDisplayRefreshRate
import com.songguomusic.app.followDisplayRefreshRate
import com.songguomusic.app.ui.theme.SongText as Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Composable
internal fun PluginLoginHost(repository: MusicPluginRepository, pluginId: String, showQrDialog: Boolean = true) {
    val activeRequest by repository.loginRequest.collectAsStateWithLifecycle()
    val request = activeRequest?.takeIf { it.pluginId == pluginId }
    val context = LocalContext.current
    var webToken by rememberSaveable { mutableStateOf<String?>(null) }
    val webLogin = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val token = webToken
        webToken = null
        if (token != null) repository.finishLogin(token,
            result.data?.getStringExtra(PluginSignInActivity.RESULT_COOKIE), result.resultCode != Activity.RESULT_OK)
    }
    LaunchedEffect(request?.token) {
        val current = request ?: return@LaunchedEffect
        if (current.web && webToken != current.token) {
            webToken = current.token
            webLogin.launch(Intent(context, PluginSignInActivity::class.java)
                .putExtra(PluginSignInActivity.EXTRA_PLUGIN_ID, current.pluginId)
                .putExtra(PluginSignInActivity.EXTRA_OPTIONS, current.options.toString()))
        }
    }
    if (!showQrDialog) return
    val prompt = request?.takeUnless { it.web } ?: return
    AlertDialog(
        modifier = Modifier.followDisplayRefreshRate(),
        onDismissRequest = { repository.finishLogin(prompt.token, null, true) },
        title = { Text("插件登录") },
        text = { Column {
            FollowDisplayRefreshRate()
            PluginLoginPromptContent(prompt)
        } },
        confirmButton = { TextButton(onClick = { repository.finishLogin(prompt.token, null, true) }) { Text("取消登录") } },
    )
}

@Composable
internal fun PluginLoginPromptContent(prompt: PluginLoginRequest, showQrInstructions: Boolean = true) {
    val qr = (prompt.options["qr"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    val message = (prompt.options["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    if (qr.isNotBlank() && qr.length <= 4096) {
        val result = key(qr) {
            val image by produceState<Result<ImageBitmap>?>(null) {
                value = withContext(Dispatchers.Default) {
                    runCatching {
                        val size = 480
                        val matrix = QRCodeWriter().encode(qr, BarcodeFormat.QR_CODE, size, size)
                        val pixels = IntArray(size * size) { index ->
                            if (matrix[index % size, index / size]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
                        }
                        Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).asImageBitmap()
                    }
                }
            }
            image
        }
        val bitmap = result?.getOrNull()
        if (result == null || bitmap != null) {
            Box(Modifier.size(240.dp), contentAlignment = Alignment.Center) {
                if (bitmap == null) CircularProgressIndicator(Modifier.size(34.dp), strokeWidth = 2.6.dp)
                else Image(bitmap, "使用对应音乐 App 扫码登录", Modifier.size(240.dp))
            }
            if (!showQrInstructions) return
            Spacer(Modifier.height(16.dp))
        }
    }
    Text(message.ifBlank { "正在准备登录" })
}
