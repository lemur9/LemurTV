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
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import okhttp3.OkHttpClient

internal val loaderKey = staticCompositionLocalOf<ImageLoader?> { null }

@Composable
internal fun PosterProvider(content: @Composable () -> Unit) {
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
            add(OkHttpNetworkFetcherFactory(callFactory = { client }))
        }.build()
    }
    DisposableEffect(loader) { onDispose { loader.shutdown() } }
    CompositionLocalProvider(loaderKey provides loader, content = content)
}

@Composable
internal fun Poster(url: String, modifier: Modifier) {
    val loader = checkNotNull(loaderKey.current)
    val logo = painterResource(R.drawable.lemur)
    BoxWithConstraints(modifier.background(Color(0xff132834))) {
        val wide = maxWidth > 600.dp
        var failed by remember(url) { mutableStateOf(url.isBlank()) }
        if (!failed) {
            AsyncImage(
                model = url, contentDescription = null, imageLoader = loader,
                modifier = Modifier.matchParentSize().alpha(if (wide) .24f else 1f),
                contentScale = ContentScale.Crop, alignment = androidx.compose.ui.BiasAlignment(0f, -.25f),
                onError = { failed = true }
            )
        }
        if (wide || failed) {
            val art = if (wide) Modifier.align(Alignment.CenterEnd).padding(end = 230.dp, top = 84.dp)
                .height(422.dp).width(296.dp) else Modifier.align(Alignment.Center).size(66.dp)
            if (failed) androidx.compose.foundation.Image(logo, null, art.alpha(.52f))
            else AsyncImage(model = url, contentDescription = null, imageLoader = loader,
                modifier = art.clip(RoundedCornerShape(16.dp)), contentScale = ContentScale.Fit)
        }
    }
}
