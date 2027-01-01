package com.dhananjaytech.messages.design

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.dhananjaytech.messages.design.glass.TellBackdrop
import com.dhananjaytech.messages.design.glass.frosted
import com.dhananjaytech.messages.design.glass.glassBackdrop
import com.dhananjaytech.messages.design.glass.rememberGlassBackdrop
import com.dhananjaytech.messages.design.theme.AppTheme
import com.dhananjaytech.messages.design.theme.DesignSpec
import com.dhananjaytech.messages.design.theme.ThemeMode
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The glass shows what lies under it: here the last of eight bands, each in a colour of its own. Once the recording read
 * the height of the page while it recorded, got its own height, and every bar showed the top of its page. Drawn both on a
 * plain canvas and with render nodes, as a phone does it.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w400dp-h800dp-mdpi")
class GlassTest {
    @get:Rule val rule = createComposeRule()

    private val bands = listOf(Color.Red, Color.Green, Color.Blue, Color.Yellow, Color.Cyan, Color.Magenta, Color.Black, Color.White)

    /** The glass lies over the end of the black band and most of the white one. */
    private fun look(name: String, hardware: Boolean, page: @Composable () -> Unit) {
        rule.setContent {
            AppTheme(DesignSpec(mode = ThemeMode.Light)) {
                val backdrop = rememberGlassBackdrop()
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().glassBackdrop(backdrop)) { page() }
                    TellBackdrop(backdrop, 140.dp)
                    Box(Modifier.offset(50.dp, 670.dp).size(300.dp, 110.dp).frosted(backdrop, RectangleShape, { Color.Transparent }, { Color.Gray }, 2.dp))
                }
            }
        }
        rule.waitForIdle()
        if (hardware) System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
        val picture: Bitmap = try {
            val file = File("build/outputs/roborazzi/glass_$name.png")
            frame(file) { captureScreenRoboImage(file.path, it) }
        } finally { System.clearProperty("robolectric.pixelCopyRenderMode") }
        fun band(x: Int, y: Int) = bands.indexOfFirst { it.toArgb() == picture.getPixel(x, y) }
        assertEquals("the page", listOf(6, 7), listOf(band(20, 690), band(20, 750)))
        assertEquals("in the glass", listOf(6, 6, 7, 7, 7), listOf(676, 690, 712, 740, 770).map { band(200, it) })
    }

    @Composable private fun Children() = Column { bands.forEach { Box(Modifier.fillMaxWidth().height(100.dp).background(it)) } }
    @Composable private fun Layers() = Column { bands.forEach { Box(Modifier.fillMaxWidth().height(100.dp).graphicsLayer { alpha = 0.999f }.background(it)) } }
    @Composable private fun Scrolls() = Column(Modifier.verticalScroll(rememberScrollState())) { Children() }
    @Composable private fun Lazy() = LazyColumn(Modifier.fillMaxSize(), rememberLazyListState()) { items(bands.size) { Box(Modifier.fillMaxWidth().height(100.dp).background(bands[it])) } }
    @Composable private fun Drawn() = Box(Modifier.fillMaxSize().drawBehind { bands.forEachIndexed { i, c -> drawRect(c, Offset(0f, i * 100f), Size(size.width, 100f)) } })

    @Test fun childrenPlain() = look("children_plain", false) { Children() }
    @Test fun childrenHardware() = look("children_hardware", true) { Children() }
    @Test fun layersPlain() = look("layers_plain", false) { Layers() }
    @Test fun layersHardware() = look("layers_hardware", true) { Layers() }
    @Test fun scrollsPlain() = look("scrolls_plain", false) { Scrolls() }
    @Test fun scrollsHardware() = look("scrolls_hardware", true) { Scrolls() }
    @Test fun lazyPlain() = look("lazy_plain", false) { Lazy() }
    @Test fun lazyHardware() = look("lazy_hardware", true) { Lazy() }
    @Test fun drawnPlain() = look("drawn_plain", false) { Drawn() }
    @Test fun drawnHardware() = look("drawn_hardware", true) { Drawn() }
}
