package com.dhananjaytech.messages

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import com.dhananjaytech.messages.fake.FakeAppGraph
import com.dhananjaytech.messages.model.ConversationId
import com.dhananjaytech.messages.model.DeepLink
import com.dhananjaytech.messages.model.settings.AppSettings
import com.dhananjaytech.messages.model.settings.ThemeMode
import com.dhananjaytech.messages.testing.DrainedLooper
import com.dhananjaytech.messages.testing.PHONE
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The bar belongs to the page: both follow one gesture. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = PHONE, application = Application::class)
class PageChangeTest {
    @get:Rule(order = 0) val drained = DrainedLooper()
    @get:Rule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val graph = FakeAppGraph(scope, settings = AppSettings(startDone = true))

    private fun frames(count: Int) = repeat(count) { rule.mainClock.advanceTimeByFrame(); rule.waitForIdle() }
    private fun barTop() = rule.onNode(hasContentDescription("Money", substring = true) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab), useUnmergedTree = false).fetchSemanticsNode().positionInRoot.y

    @Test fun theBarFollowsTheBackGesture() {
        var link by mutableStateOf<DeepLink?>(null)
        rule.setContent { MessagesApp(graph, link) { link = null } }
        rule.waitForIdle()
        val home = barTop()
        val screen = rule.onRoot().fetchSemanticsNode().size.height
        // A chat: the page for a new message has its own Back, which Android shows no preview for.
        rule.runOnIdle { link = DeepLink.Chat(ConversationId("t2")) }
        rule.waitForIdle()
        assertTrue("gone on a page without a bar: ${barTop()}", barTop() >= screen)
        rule.mainClock.autoAdvance = false
        val back = rule.activity.onBackPressedDispatcher
        rule.runOnUiThread { back.dispatchOnBackStarted(BackEventCompat(0f, 300f, 0f, BackEventCompat.EDGE_LEFT)) }
        // Early in the gesture: the curve of the page change is fast at its start, for the page and for the bar.
        frames(2)
        rule.runOnUiThread { back.dispatchOnBackProgressed(BackEventCompat(60f, 300f, 0.12f, BackEventCompat.EDGE_LEFT)) }
        frames(4)
        val half = barTop()
        assertTrue("on its way with the page: $home $half $screen", half > home + 20f && half < screen)
        // The page under it is composed during the first frames; then nothing moves until the finger does.
        val rests = List(60) { frames(1); barTop() }
        println("bar while the finger rests: $half $rests")
        assertEquals("it waits for the finger: $rests", rests[15], rests.last(), 0.5f)
        assertTrue("still on its way: $rests", rests.last() > home + 20f && rests.last() < screen)
        rule.runOnUiThread { back.dispatchOnBackCancelled() }
        frames(40)
        assertTrue("and goes with a cancelled gesture: ${barTop()}", barTop() >= screen)
    }

    @Test fun aNewLookIsWrittenDownOnce() {
        rule.setContent { MessagesApp(graph, null) {} }
        rule.waitForIdle()
        var writes = 0
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == "background") writes++ }
        val memory = rule.activity.getSharedPreferences(ShellMemory::class.java.getDeclaredField("FILE").run { isAccessible = true; get(null) as String }, Context.MODE_PRIVATE)
        memory.registerOnSharedPreferenceChangeListener(listener)
        rule.runOnIdle { scope.launch { graph.settings.update { it.copy(look = it.look.copy(mode = ThemeMode.BLACK)) } } }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals(1, writes)
    }
}
