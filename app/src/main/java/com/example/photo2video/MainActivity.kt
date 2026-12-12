package com.example.photo2video

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.Base64
import android.widget.MediaController
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

private const val DEFAULT_MODEL = "fal-ai/kling-video/v1.6/standard/image-to-video"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { Surface { Screen() } } }
    }
}

private fun http(method: String, url: String, key: String, body: String? = null): String {
    val c = URL(url).openConnection() as HttpURLConnection
    c.requestMethod = method
    c.connectTimeout = 30000
    c.readTimeout = 120000
    c.setRequestProperty("Authorization", "Key $key")
    if (body != null) {
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(body.toByteArray()) }
    }
    val code = c.responseCode
    val stream = if (code in 200..299) c.inputStream else c.errorStream
    val text = stream?.bufferedReader()?.readText() ?: ""
    if (code !in 200..299) throw Exception("HTTP $code: $text")
    return text
}

private suspend fun generate(
    ctx: Context, uri: Uri, prompt: String, key: String, model: String,
    onStatus: (String) -> Unit
): File = withContext(Dispatchers.IO) {
    onStatus("Photo tayar gardai...")
    val bmp = ctx.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it) }
        ?: throw Exception("Photo padhna sakiyena")
    val scale = 1024f / maxOf(bmp.width, bmp.height)
    val small = if (scale < 1f)
        Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true)
    else bmp
    val out = ByteArrayOutputStream()
    small.compress(Bitmap.CompressFormat.JPEG, 90, out)
    val dataUri = "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)

    onStatus("Server ma pathaudai...")
    val req = JSONObject().put("prompt", prompt).put("image_url", dataUri)
    val sub = JSONObject(http("POST", "https://queue.fal.run/$model", key, req.toString()))
    val statusUrl = sub.getString("status_url")
    val responseUrl = sub.getString("response_url")

    while (true) {
        delay(4000)
        val st = JSONObject(http("GET", statusUrl, key)).getString("status")
        onStatus("Status: $st (1-3 minute lagna sakchha)")
        if (st == "COMPLETED") break
        if (st == "FAILED") throw Exception("Video generation fail bhayo")
    }

    val result = JSONObject(http("GET", responseUrl, key))
    val videoUrl = result.getJSONObject("video").getString("url")
    onStatus("Video download gardai...")
    val file = File(ctx.cacheDir, "result_${System.currentTimeMillis()}.mp4")
    URL(videoUrl).openStream().use { i -> file.outputStream().use { o -> i.copyTo(o) } }
    file
}

private fun saveToGallery(ctx: Context, file: File) {
    val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, "photo2video_${System.currentTimeMillis()}.mp4")
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Photo2Video")
    }
    val uri = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
    if (uri != null) {
        ctx.contentResolver.openOutputStream(uri)?.use { o -> file.inputStream().use { it.copyTo(o) } }
        Toast.makeText(ctx, "Gallery ma save bhayo", Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun Screen() {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("p", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()

    var apiKey by remember { mutableStateOf(prefs.getString("key", "") ?: "") }
    var model by remember { mutableStateOf(prefs.getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL) }
    var prompt by remember { mutableStateOf("") }
    var imageUri by remember { mutableStateOf<Uri?>(null) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var videoFile by remember { mutableStateOf<File?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            imageUri = uri
            preview = ctx.contentResolver.openInputStream(uri).use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 4 })
            }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).statusBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Photo to Video v2", style = MaterialTheme.typography.headlineSmall)

        OutlinedTextField(
            value = apiKey, onValueChange = { apiKey = it },
            label = { Text("fal.ai API key") }, singleLine = true, modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = model, onValueChange = { model = it },
            label = { Text("Model ID") }, singleLine = true, modifier = Modifier.fillMaxWidth()
        )

        Button(onClick = {
            picker.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }) { Text("Photo chhanne") }

        preview?.let {
            Image(it.asImageBitmap(), null, Modifier.fillMaxWidth().heightIn(max = 240.dp))
        }

        OutlinedTextField(
            value = prompt, onValueChange = { prompt = it },
            label = { Text("Prompt (k ghatna hos?)") }, modifier = Modifier.fillMaxWidth(), minLines = 2
        )

        Button(
            enabled = !busy && imageUri != null && prompt.isNotBlank() && apiKey.isNotBlank(),
            onClick = {
                prefs.edit().putString("key", apiKey).putString("model", model).apply()
                busy = true; videoFile = null
                scope.launch {
                    try {
                        videoFile = generate(ctx, imageUri!!, prompt, apiKey.trim(), model.trim()) { status = it }
                        status = "Tayar!"
                    } catch (e: Exception) {
                        status = "Error: ${e.message}"
                    } finally { busy = false }
                }
            }
        ) { Text("Generate") }

        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (status.isNotEmpty()) Text(status)

        videoFile?.let { f ->
            AndroidView(
                factory = { c ->
                    VideoView(c).apply {
                        setMediaController(MediaController(c).also { it.setAnchorView(this) })
                        setVideoPath(f.absolutePath)
                        setOnPreparedListener { it.isLooping = true; start() }
                    }
                },
                modifier = Modifier.fillMaxWidth().height(320.dp)
            )
            Button(onClick = { saveToGallery(ctx, f) }) { Text("Gallery ma save") }
        }
    }
}
