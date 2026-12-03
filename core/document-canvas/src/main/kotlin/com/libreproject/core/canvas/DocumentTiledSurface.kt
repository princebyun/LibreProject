package com.libreproject.core.canvas

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import com.libreproject.core.lok.LokCallbackEvent
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.Twip
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import java.util.Collections

/**
 * Hardware-accelerated SurfaceView compositor consuming Zero-Copy AHardwareBuffer tiles
 * directly from LokEngineGateway with zero Compose recompositions during pan/zoom.
 */
@Composable
fun DocumentTiledSurface(
    session: DocumentSession,
    lokEngineGateway: LokEngineGateway,
    viewportController: ViewportController,
    onZoomChanged: (Int) -> Unit,
    onDocumentTap: (Twip, Twip) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tileCache = remember(session.sessionId) { HardwareBufferTileCache() }
    val surfaceView = remember(session.sessionId) {
        LibreTiledSurfaceView(
            context = context,
            session = session,
            lokEngineGateway = lokEngineGateway,
            viewportController = viewportController,
            tileCache = tileCache,
            scope = scope,
        )
    }

    LaunchedEffect(session.currentPartIndex, session.documentSizeTwips) {
        viewportController.configureDocument(
            documentSizeTwips = session.documentSizeTwips,
            partIndex = session.currentPartIndex,
            fitToWidth = false,
        )
        surfaceView.updateSession(session)
        surfaceView.requestRedrawAndTiles()
        onZoomChanged(viewportController.currentSnapshot().zoomMilli)
    }

    LaunchedEffect(session.sessionId) {
        lokEngineGateway.events
            .filter { it.sessionId == session.sessionId }
            .collect { event ->
                when (event) {
                    is LokCallbackEvent.InvalidateTiles -> {
                        tileCache.invalidate(event.partIndex, event.dirtyRect)
                        surfaceView.requestRedrawAndTiles()
                    }
                    is LokCallbackEvent.DocumentSizeOrPartsChanged -> {
                        viewportController.configureDocument(
                            documentSizeTwips = event.sizeTwips,
                            partIndex = event.currentPart,
                            fitToWidth = false,
                        )
                        surfaceView.requestRedrawAndTiles()
                    }
                    else -> Unit
                }
            }
    }

    DisposableEffect(session.sessionId) {
        onDispose {
            tileCache.clearAll()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(session.sessionId) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    if (zoom != 1f) {
                        val updated = viewportController.zoomAt(zoom, centroid.x, centroid.y)
                        onZoomChanged(updated.zoomMilli)
                    }
                    if (pan.x != 0f || pan.y != 0f) {
                        viewportController.panBy(pan.x, pan.y)
                    }
                    surfaceView.onViewportTransformed()
                }
            }
            .pointerInput(session.sessionId) {
                detectTapGestures(
                    onDoubleTap = { offset ->
                        val currentZoom = viewportController.currentSnapshot().zoomMilli
                        val targetFactor = if (currentZoom < 1500) 1.6f else 0.625f
                        val updated = viewportController.zoomAt(targetFactor, offset.x, offset.y)
                        onZoomChanged(updated.zoomMilli)
                        surfaceView.onViewportTransformed()
                    },
                    onTap = { offset ->
                        val (tx, ty) = viewportController.screenPointToDocumentTwips(offset.x, offset.y)
                        onDocumentTap(tx, ty)
                    },
                )
            },
    ) {
        AndroidView(
            factory = { surfaceView },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

private class LibreTiledSurfaceView(
    context: Context,
    @Volatile private var session: DocumentSession,
    private val lokEngineGateway: LokEngineGateway,
    private val viewportController: ViewportController,
    private val tileCache: HardwareBufferTileCache,
    private val scope: CoroutineScope,
) : SurfaceView(context), SurfaceHolder.Callback {

    private val inFlightKeys = Collections.synchronizedSet(mutableSetOf<TileKey>())
    private val placeholderPaint = Paint().apply {
        color = Color.rgb(248, 250, 252)
        style = Paint.Style.FILL
    }
    private val tileBorderPaint = Paint().apply {
        color = Color.rgb(226, 232, 240)
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }
    private val deskBackgroundColor = Color.rgb(236, 239, 241)

    @Volatile
    private var surfaceReady = false

    init {
        holder.addCallback(this)
        setZOrderMediaOverlay(false)
    }

    fun updateSession(updated: DocumentSession) {
        session = updated
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
        requestRedrawAndTiles()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        viewportController.updateViewportSize(width, height, fitWidthIfUnset = true)
        surfaceReady = true
        requestRedrawAndTiles()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
    }

    fun onViewportTransformed() {
        val snap = viewportController.currentSnapshot()
        lokEngineGateway.cancelPendingTiles(
            sessionId = session.sessionId,
            keepZoomMilli = snap.zoomMilli,
            visibleBounds = viewportController.visibleDocumentTwipRect(),
        )
        requestRedrawAndTiles()
    }

    fun requestRedrawAndTiles() {
        if (!surfaceReady) return
        val placements = viewportController.computeTileGrid(session.primaryViewId, includePrefetchRing = true)
        drawFrame(placements)

        for (placement in placements) {
            if (tileCache.get(placement.key) != null) continue
            if (!inFlightKeys.add(placement.key)) continue

            scope.launch {
                try {
                    val buffer = tileCache.allocateBuffer(placement.key.pixelSize)
                    val renderRes = lokEngineGateway.renderTileToHardwareBuffer(
                        sessionId = session.sessionId,
                        key = placement.key,
                        buffer = buffer,
                        isSpeculativePrefetch = placement.isPrefetch,
                    )
                    if (renderRes.isSuccess) {
                        tileCache.put(placement.key, buffer)
                        if (surfaceReady && !placement.isPrefetch) {
                            drawFrame(viewportController.computeTileGrid(session.primaryViewId, includePrefetchRing = false))
                        }
                    } else {
                        if (!buffer.isClosed) buffer.close()
                    }
                } finally {
                    inFlightKeys.remove(placement.key)
                }
            }
        }
    }

    private fun drawFrame(placements: List<TilePlacement>) {
        if (!surfaceReady) return
        val canvas = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                holder.lockHardwareCanvas()
            } else {
                holder.lockCanvas()
            }
        } catch (_: Throwable) {
            null
        } ?: return

        try {
            canvas.drawColor(deskBackgroundColor)
            val dst = RectF()
            for (placement in placements) {
                if (placement.isPrefetch) continue
                val size = placement.key.pixelSize.toFloat()
                dst.set(
                    placement.screenLeftPx,
                    placement.screenTopPx,
                    placement.screenLeftPx + size,
                    placement.screenTopPx + size,
                )
                val cached = tileCache.get(placement.key)
                val bmp = cached?.bitmap
                if (bmp != null && !bmp.isRecycled) {
                    canvas.drawBitmap(bmp, null, dst, null)
                } else {
                    canvas.drawRect(dst, placeholderPaint)
                    canvas.drawRect(dst, tileBorderPaint)
                }
            }
        } finally {
            try {
                holder.unlockCanvasAndPost(canvas)
            } catch (_: Throwable) {
                // Surface released concurrently while posting frame.
            }
        }
    }
}

@Composable
fun rememberViewportController(): ViewportController {
    val density = LocalDensity.current
    val baseDpi = remember(density) { (density.density * 96f).coerceAtLeast(96f) }
    return remember(baseDpi) { ViewportController(dpi = baseDpi) }
}
