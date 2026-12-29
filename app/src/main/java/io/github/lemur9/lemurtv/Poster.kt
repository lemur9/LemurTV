package io.github.lemur9.lemurtv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.shadow
import coil3.compose.rememberAsyncImagePainter
import coil3.compose.AsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import io.github.lemur9.lemurtv.data.MoonApi

private val posterApi = staticCompositionLocalOf<MoonApi?> { null }
internal val loaderKey = staticCompositionLocalOf<ImageLoader?> { null }

@OptIn(coil3.annotation.ExperimentalCoilApi::class)
@Composable
internal fun PosterProvider(api: MoonApi?, content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    val loader = remember {
        val client = OkHttpClient.Builder().followSslRedirects(false)
            .addNetworkInterceptor { chain ->
                val url = chain.request().url
                val request = chain.request().newBuilder()
                    .removeHeader("Cookie").removeHeader("Authorization").removeHeader("Referer")
                if (url.host.endsWith(".doubanio.com")) request.header("Referer", "https://movie.douban.com/")
                chain.proceed(request.build())
            }.build()
        ImageLoader.Builder(context).components {
            add(OkHttpNetworkFetcherFactory(callFactory = { client },
                concurrentRequestStrategy = { coil3.network.DeDupeConcurrentRequestStrategy() }))
        }.build()
    }
    DisposableEffect(loader) { onDispose { loader.shutdown() } }
    CompositionLocalProvider(loaderKey provides loader, posterApi provides api, content = content)
}

@Composable
internal fun imageModel(url: String): Any? {
    val api = posterApi.current
    val address = remember(url,api) {
        val raw = url.toHttpUrlOrNull()
        when {
            api != null && url.startsWith(api.server + "/api/image-proxy?") ->
                raw?.queryParameter("url")?.toHttpUrlOrNull()
            raw?.host == "lain.bgm.tv" && Services["bgmRoute"] == "站点代理" -> raw
            raw?.host?.endsWith(".doubanio.com") == true && Services["imageRoute"] == "站点代理" -> raw
            else -> null
        }?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() &&
            (it.host == "image.tmdb.org" || it.host == "lain.bgm.tv" || it.host.endsWith(".doubanio.com")) }
    }
    val model by key(url,api) {
        produceState<Any?>(if (address == null || api == null) url else null) {
            if (address != null && api != null) value = api.siteCover(address) ?: address.toString()
        }
    }
    return model
}

@Composable
internal fun Poster(url: String, modifier: Modifier, wide: Boolean = false,
                    backdrop: String? = null, detail: Boolean = false, loadingLogo: Boolean = true,
                    onSettled: (() -> Unit)? = null) {
    val loader = checkNotNull(loaderKey.current)
    val model = imageModel(url)
    val context = LocalContext.current
    val request = remember(model, wide, context) {
        model?.let {
            ImageRequest.Builder(context).data(it)
                .size(if (wide) 640 else 360, if (wide) 920 else 520)
                .crossfade(160).build()
        }
    }
    val painter = rememberAsyncImagePainter(model = request, imageLoader = loader)
    val state by painter.state.collectAsState()
    val loaded = state is AsyncImagePainter.State.Success
    if (onSettled != null && request != null && (loaded || state is AsyncImagePainter.State.Error)) {
        LaunchedEffect(request) { onSettled() }
    }
    Box(modifier.background(Brush.linearGradient(listOf(Color(0xff19323a), Color(0xff101c27))))) {
        if (wide) {
            Box(Modifier.matchParentSize().background(Night))
            var backgroundFailed by remember(backdrop) { mutableStateOf(false) }
            if (backdrop == null || backdrop == url || backgroundFailed) {
                Box(Modifier.fillMaxWidth().height(if (detail) 486.dp else 540.dp)) {
                    Image(painter, null, Modifier.matchParentSize().alpha(.56f),
                        contentScale = ContentScale.Crop, alignment = BiasAlignment(0f, -.52f))
                    Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                        .42f to Color.Transparent, 1f to Night)))
                }
            }
            if (backdrop != null && backdrop != url && !backgroundFailed) {
                val artwork = imageModel(backdrop)
                if (artwork != null) {
                    val background = remember(artwork, context) {
                        ImageRequest.Builder(context).data(artwork).size(1280, 720).crossfade(220).build()
                    }
                    AsyncImage(model = background, contentDescription = null, imageLoader = loader,
                        onError = { backgroundFailed = true },
                        modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                }
            }
            Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                0f to Night.copy(.95f), .35f to Night.copy(.82f), .61f to Night.copy(.46f), .78f to Night.copy(.12f), 1f to Night.copy(.08f)))
                .background(Brush.verticalGradient(
                    0f to Night.copy(.58f), .23f to Color.Transparent, .43f to Color.Transparent,
                    .65f to Night.copy(if (detail) .66f else .49f),
                    .91f to Night.copy(.71f), 1f to if (detail) Night.copy(.76f) else Night)))
        }
        val shape = RoundedCornerShape(17.dp)
        val art = if (wide) Modifier.align(Alignment.TopEnd).padding(end = 178.dp, top = if (detail) 44.dp else 110.dp)
            .width(280.dp).height(398.dp).shadow(18.dp, shape).clip(shape)
            .background(Color(0xff142731)).border(1.dp, Color.White.copy(.16f), shape)
        else Modifier.matchParentSize()
        Box(art, contentAlignment = Alignment.Center) {
            if (!loaded && (loadingLogo || state is AsyncImagePainter.State.Error)) {
                Image(painterResource(R.drawable.lemur), null, Modifier.size(if (wide) 82.dp else 52.dp)
                    .alpha(if (state is AsyncImagePainter.State.Error) .52f else .19f))
            }
            if (request != null) Image(painter, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
                alignment = BiasAlignment(0f, if (wide) 0f else -.28f))
        }
    }
}

@Composable
internal fun PreloadArtwork(cover: String?, backdrop: String?) {
    val loader = checkNotNull(loaderKey.current)
    val context = LocalContext.current
    listOfNotNull(cover, backdrop).distinct().forEach { url ->
        key(url) {
            val model = imageModel(url)
            LaunchedEffect(model, loader) {
                if (model != null) {
                    val request = ImageRequest.Builder(context).data(model)
                    if (url == cover) request.size(640, 920) else request.size(1280, 720)
                    loader.execute(request.build())
                }
            }
        }
    }
}

@Composable
internal fun PreloadCard(url: String) {
    val loader = checkNotNull(loaderKey.current)
    val context = LocalContext.current
    val model = imageModel(url)
    LaunchedEffect(model, loader) {
        if (model != null) loader.execute(ImageRequest.Builder(context).data(model).size(360, 520).build())
    }
}
